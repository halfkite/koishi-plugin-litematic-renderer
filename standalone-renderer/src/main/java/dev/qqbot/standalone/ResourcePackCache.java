package dev.qqbot.standalone;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Process-wide cache of parsed vanilla/custom resource packs and baked block models so repeated
 * clientless renders pay zero ZIP parsing and model-JSON resolution overhead.
 */
public final class ResourcePackCache {
    record Bundle(ResourcePacks resources, ModelResolver models, EntityModelResolver entityModels) {}

    private record PackStamp(Path path, long size, long modifiedMillis) {}
    private record CacheKey(PackStamp base, List<PackStamp> custom) {}

    private static CacheKey currentKey;
    private static Bundle currentBundle;
    private static final Object LOCK = new Object();

    private ResourcePackCache() {}

    static Bundle get(Path basePack, List<Path> customPacks) throws IOException {
        CacheKey requested = buildKey(basePack, customPacks);
        synchronized (LOCK) {
            if (currentBundle != null && requested.equals(currentKey)) {
                return currentBundle;
            }
            ResourcePacks resources = new ResourcePacks(basePack, customPacks == null ? List.of() : customPacks);
            try {
                ModelResolver models = new ModelResolver(resources);
                EntityModelResolver entityModels = new EntityModelResolver(resources, models);
                Bundle next = new Bundle(resources, models, entityModels);
                Bundle previous = currentBundle;
                currentBundle = next;
                currentKey = requested;
                if (previous != null) {
                    try { previous.resources().close(); } catch (IOException ignored) {}
                }
                return next;
            } catch (RuntimeException error) {
                try { resources.close(); } catch (IOException ignored) {}
                throw error;
            }
        }
    }

    /** Invalidates and closes cached resource packs (call when resource packs change). */
    public static void invalidate() {
        synchronized (LOCK) {
            Bundle previous = currentBundle;
            currentBundle = null;
            currentKey = null;
            if (previous != null) {
                try { previous.resources().close(); } catch (IOException ignored) {}
            }
        }
    }

    static TextureData textureData(BufferedImage image, ResourcePacks resources, Map<BufferedImage, TextureData> fallbackCache) {
        TextureData cached = resources != null ? resources.textureDataOrNull(image) : null;
        if (cached != null) return cached;
        return fallbackCache.computeIfAbsent(image, TextureData::new);
    }

    private static CacheKey buildKey(Path basePack, List<Path> customPacks) throws IOException {
        PackStamp base = stamp(basePack);
        List<PackStamp> custom = new ArrayList<>();
        if (customPacks != null) {
            for (Path pack : customPacks) {
                custom.add(stamp(pack));
            }
        }
        return new CacheKey(base, List.copyOf(custom));
    }

    private static PackStamp stamp(Path path) throws IOException {
        Path normalized = path.toAbsolutePath().normalize();
        if (!Files.exists(normalized)) {
            throw new IOException("Resource pack does not exist: " + normalized);
        }
        if (Files.isDirectory(normalized)) {
            return new PackStamp(normalized, -1L, Files.getLastModifiedTime(normalized).toMillis());
        }
        return new PackStamp(normalized, Files.size(normalized), Files.getLastModifiedTime(normalized).toMillis());
    }
}
