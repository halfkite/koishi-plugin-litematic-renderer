package dev.qqbot.gpuagent;

import dev.qqbot.standalone.PreviewEngine;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.zip.ZipFile;

/**
 * Manages the bundled vanilla Minecraft resource pack and optional custom base resource overrides
 * so image rendering works completely clientless without downloading Minecraft or launching a game window.
 */
final class VanillaResourceStore {
    static final String BUNDLED_RESOURCE_PATH = "/vanilla/vanilla-resources.zip";

    private VanillaResourceStore() {}

    static Path resolveBasePack(Path applicationRoot, AgentConfig config) throws IOException {
        Path resourcesDir = applicationRoot.resolve("resources");
        Path customOverride = resourcesDir.resolve("custom-vanilla.zip");
        if (Files.isRegularFile(customOverride)) {
            return customOverride;
        }
        if (config != null && config.localMinecraftClientPath != null && !config.localMinecraftClientPath.isBlank()) {
            Path configured = Path.of(config.localMinecraftClientPath.trim()).toAbsolutePath().normalize();
            if (Files.isRegularFile(configured)) {
                return configured;
            }
        }
        return ensureBundledExtracted(resourcesDir.resolve("vanilla-resources.zip"));
    }

    static Path peekBasePack(Path applicationRoot, AgentConfig config) {
        Path resourcesDir = applicationRoot.resolve("resources");
        Path customOverride = resourcesDir.resolve("custom-vanilla.zip");
        if (Files.isRegularFile(customOverride)) return customOverride;
        if (config != null && config.localMinecraftClientPath != null && !config.localMinecraftClientPath.isBlank()) {
            Path configured = Path.of(config.localMinecraftClientPath.trim()).toAbsolutePath().normalize();
            if (Files.isRegularFile(configured)) return configured;
        }
        return resourcesDir.resolve("vanilla-resources.zip");
    }

    static synchronized Path importCustomBasePack(Path applicationRoot, Path source) throws IOException {
        if (source == null) throw new IllegalArgumentException("材质包或客户端路径不能为空");
        Path normalized = source.toAbsolutePath().normalize();
        if (!Files.isRegularFile(normalized)) throw new IOException("指定文件不存在：" + normalized);
        validateVanillaArchive(normalized);

        Path resourcesDir = applicationRoot.resolve("resources");
        Files.createDirectories(resourcesDir);
        Path target = resourcesDir.resolve("custom-vanilla.zip");
        Path tmp = resourcesDir.resolve("custom-vanilla.zip.tmp");
        try {
            Files.copy(normalized, tmp, StandardCopyOption.REPLACE_EXISTING);
            moveAtomically(tmp, target);
            PreviewEngine.invalidateCache();
            return target;
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    static synchronized Path ensureBundledExtracted(Path target) throws IOException {
        Files.createDirectories(target.toAbsolutePath().normalize().getParent());
        long bundledSize = bundledSize();
        if (Files.isRegularFile(target) && bundledSize > 0 && Files.size(target) == bundledSize) {
            return target;
        }
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        try (InputStream in = VanillaResourceStore.class.getResourceAsStream(BUNDLED_RESOURCE_PATH)) {
            if (in == null) {
                throw new IOException("安装包缺少内置原版材质库：" + BUNDLED_RESOURCE_PATH);
            }
            Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
        }
        try {
            moveAtomically(tmp, target);
        } finally {
            Files.deleteIfExists(tmp);
        }
        return target;
    }

    private static long bundledSize() {
        try {
            var url = VanillaResourceStore.class.getResource(BUNDLED_RESOURCE_PATH);
            if (url == null) return -1L;
            var conn = url.openConnection();
            conn.setUseCaches(false);
            long len = conn.getContentLengthLong();
            try (InputStream ignored = conn.getInputStream()) {
                return len;
            }
        } catch (IOException ignored) {
            return -1L;
        }
    }

    static void validateVanillaArchive(Path archive) throws IOException {
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            boolean hasAssets = zip.stream().anyMatch(e -> e.getName().contains("assets/minecraft/"));
            if (!hasAssets) {
                throw new IOException("压缩包/JAR 中未找到 assets/minecraft/ 原版资源：" + archive.getFileName());
            }
        }
    }

    private static void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
