package dev.qqbot.gpuagent;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class WebCacheSettingsTest {
    @TempDir Path root;

    @Test void cacheThresholdsAreVisiblePersistedAndAppliedWithoutRestart() throws Exception {
        Path path = root.resolve("agent.json");
        AgentConfig config = AgentConfig.load(path);
        config.webEnabled = true; config.webBindHost = "127.0.0.1"; config.webPort = 0;
        try (var renderer = new RenderService(root, config);
             var bots = new BotManager(root, path, config, renderer, ignored -> {});
             var cloud = new CloudConnection(config, renderer, ignored -> {});
             var web = new WebAdminServer(root, path, config, renderer, bots, cloud, ignored -> {});
             var client = HttpClient.newHttpClient()) {
            web.start();
            var field = WebAdminServer.class.getDeclaredField("server"); field.setAccessible(true);
            config.webPort = ((HttpServer) field.get(web)).getAddress().getPort();
            String base = "http://127.0.0.1:" + config.webPort;
            var loginBody = new com.google.gson.JsonObject();
            loginBody.addProperty("username", config.webUsername); loginBody.addProperty("password", config.webPassword);
            var login = client.send(HttpRequest.newBuilder(URI.create(base + "/api/auth/login"))
                    .POST(HttpRequest.BodyPublishers.ofString(loginBody.toString())).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, login.statusCode());
            String cookie = login.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
            var read = client.send(HttpRequest.newBuilder(URI.create(base + "/api/config")).header("Cookie", cookie).build(), HttpResponse.BodyHandlers.ofString());
            assertTrue(read.body().contains("cacheImageMinProjectionBytes"));
            assertTrue(read.body().contains("cacheImageMinCalls"));
            assertTrue(read.body().contains("runtimeRecycleAfterTasks"));
            var saved = client.send(HttpRequest.newBuilder(URI.create(base + "/api/config")).header("Cookie", cookie)
                    .PUT(HttpRequest.BodyPublishers.ofString("{\"cacheImageMinProjectionBytes\":4194304,\"cacheImageMinCalls\":50}")).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, saved.statusCode(), saved.body());
            assertFalse(Protocol.GSON.fromJson(saved.body(), com.google.gson.JsonObject.class).get("restartRequired").getAsBoolean());
            assertEquals(4194304, config.cacheImageMinProjectionBytes);
            assertEquals(50, AgentConfig.load(path).cacheImageMinCalls);
            var runtimeSettings = client.send(HttpRequest.newBuilder(URI.create(base + "/api/config")).header("Cookie", cookie)
                    .PUT(HttpRequest.BodyPublishers.ofString("{\"memoryRestartThresholdBytes\":3221225472,\"runtimeRecycleAfterTasks\":24}")).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, runtimeSettings.statusCode(), runtimeSettings.body());
            assertEquals(3L * 1024 * 1024 * 1024, config.memoryRestartThresholdBytes);
            assertEquals(24, AgentConfig.load(path).runtimeRecycleAfterTasks);
            var invalid = client.send(HttpRequest.newBuilder(URI.create(base + "/api/config")).header("Cookie", cookie)
                    .PUT(HttpRequest.BodyPublishers.ofString("{\"cacheImageMinCalls\":-1}")).build(), HttpResponse.BodyHandlers.ofString());
            assertNotEquals(200, invalid.statusCode());
            assertEquals(50, config.cacheImageMinCalls);
            var page = client.send(HttpRequest.newBuilder(URI.create(base + "/")).build(), HttpResponse.BodyHandlers.ofString());
            assertTrue(page.body().contains("id=\"cacheImageMb\""));
            assertTrue(page.body().contains("id=\"cacheImageCalls\""));
            assertTrue(page.body().contains("id=\"renderTimeoutSeconds\""));
            assertTrue(page.body().contains("id=\"userRenderLimitEnabled\""));
            assertTrue(page.body().contains("id=\"runtimeRecycleAfterTasks\""));
            assertFalse(page.body().contains("id=\"renderMode\""));
            assertTrue(page.body().contains("id=\"ffmpegPath\""));
            assertTrue(page.body().contains("id=\"videoWidth\""));
            assertTrue(page.body().contains("id=\"videoHeight\""));
            assertTrue(page.body().contains("id=\"videoDurationSeconds\""));
            assertTrue(page.body().contains("id=\"videoFramesPerSecond\""));
            assertTrue(page.body().contains("id=\"listenHost\""));
            assertTrue(page.body().contains("id=\"listenPort\""));
            assertTrue(page.body().contains("id=\"maxQueuedRequestMb\""));
            assertTrue(page.body().contains("id=\"exportKeepHashDirectories\""));
            assertTrue(page.body().contains("id=\"nightVisionEnabled\""));
            assertTrue(page.body().contains("id=\"outputDirectory\""));
            assertTrue(page.body().contains("id=\"announcementLegacyIndexPath\""));
            assertTrue(page.body().contains("需要 GPU"));
            var modeUpdate = client.send(HttpRequest.newBuilder(URI.create(base + "/api/config")).header("Cookie", cookie)
                    .PUT(HttpRequest.BodyPublishers.ofString("{\"videoWidth\":960,\"videoHeight\":540,\"videoDurationSeconds\":6,\"videoFramesPerSecond\":30,\"exportKeepHashDirectories\":true,\"maxQueuedRequestBytes\":134217728}")).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, modeUpdate.statusCode(), modeUpdate.body());
            assertFalse(Protocol.GSON.fromJson(modeUpdate.body(), com.google.gson.JsonObject.class).get("restartRequired").getAsBoolean());
            assertEquals(960, config.videoWidth);
            assertEquals(540, config.videoHeight);
            assertEquals(6, config.videoDurationSeconds);
            assertEquals(30, config.videoFramesPerSecond);
            assertTrue(config.exportKeepHashDirectories);
            assertEquals(134217728L, config.maxQueuedRequestBytes);
            var statusRes = client.send(HttpRequest.newBuilder(URI.create(base + "/api/status")).header("Cookie", cookie).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, statusRes.statusCode());
            var statusJson = Protocol.GSON.fromJson(statusRes.body(), com.google.gson.JsonObject.class);
            assertTrue(statusJson.has("runtimeAlive"));
            assertTrue(statusJson.has("cloudEnabled"));
            var limits = client.send(HttpRequest.newBuilder(URI.create(base + "/api/config")).header("Cookie", cookie)
                    .PUT(HttpRequest.BodyPublishers.ofString("{\"renderTimeoutMillis\":12000,\"userRenderLimitEnabled\":true,\"userRenderWindowSeconds\":30,\"userRenderMaxFiles\":2}")).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, limits.statusCode(), limits.body());
            assertFalse(Protocol.GSON.fromJson(limits.body(), com.google.gson.JsonObject.class).get("restartRequired").getAsBoolean());
            assertEquals(12000, config.renderTimeoutMillis);
            assertEquals(30, config.userRenderWindowSeconds);
            assertEquals(2, AgentConfig.load(path).userRenderMaxFiles);
            for (String invalidBody : java.util.List.of("{\"renderTimeoutMillis\":0}", "{\"userRenderWindowSeconds\":0}", "{\"userRenderMaxFiles\":0}")) {
                var rejected = client.send(HttpRequest.newBuilder(URI.create(base + "/api/config")).header("Cookie", cookie)
                        .PUT(HttpRequest.BodyPublishers.ofString(invalidBody)).build(), HttpResponse.BodyHandlers.ofString());
                assertNotEquals(200, rejected.statusCode());
                assertEquals(12000, config.renderTimeoutMillis);
                assertEquals(30, config.userRenderWindowSeconds);
                assertEquals(2, config.userRenderMaxFiles);
            }
            var logout = client.send(HttpRequest.newBuilder(URI.create(base + "/api/auth/logout")).header("Cookie", cookie)
                    .POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, logout.statusCode());
            var afterLogout = client.send(HttpRequest.newBuilder(URI.create(base + "/api/config")).header("Cookie", cookie).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(401, afterLogout.statusCode());
        }
    }
}
