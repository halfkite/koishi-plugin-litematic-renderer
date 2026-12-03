package dev.qqbot.gpuagent;

import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import dev.qqbot.standalone.BlockHighlightMode;
import dev.qqbot.standalone.BlockHighlightRule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BlockHighlightConfigTest {
    @TempDir Path root;

    @Test void defaultsAndNormalizationFavorWholeWhiteAndExactRules() throws Exception {
        Path path = root.resolve("agent.json");
        AgentConfig config = AgentConfig.load(path);
        assertFalse(config.blockHighlightEnabled);
        assertEquals("all", config.blockHighlightMode);
        assertEquals("#FFFFFF", config.blockHighlightDefaultColor);
        assertEquals(1.0, config.blockHighlightThickness, 1e-6);
        assertEquals(3.0, config.blockHighlightSpread, 1e-6);
        assertEquals(BlockHighlightMode.OFF, config.effectiveBlockHighlightMode());
        assertTrue(config.blockHighlightRules.isEmpty());
        assertTrue(config.activeBlockHighlights().isEmpty());

        config.blockHighlightThickness = 9.9;
        config.blockHighlightSpread = -4.0;
        config.normalizeBlockHighlightSettings();
        assertEquals(5.0, config.blockHighlightThickness, 1e-6);
        assertEquals(0.0, config.blockHighlightSpread, 1e-6);
        config.blockHighlightThickness = 0.1;
        config.blockHighlightSpread = 25.0;
        config.normalizeBlockHighlightSettings();
        assertEquals(0.5, config.blockHighlightThickness, 1e-6);
        assertEquals(20.0, config.blockHighlightSpread, 1e-6);
        config.blockHighlightThickness = 1.0;
        config.blockHighlightSpread = 3.0;

        config.blockHighlightEnabled = true;
        assertEquals(BlockHighlightMode.ALL, config.effectiveBlockHighlightMode(),
                "enabled highlight with empty rules defaults to whole-schematic glow");
        assertEquals(0xFFFFFFFF, config.blockHighlightDefaultColorArgb());

        config.blockHighlightMode = "rules";
        config.blockHighlightDefaultColor = "  ";
        config.blockHighlightRules = List.of(
                new AgentConfig.BlockHighlightRule("observer", "", true),
                new AgentConfig.BlockHighlightRule("*_shulker_box", "#00ffff", true),
                new AgentConfig.BlockHighlightRule("piston", "#FF0000", false),
                new AgentConfig.BlockHighlightRule("OBSERVER", "#112233", true)
        );
        config.save(path);

        AgentConfig reloaded = AgentConfig.load(path);
        assertEquals("rules", reloaded.blockHighlightMode);
        assertEquals("#FFFFFF", reloaded.blockHighlightDefaultColor);
        assertEquals(3, reloaded.blockHighlightRules.size(), "duplicate normalized blockId should collapse");
        assertEquals(BlockHighlightMode.RULES, reloaded.effectiveBlockHighlightMode());

        List<BlockHighlightRule> active = reloaded.activeBlockHighlights();
        assertEquals(2, active.size(), "disabled rule must be excluded from active highlights");
        assertEquals("minecraft:observer", active.get(0).pattern());
        assertEquals(0xFFFFFFFF, active.get(0).colorArgb(), "blank rule color must inherit default #FFFFFF white");
        assertEquals("*_shulker_box", active.get(1).pattern());
        assertEquals(0xFF00FFFF, active.get(1).colorArgb());
    }

    @Test void cacheFingerprintPreservesCompatibilityWhenDisabledAndInvalidatesOnModeOrColorChange() {
        AgentConfig config = new AgentConfig();
        config.cacheDirectory = root.resolve("cache").toString();
        CacheStore store = new CacheStore(root, config, ignored -> {}, false);
        RenderModels.View view = new RenderModels.View("isometric", "正二轴测", 135, 36, 0.82, true,
                1024, 1024, "#000000", false, 1);
        RenderModels.Request request = new RenderModels.Request(2, "task", "test.litematic", List.of(view), null);

        String baseFp = store.configurationFingerprint(request, Main.VERSION, "none");

        config.blockHighlightEnabled = false;
        config.blockHighlightRules = List.of(new AgentConfig.BlockHighlightRule("observer", "", true));
        assertEquals(baseFp, store.configurationFingerprint(request, Main.VERSION, "none"),
                "disabled highlight rules must not change cache fingerprint");

        config.blockHighlightEnabled = true;
        config.blockHighlightMode = "all";
        String allWhiteFp = store.configurationFingerprint(request, Main.VERSION, "none");
        assertNotEquals(baseFp, allWhiteFp, "enabling whole-schematic glow must invalidate cached images");

        config.blockHighlightDefaultColor = "#00FFFF";
        String allCyanFp = store.configurationFingerprint(request, Main.VERSION, "none");
        assertNotEquals(allWhiteFp, allCyanFp, "changing whole-schematic glow color must invalidate cached images");

        config.blockHighlightDefaultColor = "#FFFFFF";
        config.blockHighlightThickness = 2.5;
        String thickFp = store.configurationFingerprint(request, Main.VERSION, "none");
        assertNotEquals(allWhiteFp, thickFp, "changing outline thickness must invalidate cached images");
        config.blockHighlightThickness = 1.0;
        config.blockHighlightSpread = 8.0;
        String spreadFp = store.configurationFingerprint(request, Main.VERSION, "none");
        assertNotEquals(allWhiteFp, spreadFp, "changing glow spread must invalidate cached images");
        config.blockHighlightSpread = 3.0;

        config.blockHighlightMode = "rules";
        config.blockHighlightDefaultColor = "#FFFFFF";
        String rulesWhiteFp = store.configurationFingerprint(request, Main.VERSION, "none");
        assertNotEquals(allWhiteFp, rulesWhiteFp);

        config.blockHighlightDefaultColor = "#00FF00";
        String rulesGreenFp = store.configurationFingerprint(request, Main.VERSION, "none");
        assertNotEquals(rulesWhiteFp, rulesGreenFp, "changing default rule color must invalidate cached images");
    }

    @Test void webAdminPersistsHighlightConfigAndExposesBlockCatalog() throws Exception {
        Path path = root.resolve("agent.json");
        AgentConfig config = AgentConfig.load(path);
        config.webEnabled = true;
        config.webBindHost = "127.0.0.1";
        config.webPort = 0;

        try (var renderer = new RenderService(root, config);
             var bots = new BotManager(root, path, config, renderer, ignored -> {});
             var cloud = new CloudConnection(config, renderer, ignored -> {});
             var web = new WebAdminServer(root, path, config, renderer, bots, cloud, ignored -> {});
             var client = HttpClient.newHttpClient()) {
            web.start();
            var field = WebAdminServer.class.getDeclaredField("server");
            field.setAccessible(true);
            config.webPort = ((HttpServer) field.get(web)).getAddress().getPort();
            String base = "http://127.0.0.1:" + config.webPort;

            var loginBody = new JsonObject();
            loginBody.addProperty("username", config.webUsername);
            loginBody.addProperty("password", config.webPassword);
            var login = client.send(HttpRequest.newBuilder(URI.create(base + "/api/auth/login"))
                    .POST(HttpRequest.BodyPublishers.ofString(loginBody.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, login.statusCode());
            String cookie = login.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];

            var blocksRes = client.send(HttpRequest.newBuilder(URI.create(base + "/api/blocks"))
                    .header("Cookie", cookie).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, blocksRes.statusCode());
            assertTrue(blocksRes.body().contains("minecraft:observer"), "block catalog must include minecraft:observer");
            assertFalse(blocksRes.body().contains("\"minecraft:air\""), "block catalog should omit minecraft:air");

            String allJson = "{\"blockHighlightEnabled\":true,\"blockHighlightMode\":\"all\",\"blockHighlightDefaultColor\":\"#ffffff\",\"blockHighlightThickness\":1.5,\"blockHighlightSpread\":4.0}";
            var saveAllRes = client.send(HttpRequest.newBuilder(URI.create(base + "/api/config"))
                    .header("Cookie", cookie)
                    .PUT(HttpRequest.BodyPublishers.ofString(allJson, StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, saveAllRes.statusCode(), saveAllRes.body());
            assertEquals(BlockHighlightMode.ALL, config.effectiveBlockHighlightMode());
            assertEquals(1.5, config.blockHighlightThickness, 1e-6);
            assertEquals(4.0, config.blockHighlightSpread, 1e-6);

            String updateJson = "{\"blockHighlightEnabled\":true,\"blockHighlightMode\":\"rules\",\"blockHighlightDefaultColor\":\"#ffffff\","
                    + "\"blockHighlightThickness\":2.0,\"blockHighlightSpread\":0.0,"
                    + "\"blockHighlightRules\":[{\"blockId\":\"observer\",\"color\":\"\",\"enabled\":true},"
                    + "{\"blockId\":\"chest\",\"color\":\"#ffaa00\",\"enabled\":true}]}";
            var saveRes = client.send(HttpRequest.newBuilder(URI.create(base + "/api/config"))
                    .header("Cookie", cookie)
                    .PUT(HttpRequest.BodyPublishers.ofString(updateJson, StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, saveRes.statusCode(), saveRes.body());
            assertFalse(Protocol.GSON.fromJson(saveRes.body(), JsonObject.class).get("restartRequired").getAsBoolean());

            assertTrue(config.blockHighlightEnabled);
            assertEquals("rules", config.blockHighlightMode);
            assertEquals("#FFFFFF", config.blockHighlightDefaultColor);
            assertEquals(2.0, config.blockHighlightThickness, 1e-6);
            assertEquals(0.0, config.blockHighlightSpread, 1e-6);
            assertEquals(2, config.activeBlockHighlights().size());
            assertEquals("minecraft:observer", config.activeBlockHighlights().get(0).pattern());
            assertEquals(0xFFFFFFFF, config.activeBlockHighlights().get(0).colorArgb());
            assertEquals("minecraft:chest", config.activeBlockHighlights().get(1).pattern());
            assertEquals(0xFFFFAA00, config.activeBlockHighlights().get(1).colorArgb());

            var page = client.send(HttpRequest.newBuilder(URI.create(base + "/")).build(), HttpResponse.BodyHandlers.ofString());
            assertTrue(page.body().contains("id=\"blockHighlightEnabled\""));
            assertTrue(page.body().contains("id=\"blockHighlightMode\""));
            assertTrue(page.body().contains("id=\"blockHighlightDefaultColor\""));
            assertTrue(page.body().contains("id=\"blockHighlightThickness\""));
            assertTrue(page.body().contains("id=\"blockHighlightSpread\""));
            assertTrue(page.body().contains("id=\"mcBlockIdList\""));
        }
    }
}
