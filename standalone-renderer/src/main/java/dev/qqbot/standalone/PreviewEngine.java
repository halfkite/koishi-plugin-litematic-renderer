package dev.qqbot.standalone;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 交互式与高速客户端外渲染门面：加载一次投影与材质并烘焙平滑光照网格，
 * 之后可渲染任意 yaw/pitch/zoom/分辨率 的单帧图像或高清视图。
 */
public final class PreviewEngine implements AutoCloseable {
    /** zoom=1.0 时画面占画布的比例，与命令行默认 fill 一致。 */
    public static final double DEFAULT_FILL = 0.82;

    private final SoftwareRenderer renderer;
    private final SoftwareRenderer.BakedMesh mesh;
    private final ResourcePacks ownedResources;
    private final int blockCount;
    /** 已渲染帧缓存：来回切换 180°/预设视角时直接命中，无需重新光栅化。 */
    private final Map<Long, BufferedImage> frameCache = new LinkedHashMap<>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Long, BufferedImage> eldest) { return size() > 48; }
    };

    private PreviewEngine(SoftwareRenderer renderer, SoftwareRenderer.BakedMesh mesh,
                          ResourcePacks ownedResources, int blockCount) {
        this.renderer = renderer;
        this.mesh = mesh;
        this.ownedResources = ownedResources;
        this.blockCount = blockCount;
    }

    /**
     * 加载投影并烘焙材质、平滑光照与可见面网格（独立持有 ResourcePacks，close 时释放）。
     */
    public static PreviewEngine load(Path litematic, Path minecraftJar, List<Path> resourcePacks) throws IOException {
        return load(litematic, minecraftJar, resourcePacks, RenderOptions.DEFAULT);
    }

    public static PreviewEngine load(Path litematic, Path minecraftJar, List<Path> resourcePacks, RenderOptions options)
            throws IOException {
        RenderCancellation.check();
        if (!Files.isRegularFile(litematic)) throw new IOException("投影文件不存在: " + litematic);
        if (!Files.exists(minecraftJar)) throw new IOException("基础材质包或客户端不存在: " + minecraftJar);
        ResourcePacks resources = new ResourcePacks(minecraftJar, resourcePacks == null ? List.of() : resourcePacks);
        try {
            ModelResolver models = new ModelResolver(resources);
            EntityModelResolver entityModels = new EntityModelResolver(resources, models);
            Litematic schematic = Litematic.read(litematic);
            SoftwareRenderer renderer = new SoftwareRenderer(schematic, models, entityModels, options);
            SoftwareRenderer.BakedMesh mesh = renderer.bakeMesh();
            return new PreviewEngine(renderer, mesh, resources, schematic.blocks().size());
        } catch (IOException | RuntimeException error) {
            try { resources.close(); } catch (IOException ignored) {}
            throw error;
        }
    }

    /**
     * 使用进程级材质包与模型缓存加载投影：重复渲染不同投影时无需重新解析资源包与方块模型 JSON。
     */
    public static PreviewEngine loadCached(Path litematic, Path basePack, List<Path> resourcePacks, RenderOptions options)
            throws IOException {
        RenderCancellation.check();
        if (!Files.isRegularFile(litematic)) throw new IOException("投影文件不存在: " + litematic);
        ResourcePackCache.Bundle bundle = ResourcePackCache.get(basePack, resourcePacks);
        Litematic schematic = Litematic.read(litematic);
        SoftwareRenderer renderer = new SoftwareRenderer(schematic, bundle.models(), bundle.entityModels(), options);
        SoftwareRenderer.BakedMesh mesh = renderer.bakeMesh();
        return new PreviewEngine(renderer, mesh, null, schematic.blocks().size());
    }

    public static void invalidateCache() {
        ResourcePackCache.invalidate();
    }

    public int blockCount() { return blockCount; }

    /**
     * 渲染一帧 size×size 的 ARGB 预览图（透明背景，由画布决定底色）。
     */
    public BufferedImage renderFrame(double yawDegrees, double pitchDegrees, double zoom, int size) {
        RenderCancellation.check();
        double fill = Math.max(0.05, Math.min(8.0, DEFAULT_FILL * zoom));
        long key = cacheKey(yawDegrees, pitchDegrees, fill, size);
        synchronized (frameCache) {
            BufferedImage cached = frameCache.get(key);
            if (cached != null) return cached;
        }
        BufferedImage frame = renderer.renderBaked(mesh, size, Math.toRadians(yawDegrees), Math.toRadians(pitchDegrees), fill);
        synchronized (frameCache) { frameCache.put(key, frame); }
        return frame;
    }

    /**
     * 使用多线程平滑光照软件管线直接渲染最终目标尺寸与视角配置的图像。
     */
    public BufferedImage renderView(double yawDegrees, double pitchDegrees, double zoom, boolean autoFill,
                                    int width, int height, int supersampling, int backgroundArgb,
                                    boolean transparentBackground, double brightness) {
        RenderCancellation.check();
        return renderer.renderView(mesh, new SoftwareRenderer.ViewSpec(
                width, height, supersampling, yawDegrees, pitchDegrees, zoom, autoFill,
                backgroundArgb, transparentBackground, brightness));
    }

    private static long cacheKey(double yawDegrees, double pitchDegrees, double fill, int size) {
        long yaw = Math.floorMod(Math.round(yawDegrees * 4), 1440);
        long pitch = Math.round(pitchDegrees * 4);
        long scaledFill = Math.round(fill * 1000);
        return ((yaw * 721 + pitch) * 262147 + scaledFill) * 4096 + size;
    }

    @Override public void close() throws IOException {
        if (ownedResources != null) ownedResources.close();
    }
}
