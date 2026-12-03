package dev.qqbot.gpuagent;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import javax.imageio.ImageIO;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Consumer;

/**
 * Agent 与 Koishi 共用的文件缓存格式。哈希目录是热路径，index.json5 只用于人工查看和索引展示。
 * JSON5 文件写成严格 JSON 子集，Node、Gson 以及常见编辑器都可以直接读取。
 */
final class CacheStore {
    static final int FORMAT_VERSION = 21;
    private static final String LIGHTING_PROFILE = "top-light-v3-per-view-brightness-v2-bottom-base-150-v1-dynamic-fullbright-sim-y64-smart-fill-v5-no-beacon-beams-v1";
    private static final String INDEX_NAME = "index.json5";
    private static final String ABOUT_NAME = "about.json5";
    private static final String[] IMAGE_IDS = {"isometric", "isometric-reverse", "six-face"};
    private static final Gson PRETTY_GSON = new GsonBuilder().setPrettyPrinting().create();
    private final Path directory;
    private final AgentConfig config;
    private final Consumer<String> log;

    CacheStore(Path applicationRoot, AgentConfig config, Consumer<String> log) {
        this(applicationRoot, config, log, true);
    }

    CacheStore(Path applicationRoot, AgentConfig config, Consumer<String> log, boolean rebuildIndex) {
        this.config = config;
        this.log = log == null ? ignored -> {} : log;
        this.directory = config.cacheDirectory != null && !config.cacheDirectory.isBlank()
                ? Path.of(config.cacheDirectory).toAbsolutePath().normalize()
                : applicationRoot.resolve("litematic-renderer-cache").toAbsolutePath().normalize();
        try {
            if (rebuildIndex) ProjectionCacheIndex.rebuild(directory);
            if (rebuildIndex) cleanupExpiredTransientResults();
        } catch (IOException error) {
            this.log.accept("生成投影缓存索引失败，将在后续操作重试：" + error.getMessage());
        }
    }

    Path directory() { return directory; }

    String resourcePackFingerprint() {
        if (config.resourcePacks == null || config.resourcePacks.isEmpty()) return "none";
        StringBuilder value = new StringBuilder();
        for (AgentConfig.ResourcePackEntry pack : config.resourcePacks) {
            if (pack == null || !pack.enabled() || pack.path() == null || pack.path().isBlank()) continue;
            Path path = Path.of(pack.path()).toAbsolutePath().normalize();
            try {
                value.append("enabled|").append(packContentFingerprint(path)).append(';');
            } catch (IOException error) {
                value.append("missing|").append(path).append(';');
            }
        }
        return sha256(value.toString().getBytes(StandardCharsets.UTF_8));
    }

    String hash(byte[] schematic) { return sha256(schematic); }

    /**
     * Imports a source schematic into the shared cache. Imported archives intentionally do not
     * restore PNGs: the current render signature still has to validate every image before use.
     */
    ImportedProjection importProjection(byte[] schematic, String requestedFilename) throws IOException {
        if (schematic == null || schematic.length == 0) throw new IOException("投影文件为空");
        LitematicMetadata.validateNbtRoot(schematic);
        String fileHash = hash(schematic);
        Path entry = directory.resolve(fileHash);
        Files.createDirectories(entry);
        String storedFilename = storedFilename(entry, requestedFilename);
        Path projection = entry.resolve(storedFilename).normalize();
        if (!projection.startsWith(entry)) throw new IOException("投影文件名无效");
        boolean created = !Files.isRegularFile(projection);
        if (created) atomicWrite(projection, schematic);
        Path aboutPath = entry.resolve(ABOUT_NAME);
        if (!Files.isRegularFile(aboutPath)) {
            JsonObject about = new JsonObject();
            about.addProperty("缓存格式版本", FORMAT_VERSION);
            about.addProperty("文件哈希", fileHash);
            about.addProperty("投影文件名", nullToDefault(requestedFilename, storedFilename));
            about.addProperty("存储投影文件名", storedFilename);
            about.addProperty("投影大小", schematic.length);
            addProjectionSaveTime(about, schematic);
            about.addProperty("云端插件版本", "0");
            about.addProperty("本地工具版本", Main.VERSION);
            about.addProperty("有效工具版本", Main.VERSION);
            about.addProperty("有效工具", "待渲染");
            about.addProperty("Minecraft版本", RuntimeInstaller.MINECRAFT_VERSION);
            about.addProperty("Java版本", System.getProperty("java.version", "unknown"));
            about.addProperty("GPU", "imported");
            about.addProperty("材质包指纹", "");
            about.addProperty("夜视", config.nightVisionEnabled);
            about.addProperty("夜视亮度等级", Math.max(1, Math.min(15, config.nightVisionLevel)));
            about.addProperty("光照配置", LIGHTING_PROFILE);
            about.addProperty("出图配置识别数", "");
            about.addProperty("配置指纹", "");
            about.add("视角", new JsonArray());
            about.add("视角亮度", new JsonArray());
            about.add("图片", new JsonArray());
            about.addProperty("缓存调用次数", 0);
            about.addProperty("渲染次数", 0);
            about.addProperty("来源", "导入缓存");
            about.addProperty("缓存状态", "待重新渲染");
            about.addProperty("更新时间", Instant.now().toString());
            atomicWrite(aboutPath, PRETTY_GSON.toJson(about).getBytes(StandardCharsets.UTF_8));
        }
        updateIndex(fileHash, storedFilename);
        touch(entry);
        return new ImportedProjection(projection, created, fileHash);
    }

    String configurationFingerprint(RenderModels.Request request, String toolVersion, String packFingerprint) {
        return sha256(configurationPayload(request, toolVersion, packFingerprint).getBytes(StandardCharsets.UTF_8));
    }

    CacheHit lookup(RenderModels.Request request, byte[] schematic, String toolVersion, String packFingerprint) {
        return lookup(request, schematic, toolVersion, packFingerprint, true);
    }

    boolean isCurrent(RenderModels.Request request, byte[] schematic, String toolVersion, String packFingerprint) {
        return lookup(request, schematic, toolVersion, packFingerprint, false) != null;
    }

    private CacheHit lookup(RenderModels.Request request, byte[] schematic, String toolVersion,
                            String packFingerprint, boolean recordUsage) {
        String fileHash = hash(schematic);
        Path entry = directory.resolve(fileHash);
        Path aboutPath = entry.resolve(ABOUT_NAME);
        try {
            if (!Files.isDirectory(entry) || !Files.isRegularFile(aboutPath)) return null;
            JsonObject about = Protocol.GSON.fromJson(Files.readString(aboutPath), JsonObject.class);
            if (about == null || !fileHash.equals(string(about, "文件哈希"))) return null;
            if (!shouldCacheImages(schematic.length, longValue(about, "缓存调用次数"))) {
                invalidateImages(fileHash);
                return null;
            }
            String expectedSignature = configurationFingerprint(request, toolVersion, packFingerprint);
            String storedSignature = string(about, "出图配置识别数");
            if (storedSignature.isBlank()) storedSignature = string(about, "配置指纹");
            if (!expectedSignature.equals(storedSignature)) return null;
            JsonElement storedViews = about.get("视角");
            if (storedViews == null || !storedViews.equals(Protocol.GSON.toJsonTree(normalizedViews(request.views())))) return null;
            List<RenderModels.Image> images = new ArrayList<>();
            for (RenderModels.View view : request.views()) {
                Path imagePath = entry.resolve(imageName(view.id()));
                if (!Files.isRegularFile(imagePath) || !isPng(imagePath)) return null;
                var image = ImageIO.read(imagePath.toFile());
                if (image == null) return null;
                images.add(new RenderModels.Image(view.id(), imagePath.getFileName().toString(),
                        image.getWidth(), image.getHeight(), imagePath));
            }
            if (recordUsage) {
                about.addProperty("缓存调用次数", longValue(about, "缓存调用次数") + 1);
                about.addProperty("最近缓存调用时间", Instant.now().toString());
                atomicWrite(aboutPath, PRETTY_GSON.toJson(about).getBytes(StandardCharsets.UTF_8));
                touch(entry);
                evict(entry);
            }
            return new CacheHit(fileHash, entry, images, string(about, "GPU"));
        } catch (Exception error) {
            log.accept("缓存读取失败，将重新渲染：" + error.getMessage());
            return null;
        }
    }

    /** Removes stale rendered PNGs but deliberately keeps the source schematic and about.json5. */
    boolean invalidateImages(String fileHash) {
        if (fileHash == null || !fileHash.matches("[0-9a-fA-F]{64}")) return false;
        Path entry = directory.resolve(fileHash.toLowerCase(java.util.Locale.ROOT)).normalize();
        if (!entry.startsWith(directory) || !Files.isDirectory(entry)) return false;
        boolean removed = false;
        try (var files = Files.list(entry)) {
            for (Path path : files.filter(path -> path.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".png")).toList()) {
                removed |= Files.deleteIfExists(path);
            }
        } catch (IOException error) {
            log.accept("清理失效投影图片缓存失败：" + error.getMessage());
        }
        if (!removed) return false;
        Path aboutPath = entry.resolve(ABOUT_NAME);
        try {
            if (Files.isRegularFile(aboutPath)) {
                JsonObject about = Protocol.GSON.fromJson(Files.readString(aboutPath), JsonObject.class);
                if (about != null) {
                    about.add("图片", new JsonArray());
                    about.addProperty("缓存状态", "待重新渲染");
                    about.addProperty("缓存失效时间", Instant.now().toString());
                    atomicWrite(aboutPath, PRETTY_GSON.toJson(about).getBytes(StandardCharsets.UTF_8));
                }
            }
        } catch (Exception error) {
            log.accept("更新失效投影缓存记录失败：" + error.getMessage());
        }
        return true;
    }

    /** Marks a cached projection as used by the search/send workflow. */
    void recordUsage(Path entry) {
        if (entry == null) return;
        try {
            Path aboutPath = entry.resolve(ABOUT_NAME);
            if (!Files.isRegularFile(aboutPath)) return;
            JsonObject about = Protocol.GSON.fromJson(Files.readString(aboutPath), JsonObject.class);
            if (about == null) return;
            about.addProperty("缓存调用次数", longValue(about, "缓存调用次数") + 1);
            about.addProperty("最近缓存调用时间", Instant.now().toString());
            atomicWrite(aboutPath, PRETTY_GSON.toJson(about).getBytes(StandardCharsets.UTF_8));
            touch(entry);
        } catch (Exception error) {
            log.accept("更新投影缓存调用次数失败：" + error.getMessage());
        }
    }

    List<RenderModels.Image> save(RenderModels.Request request, List<RenderModels.Image> images,
                                  byte[] schematic, RenderModels.TaskMeta meta, String source,
                                  String toolVersion, String packFingerprint, long elapsedMillis, String gpu)
            throws IOException {
        String fileHash = hash(schematic);
        Path entry = directory.resolve(fileHash);
        Files.createDirectories(entry);
        String storedFilename = storedFilename(entry, request.filename());
        if (config.cacheKeepProjections) {
            Path projection = entry.resolve(storedFilename);
            if (!Files.exists(projection)) atomicWrite(projection, schematic);
        }

        JsonArray imageMetadata = new JsonArray();
        long calls = previousCallCount(entry) + 1;
        boolean persistImages = shouldCacheImages(schematic.length, calls);
        Path imageDirectory = persistImages ? entry : createTransientDirectory();
        try {
        if (!persistImages) invalidateImages(fileHash);
        List<RenderModels.Image> cachedImages = new ArrayList<>();
        for (RenderModels.Image image : images) {
            String filename = imageName(image.id());
            Path target = imageDirectory.resolve(filename);
            Path temporary = target.resolveSibling(filename + ".tmp");
            Files.copy(image.path(), temporary, StandardCopyOption.REPLACE_EXISTING);
            moveReplace(temporary, target);
            cachedImages.add(new RenderModels.Image(image.id(), filename, image.width(), image.height(), target));
            if (persistImages) {
                JsonObject item = new JsonObject();
                item.addProperty("id", image.id());
                item.addProperty("文件名", filename);
                item.addProperty("宽", image.width());
                item.addProperty("高", image.height());
                item.addProperty("大小", Files.size(target));
                item.addProperty("SHA-256", sha256(Files.readAllBytes(target)));
                imageMetadata.add(item);
            }
        }

        JsonObject about = new JsonObject();
        about.addProperty("缓存格式版本", FORMAT_VERSION);
        about.addProperty("文件哈希", fileHash);
        about.addProperty("投影文件名", request.filename());
        about.addProperty("存储投影文件名", storedFilename);
        about.addProperty("投影大小", schematic.length);
        addProjectionSaveTime(about, schematic);
        about.addProperty("云端插件版本", nullToDefault(request.pluginVersion(), "0"));
        about.addProperty("本地工具版本", Main.VERSION);
        about.addProperty("有效工具版本", Main.VERSION);
        about.addProperty("有效工具", "gpu-agent");
        about.addProperty("Minecraft版本", RuntimeInstaller.MINECRAFT_VERSION);
        about.addProperty("Java版本", System.getProperty("java.version", "unknown"));
        about.addProperty("GPU", nullToDefault(gpu, "unknown"));
        about.addProperty("材质包指纹", packFingerprint);
        about.addProperty("夜视", config.nightVisionEnabled);
        about.addProperty("夜视亮度等级", Math.max(1, Math.min(15, config.nightVisionLevel)));
        about.addProperty("方块高亮", config.effectiveBlockHighlightMode() != dev.qqbot.standalone.BlockHighlightMode.OFF);
        about.addProperty("光照配置", LIGHTING_PROFILE);
        String configurationFingerprint = configurationFingerprint(request, Main.VERSION, packFingerprint);
        about.addProperty("出图配置识别数", configurationFingerprint);
        about.addProperty("配置指纹", configurationFingerprint);
        about.add("视角", Protocol.GSON.toJsonTree(normalizedViews(request.views())));
        about.add("视角亮度", brightnessMetadata(request.views()));
        about.add("图片", imageMetadata);
        about.addProperty("缓存调用次数", calls);
        about.addProperty("图片缓存", persistImages);
        about.addProperty("渲染次数", previousRenderCount(entry) + 1);
        about.addProperty("最近缓存调用时间", Instant.now().toString());
        about.addProperty("来源", nullToDefault(source, "本地"));
        about.addProperty("群号", meta == null ? "-" : nullToDefault(meta.group(), "-"));
        about.addProperty("发送人", meta == null ? "-" : nullToDefault(meta.user(), "-"));
        about.addProperty("最近渲染耗时毫秒", elapsedMillis);
        about.addProperty("更新时间", Instant.now().toString());
        atomicWrite(entry.resolve(ABOUT_NAME), PRETTY_GSON.toJson(about).getBytes(StandardCharsets.UTF_8));
        updateIndex(fileHash, storedFilename);
        ProjectionCacheIndex.upsert(directory, fileHash, request.filename(), storedFilename);
        touch(entry);
        evict(entry);
        return cachedImages;
        } catch (IOException | RuntimeException | Error failure) {
            if (!persistImages) RenderModels.deleteTemporaryDirectory(imageDirectory);
            throw failure;
        }
    }

    private void cleanupExpiredTransientResults() throws IOException {
        Path parent = directory.resolve(".transient");
        if (!Files.isDirectory(parent)) return;
        long cutoff = System.currentTimeMillis() - java.time.Duration.ofDays(1).toMillis();
        try (var entries = Files.list(parent)) {
            for (Path entry : entries.filter(Files::isDirectory).toList()) {
                if (entry.getFileName().toString().startsWith("result-") && Files.getLastModifiedTime(entry).toMillis() < cutoff)
                    RenderModels.deleteTemporaryDirectory(entry);
            }
        }
    }

    boolean shouldCacheImages(long projectionBytes, long calls) {
        return projectionBytes > config.cacheImageMinProjectionBytes || calls > config.cacheImageMinCalls;
    }

    boolean shouldCacheImages(String hash) {
        Path entry = directory.resolve(hash);
        try {
            JsonObject about = Protocol.GSON.fromJson(Files.readString(entry.resolve(ABOUT_NAME)), JsonObject.class);
            return shouldCacheImages(longValue(about, "投影大小"), previousCallCount(entry));
        } catch (Exception ignored) { return false; }
    }

    Path createTransientDirectory() throws IOException {
        Path parent = directory.resolve(".transient");
        Files.createDirectories(parent);
        return Files.createTempDirectory(parent, "result-");
    }

    RenderModels.Result result(RenderModels.Request request, List<RenderModels.Image> images, long elapsed, boolean hit, String gpu) {
        Path parent = images.isEmpty() ? null : images.getFirst().path().getParent();
        Path temporary = parent != null && parent.getParent().equals(directory.resolve(".transient")) ? parent : null;
        return new RenderModels.Result(request.id(), images, elapsed, hit, gpu, temporary);
    }

    private long previousCallCount(Path entry) {
        try {
            Path aboutPath = entry.resolve(ABOUT_NAME);
            if (!Files.isRegularFile(aboutPath)) return 0;
            JsonObject about = Protocol.GSON.fromJson(Files.readString(aboutPath), JsonObject.class);
            return longValue(about, "缓存调用次数");
        } catch (Exception ignored) {
            return 0;
        }
    }

    private long previousRenderCount(Path entry) {
        try {
            Path aboutPath = entry.resolve(ABOUT_NAME);
            if (!Files.isRegularFile(aboutPath)) return 0;
            JsonObject about = Protocol.GSON.fromJson(Files.readString(aboutPath), JsonObject.class);
            return about != null && about.has("渲染次数")
                    ? longValue(about, "渲染次数") : longValue(about, "缓存调用次数");
        } catch (Exception ignored) {
            return 0;
        }
    }

    private static void addProjectionSaveTime(JsonObject about, byte[] schematic) {
        try {
            Long createdAt = LitematicMetadata.parse(schematic).createdAtMillis();
            if (createdAt != null) about.addProperty("投影保存时间", createdAt);
        } catch (IOException ignored) { }
    }

    private String storedFilename(Path entry, String requested) throws IOException {
        Path aboutPath = entry.resolve(ABOUT_NAME);
        if (Files.isRegularFile(aboutPath)) {
            try {
                JsonObject about = Protocol.GSON.fromJson(Files.readString(aboutPath), JsonObject.class);
                String stored = string(about, "存储投影文件名");
                if (!stored.isBlank()) return stored;
            } catch (RuntimeException ignored) { }
        }
        return safeProjectionFilename(requested);
    }

    private void updateIndex(String fileHash, String filename) throws IOException {
        Files.createDirectories(directory);
        Path index = directory.resolve(INDEX_NAME);
        JsonArray entries = new JsonArray();
        if (Files.isRegularFile(index)) {
            try {
                JsonElement parsed = Protocol.GSON.fromJson(Files.readString(index), JsonElement.class);
                if (parsed != null && parsed.isJsonArray()) entries = parsed.getAsJsonArray();
            } catch (RuntimeException ignored) { }
        }
        JsonArray updated = new JsonArray();
        boolean found = false;
        for (JsonElement element : entries) {
            if (!element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            String hash = string(item, "哈希值");
            if (fileHash.equals(hash)) {
                if (!found) { updated.add(indexEntry(filename, fileHash)); found = true; }
            } else if (hash.matches("[0-9a-fA-F]{64}")) {
                updated.add(indexEntry(string(item, "投影文件名称"), hash));
            }
        }
        if (!found) updated.add(indexEntry(filename, fileHash));
        atomicWrite(index, PRETTY_GSON.toJson(updated).getBytes(StandardCharsets.UTF_8));
    }

    private static JsonObject indexEntry(String filename, String hash) {
        JsonObject item = new JsonObject();
        item.addProperty("投影文件名称", filename == null || filename.isBlank() ? "schematic.litematic" : filename);
        item.addProperty("哈希值", hash);
        item.addProperty("相对路径", hash);
        return item;
    }

    /** Enforces independent recent/history image quotas; source projections are never evicted. */
    private void evict(Path protectedEntry) {
        long recentMaximum = Math.max(0, config.cacheRecentImageMaxBytes);
        long historicalMaximum = Math.max(0, config.cacheHistoricalImageMaxBytes);
        if (recentMaximum == Long.MAX_VALUE && historicalMaximum == Long.MAX_VALUE) return;
        try {
            if (!Files.isDirectory(directory)) return;
            List<Path> entries;
            try (var stream = Files.list(directory)) {
                entries = stream.filter(Files::isDirectory)
                        .filter(path -> path.getFileName().toString().matches("[0-9a-fA-F]{64}"))
                        .toList();
            }
            Path protectedPath = protectedEntry == null ? null : protectedEntry.toAbsolutePath().normalize();
            List<ImageCandidate> recentCandidates = new ArrayList<>();
            List<ImageCandidate> historicalCandidates = new ArrayList<>();
            long recentBytes = 0;
            long historicalBytes = 0;
            for (Path entry : entries) {
                boolean protectedCurrent = protectedPath != null && entry.toAbsolutePath().normalize().equals(protectedPath);
                long calls = 0;
                long savedAt = 0;
                try {
                    Path aboutPath = entry.resolve(ABOUT_NAME);
                    if (Files.isRegularFile(aboutPath)) {
                        JsonObject about = Protocol.GSON.fromJson(Files.readString(aboutPath), JsonObject.class);
                        calls = longValue(about, "缓存调用次数");
                        savedAt = longValue(about, "投影保存时间");
                    }
                } catch (Exception ignored) { }
                long lastUsed = modified(entry);
                boolean recent = isRecentProjection(savedAt);
                try (var stream = Files.list(entry)) {
                    for (Path image : stream.filter(path -> Files.isRegularFile(path)
                            && isCachedImage(path)).toList()) {
                        long imageBytes = fileSize(image);
                        if (recent) {
                            recentBytes += imageBytes;
                            if (!protectedCurrent) recentCandidates.add(new ImageCandidate(entry, image, calls, lastUsed, isSearchPreview(image)));
                        } else {
                            historicalBytes += imageBytes;
                            if (!protectedCurrent) historicalCandidates.add(new ImageCandidate(entry, image, calls, lastUsed, isSearchPreview(image)));
                        }
                    }
                }
            }
            List<Path> changedEntries = new ArrayList<>();
            recentBytes = evictPool(recentCandidates, recentBytes, recentMaximum, changedEntries);
            historicalBytes = evictPool(historicalCandidates, historicalBytes, historicalMaximum, changedEntries);
            for (Path entry : changedEntries) refreshImageMetadata(entry);
            if (recentBytes > recentMaximum) log.accept("近期投影图片缓存仍超过上限，受保护的当前投影无法清理");
            if (historicalBytes > historicalMaximum) log.accept("历史投影图片缓存仍超过上限，受保护的当前投影无法清理");
        } catch (Exception error) {
            log.accept("缓存清理失败：" + error.getMessage());
        }
    }

    private static long evictPool(List<ImageCandidate> candidates, long bytes, long maximum, List<Path> changedEntries) throws IOException {
        candidates.sort(Comparator.comparing(ImageCandidate::searchPreview)
                .thenComparingLong(ImageCandidate::calls)
                .thenComparingLong(ImageCandidate::lastUsed)
                .thenComparingLong(candidate -> -fileSize(candidate.path())));
        for (ImageCandidate candidate : candidates) {
            if (bytes <= maximum) break;
            long size = fileSize(candidate.path());
            if (size <= 0 || !Files.deleteIfExists(candidate.path())) continue;
            bytes -= size;
            if (!changedEntries.contains(candidate.entry())) changedEntries.add(candidate.entry());
        }
        return bytes;
    }

    private static boolean isRecentProjection(long savedAt) {
        long now = System.currentTimeMillis();
        return savedAt > 0 && savedAt <= now && now - savedAt <= 365L * 24 * 60 * 60 * 1000;
    }

    private static boolean isCachedImage(Path path) {
        String name = path.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
        return name.endsWith(".png") || name.equals("search-preview.jpg");
    }

    private static boolean isSearchPreview(Path path) {
        return path.getFileName().toString().equalsIgnoreCase("search-preview.jpg");
    }

    private void refreshImageMetadata(Path entry) throws IOException {
        Path aboutPath = entry.resolve(ABOUT_NAME);
        if (!Files.isRegularFile(aboutPath)) return;
        JsonObject about = Protocol.GSON.fromJson(Files.readString(aboutPath), JsonObject.class);
        if (about == null) return;
        about.add("图片", imageMetadata(entry));
        about.addProperty("最近缓存清理时间", Instant.now().toString());
        atomicWrite(aboutPath, PRETTY_GSON.toJson(about).getBytes(StandardCharsets.UTF_8));
    }

    private static JsonArray imageMetadata(Path entry) throws IOException {
        JsonArray result = new JsonArray();
        try (var stream = Files.list(entry)) {
            for (Path path : stream.filter(file -> Files.isRegularFile(file) && isCachedImage(file)).sorted().toList()) {
                var image = ImageIO.read(path.toFile());
                if (image == null) continue;
                JsonObject item = new JsonObject();
                item.addProperty("文件名", path.getFileName().toString());
                item.addProperty("宽", image.getWidth());
                item.addProperty("高", image.getHeight());
                item.addProperty("大小", Files.size(path));
                item.addProperty("SHA-256", sha256(Files.readAllBytes(path)));
                result.add(item);
            }
        }
        return result;
    }

    private static long fileSize(Path path) {
        try { return Files.size(path); } catch (IOException ignored) { return 0; }
    }

    private static long longValue(JsonObject object, String name) {
        if (object == null || !object.has(name) || object.get(name).isJsonNull()) return 0;
        try { return Math.max(0, object.get(name).getAsLong()); }
        catch (RuntimeException ignored) { return 0; }
    }

    private record ImageCandidate(Path entry, Path path, long calls, long lastUsed, boolean searchPreview) {}

    private static String imageName(String id) {
        if ("isometric".equals(id)) return "isometric.png";
        if ("isometric-reverse".equals(id)) return "isometric-reverse.png";
        if ("six-face".equals(id) || "six-faces".equals(id)) return "six-faces.png";
        String safe = id == null ? "view" : id.replaceAll("[^A-Za-z0-9._-]", "_");
        return (safe.isBlank() ? "view" : safe) + ".png";
    }

    static String safeProjectionFilename(String filename) {
        String value = filename == null ? "schematic.litematic" : filename.replace('\u0000', '_');
        int slash = Math.max(value.lastIndexOf('/'), value.lastIndexOf('\\'));
        if (slash >= 0) value = value.substring(slash + 1);
        value = value.replaceAll("[<>:\"/\\\\|?*\\p{Cntrl}]", "_").replaceAll("[. ]+$", "").trim();
        if (value.isBlank()) value = "schematic.litematic";
        String ext = ProjectionFormats.extensionOf(value);
        if (ext.isEmpty()) {
            ext = ".litematic";
            value += ext;
        }
        return value.length() > 180 ? value.substring(0, 180 - ext.length()) + ext : value;
    }

    private static boolean isPng(Path path) throws IOException {
        if (!Files.isRegularFile(path) || Files.size(path) < 8) return false;
        try (var input = Files.newInputStream(path)) {
            return java.util.Arrays.equals(input.readNBytes(8), new byte[] {(byte) 137, 80, 78, 71, 13, 10, 26, 10});
        }
    }

    private static void atomicWrite(Path target, byte[] bytes) throws IOException {
        Files.createDirectories(target.getParent());
        Path temporary = target.resolveSibling(target.getFileName() + ".tmp");
        Files.write(temporary, bytes);
        moveReplace(temporary, target);
    }

    private static void moveReplace(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void touch(Path path) {
        try { Files.setLastModifiedTime(path, java.nio.file.attribute.FileTime.from(Instant.now())); }
        catch (IOException ignored) { }
    }

    private static long size(Path path) {
        try (var stream = Files.walk(path)) { return stream.filter(Files::isRegularFile).mapToLong(file -> {
            try { return Files.size(file); } catch (IOException ignored) { return 0; }
        }).sum(); } catch (IOException ignored) { return 0; }
    }

    private static long modified(Path path) {
        try { return Files.getLastModifiedTime(path).toMillis(); } catch (IOException ignored) { return 0; }
    }

    private static void deleteTree(Path path) throws IOException {
        try (var stream = Files.walk(path)) {
            for (Path item : stream.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(item);
        }
    }

    private static String string(JsonObject object, String name) {
        if (object == null || !object.has(name) || object.get(name).isJsonNull()) return "";
        return object.get(name).getAsString();
    }

    private static String nullToEmpty(String value) { return value == null ? "" : value; }
    private static String nullToDefault(String value, String fallback) { return value == null || value.isBlank() ? fallback : value; }

    private String configurationPayload(RenderModels.Request request, String toolVersion, String packFingerprint) {
        JsonObject payload = new JsonObject();
        payload.addProperty("缓存格式版本", FORMAT_VERSION);
        payload.addProperty("请求版本", request == null ? 0 : request.version());
        payload.addProperty("Minecraft版本", RuntimeInstaller.MINECRAFT_VERSION);
        payload.addProperty("Java版本", System.getProperty("java.version", "unknown"));
        payload.addProperty("本地工具版本", nullToEmpty(toolVersion));
        payload.addProperty("云端插件版本", request == null ? "" : nullToEmpty(request.pluginVersion()));
        payload.addProperty("协议传入配置哈希", request == null ? "" : nullToEmpty(request.renderConfigSha256()));
        payload.addProperty("材质包配置档案", request == null ? "" : nullToEmpty(request.resourcePackProfile()));
        payload.addProperty("材质包指纹", nullToEmpty(packFingerprint));
        payload.addProperty("夜视", config.nightVisionEnabled);
        payload.addProperty("夜视亮度等级", Math.max(1, Math.min(15, config.nightVisionLevel)));
        dev.qqbot.standalone.BlockHighlightMode hlMode = config.effectiveBlockHighlightMode();
        if (hlMode == dev.qqbot.standalone.BlockHighlightMode.ALL) {
            payload.addProperty("方块高亮", true);
            payload.addProperty("方块高亮模式", "all");
            payload.addProperty("方块高亮颜色", AgentConfig.normalizeHexColor(config.blockHighlightDefaultColor, "#FFFFFF"));
            payload.addProperty("方块高亮粗细", config.blockHighlightThicknessFloat());
            payload.addProperty("方块高亮扩散", config.blockHighlightSpreadFloat());
            payload.addProperty("方块高亮发光版本", "glow-v4");
        } else if (hlMode == dev.qqbot.standalone.BlockHighlightMode.RULES) {
            payload.addProperty("方块高亮", true);
            payload.addProperty("方块高亮模式", "rules");
            JsonArray highlightRules = new JsonArray();
            for (dev.qqbot.standalone.BlockHighlightRule rule : config.activeBlockHighlights()) {
                JsonObject item = new JsonObject();
                item.addProperty("pattern", rule.pattern());
                item.addProperty("color", String.format(java.util.Locale.ROOT, "#%06X", rule.colorArgb() & 0xFFFFFF));
                highlightRules.add(item);
            }
            payload.add("方块高亮规则", highlightRules);
            payload.addProperty("方块高亮粗细", config.blockHighlightThicknessFloat());
            payload.addProperty("方块高亮扩散", config.blockHighlightSpreadFloat());
            payload.addProperty("方块高亮发光版本", "glow-v4");
        }
        payload.addProperty("光照配置", LIGHTING_PROFILE);
        payload.add("视角", Protocol.GSON.toJsonTree(normalizedViews(request == null ? null : request.views())));
        return Protocol.GSON.toJson(payload);
    }

    private static List<RenderModels.View> normalizedViews(List<RenderModels.View> views) {
        if (views == null) return List.of();
        return views.stream().map(view -> new RenderModels.View(view.id(), view.name(), view.yaw(), view.pitch(),
                view.zoom(), view.autoFill(), view.width(), view.height(), view.background(),
                view.transparentBackground(), view.supersampling(), view.brightnessFactor())).toList();
    }

    private static JsonArray brightnessMetadata(List<RenderModels.View> views) {
        JsonArray result = new JsonArray();
        if (views == null) return result;
        for (RenderModels.View view : views) {
            JsonObject item = new JsonObject();
            item.addProperty("id", view.id());
            item.addProperty("亮度百分比", Math.round(view.brightnessPercent()));
            item.addProperty("实际亮度倍率", view.brightnessFactor());
            item.addProperty("亮度基准倍率", RenderModels.brightnessBase(view.pitch()));
            result.add(item);
        }
        return result;
    }

    private static String packContentFingerprint(Path path) throws IOException {
        if (Files.isRegularFile(path)) return Files.size(path) + "|" + sha256File(path);
        if (!Files.isDirectory(path)) throw new IOException("资源包不存在: " + path);
        StringBuilder value = new StringBuilder();
        try (var stream = Files.walk(path)) {
            for (Path file : stream.filter(Files::isRegularFile).sorted().toList()) {
                value.append(path.relativize(file)).append('|').append(Files.size(file)).append('|')
                        .append(sha256File(file)).append(';');
            }
        }
        return sha256(value.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256File(Path path) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (var input = Files.newInputStream(path)) {
                byte[] buffer = new byte[64 * 1024];
                for (int read; (read = input.read(buffer)) >= 0;) {
                    if (read > 0) digest.update(buffer, 0, read);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private static String sha256(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (Exception error) { throw new IllegalStateException(error); }
    }

    record ImportedProjection(Path path, boolean created, String fileHash) {}

    record CacheHit(String fileHash, Path directory, List<RenderModels.Image> images, String gpu) {}
}
