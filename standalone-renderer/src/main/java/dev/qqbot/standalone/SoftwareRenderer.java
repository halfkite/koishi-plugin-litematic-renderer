package dev.qqbot.standalone;

import dev.qqbot.standalone.Geometry.BakedModel;
import dev.qqbot.standalone.Geometry.Direction;
import dev.qqbot.standalone.Geometry.Quad;
import dev.qqbot.standalone.Geometry.Vec3;
import dev.qqbot.standalone.Geometry.Vertex;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;

final class SoftwareRenderer {
    record Settings(int resolution, int supersampling, double rotation, double slant, double fill,
                    String background, boolean transparentBackground) {}

    record ViewSpec(int width, int height, int supersampling, double yawDegrees, double pitchDegrees,
                    double zoom, boolean autoFill, int backgroundArgb, boolean transparentBackground,
                    double brightness) {}

    private record OrthographicView(String[] glyph, double yaw, double pitch) {}

    private record Camera(double yaw, double pitch, double cosYaw, double sinYaw,
                          double cosPitch, double sinPitch, double scale,
                          double centerX, double centerY, int width, int height) {
        static Camera create(double yaw, double pitch, double scale, double centerX, double centerY, int width, int height) {
            return new Camera(yaw, pitch, Math.cos(yaw), Math.sin(yaw),
                    Math.cos(pitch), Math.sin(pitch), scale, centerX, centerY, width, height);
        }
    }

    private static final List<OrthographicView> SIX_FACES = List.of(
        new OrthographicView(new String[]{
            "0000011000000000", "0000011000000000", "0000011000000000", "0000011000000000",
            "0000011111110000", "0000011111110000", "0000011000000000", "0000011000000000",
            "0000011000000000", "0000011000000000", "0000011000000000", "0000011000000000",
            "1111111111111000", "0000000000000000", "0000000000000000", "0000000000000000"
        }, 0, Math.PI / 2),
        new OrthographicView(new String[]{
            "0000000000000000", "1111111111111000", "0000011000000000", "0000011000000000",
            "0000011000000000", "0000011010000000", "0000011011000000", "0000011001100000",
            "0000011000110000", "0000011000000000", "0000011000000000", "0000011000000000",
            "0000011000000000", "0000000000000000", "0000000000000000", "0000000000000000"
        }, Math.PI, -Math.PI / 2),
        new OrthographicView(new String[]{
            "0000011000000000", "0000010000000000", "0111111111110000", "0000100000000000",
            "0001001100000000", "0011001100000000", "0110001100000000", "0111111111110000",
            "0000001100000000", "0001001101100000", "0011001100110000", "0110001100011000",
            "0100011000000000", "0000000000000000", "0000000000000000", "0000000000000000"
        }, -Math.PI / 2, 0),
        new OrthographicView(new String[]{
            "0000001000000000", "1111111111111000", "0000001000000000", "0000001000000000",
            "1111111111110000", "1100100010010000", "1100110110010000", "1101111111010000",
            "1100001000010000", "1111111111110000", "1100001000010000", "1100001000010000",
            "1100001000110000", "0000000000000000", "0000000000000000", "0000000000000000"
        }, 0, 0),
        new OrthographicView(new String[]{
            "0000000000000000", "1111111111111000", "0000010100000000", "0000010100000000",
            "0111111111110000", "0100010100010000", "0100100100010000", "0100100100010000",
            "0101100111010000", "0101000000010000", "0100000000010000", "0111111111110000",
            "0100000000010000", "0000000000000000", "0000000000000000", "0000000000000000"
        }, Math.PI / 2, 0),
        new OrthographicView(new String[]{
            "0000100110000000", "0000100110000000", "0000100110000000", "0000100110000000",
            "1111100110110000", "0000100111100000", "0000100110000000", "0000100110000000",
            "0000100110000000", "0000100110000000", "0111100110001000", "1100100110001000",
            "0000100011111000", "0000000000000000", "0000000000000000", "0000000000000000"
        }, Math.PI, 0)
    );

    private static final int MIN_BEACON_BEAM_HEIGHT = 16;
    private static final double SMART_FRAME_FILL = 0.90;
    private static final float[] AO_CURVE = {1.00f, 0.83f, 0.68f, 0.53f};
    // Subtle sun highlight vector (normalized (0.32, 0.86, 0.39))
    private static final double SUN_X = 0.32046;
    private static final double SUN_Y = 0.86124;
    private static final double SUN_Z = 0.39056;

    private final Litematic schematic;
    private final ModelResolver models;
    private final EntityModelResolver entityModels;
    private final RenderOptions options;
    private final VoxelGrid voxelGrid;
    private final BlockEntityMap blockEntities;
    private final LightField lightField;
    private final Map<Integer, BufferedImage> beamTextures = new HashMap<>();
    private final Map<BufferedImage, TextureData> localTextureData = new ConcurrentHashMap<>();

    SoftwareRenderer(Litematic schematic, ModelResolver models, EntityModelResolver entityModels) {
        this(schematic, models, entityModels, RenderOptions.DEFAULT);
    }

    SoftwareRenderer(Litematic schematic, ModelResolver models, EntityModelResolver entityModels, RenderOptions options) {
        this.schematic = schematic;
        this.models = models;
        this.entityModels = entityModels;
        this.options = options == null ? RenderOptions.DEFAULT : options;
        this.voxelGrid = new VoxelGrid(schematic.bounds(), schematic.blocks());
        this.blockEntities = new BlockEntityMap(schematic.blockEntities());
        this.lightField = LightField.compute(schematic, voxelGrid, models, this.options);
    }

    void render(Settings settings, double rotation, Path output) throws IOException {
        BufferedImage image = renderImage(settings, Math.toRadians(rotation), Math.toRadians(settings.slant()));
        ImageIO.write(image, "PNG", output.toFile());
    }

    /**
     * 烘焙“可见面网格”：在剔除隐藏邻面与计算每顶点平滑光照/AO 后展平为原始数组，
     * 之后每次 renderView / renderBaked 只需并行投影、剔除背面并高速光栅化。
     */
    BakedMesh bakeMesh() {
        RenderCancellation.check();
        models.prefetchBlockEntitySkins(schematic.blockEntities());
        FloatArray opaquePositions = new FloatArray();
        FloatArray opaqueUvs = new FloatArray();
        List<TextureData> opaqueTextures = new ArrayList<>();
        IntArray opaqueTints = new IntArray();
        FloatArray opaqueVertexShades = new FloatArray();
        ByteArray opaqueCullable = new ByteArray();

        FloatArray translucentPositions = new FloatArray();
        FloatArray translucentUvs = new FloatArray();
        List<TextureData> translucentTextures = new ArrayList<>();
        IntArray translucentTints = new IntArray();
        FloatArray translucentVertexShades = new FloatArray();
        ByteArray translucentCullable = new ByteArray();

        boolean collectHighlights = options.hasRuleBlockHighlights();
        FloatArray highlightPositions = new FloatArray();
        FloatArray highlightUvs = new FloatArray();
        List<TextureData> highlightTextures = new ArrayList<>();
        IntArray highlightColors = new IntArray();
        ByteArray highlightCullable = new ByteArray();

        float[] shadeScratch = new float[4];

        List<Litematic.Block> blocks = schematic.blocks();
        for (int index = 0; index < blocks.size(); index++) {
            if ((index & 4095) == 0) RenderCancellation.check();
            Litematic.Block block = blocks.get(index);
            Litematic.BlockEntity blockEntity = blockEntities.get(block.x(), block.y(), block.z());
            BakedModel model = models.resolve(block.state(), blockEntity);
            boolean emissive = isEmissive(block.state());
            boolean fullCubeEmissive = emissive && isFullCubeEmissive(block.state());
            Integer highlightColor = collectHighlights
                    ? BlockHighlightRule.matchColor(options.blockHighlights(), block.state().name())
                    : null;

            for (Quad quad : model.quads()) {
                TextureData texData = textureData(quad.texture());
                if (highlightColor != null) {
                    appendHighlightQuad(highlightPositions, highlightUvs, highlightTextures, highlightColors,
                            highlightCullable, quad, texData, block.x(), block.y(), block.z(), highlightColor);
                }
                if (hiddenByNeighbor(block.x(), block.y(), block.z(), block.state(), quad.cullFace())) continue;
                int tint = tint(block.state(), quad.tintIndex());
                computeVertexShades(block.x(), block.y(), block.z(), quad, emissive, fullCubeEmissive, shadeScratch);
                if (models.isTranslucentQuad(block.state(), quad)) {
                    appendQuad(translucentPositions, translucentUvs, translucentTextures, translucentTints,
                            translucentVertexShades, translucentCullable, quad, texData,
                            block.x(), block.y(), block.z(), tint, shadeScratch, quad.cullable());
                } else {
                    appendQuad(opaquePositions, opaqueUvs, opaqueTextures, opaqueTints,
                            opaqueVertexShades, opaqueCullable, quad, texData,
                            block.x(), block.y(), block.z(), tint, shadeScratch, quad.cullable());
                }
            }

            if (ModelResolver.isWaterlogged(block.state())) {
                BakedModel waterModel = models.waterloggedFluidModel();
                boolean waterAbove = isWaterOrWaterlogged(voxelGrid.get(block.x(), block.y() + 1, block.z()));
                for (Quad waterQuad : waterModel.quads()) {
                    TextureData texData = textureData(waterQuad.texture());
                    if (highlightColor != null) {
                        appendHighlightFluidQuad(highlightPositions, highlightUvs, highlightTextures, highlightColors,
                                highlightCullable, waterQuad, texData, block.x(), block.y(), block.z(),
                                highlightColor, waterAbove);
                    }
                    if (hiddenByWaterNeighbor(block.x(), block.y(), block.z(), waterQuad.cullFace())) continue;
                    int tint = tint(new Litematic.BlockState("minecraft:water", Map.of()), waterQuad.tintIndex());
                    computeVertexShades(block.x(), block.y(), block.z(), waterQuad, false, false, shadeScratch);
                    appendFluidQuad(translucentPositions, translucentUvs, translucentTextures, translucentTints,
                            translucentVertexShades, translucentCullable, waterQuad, texData,
                            block.x(), block.y(), block.z(), tint, shadeScratch, waterAbove);
                }
            }
        }

        for (Litematic.Entity entity : schematic.entities()) {
            RenderCancellation.check();
            BakedModel model = entityModels.resolve(entity);
            int bx = (int) Math.floor(entity.x());
            int by = (int) Math.floor(entity.y());
            int bz = (int) Math.floor(entity.z());
            float entityLight = lightField.lightMultiplier(bx, by, bz);
            for (Quad quad : model.quads()) {
                TextureData texData = textureData(quad.texture());
                float shade;
                if (!quad.shade()) {
                    shade = 1.0f;
                } else {
                    double card = entityQuadDirectional(quad);
                    shade = (float) clamp(card * (options.smoothLighting() ? (0.45 + 0.55 * entityLight) : 1.0), 0.35, 1.0);
                }
                shadeScratch[0] = shadeScratch[1] = shadeScratch[2] = shadeScratch[3] = shade;
                if (texData.hasPartialAlpha) {
                    appendQuad(translucentPositions, translucentUvs, translucentTextures, translucentTints,
                            translucentVertexShades, translucentCullable, quad, texData,
                            entity.x(), entity.y(), entity.z(), 0xffffff, shadeScratch, quad.cullable());
                } else {
                    appendQuad(opaquePositions, opaqueUvs, opaqueTextures, opaqueTints,
                            opaqueVertexShades, opaqueCullable, quad, texData,
                            entity.x(), entity.y(), entity.z(), 0xffffff, shadeScratch, quad.cullable());
                }
            }
        }

        if (options.includeBeaconBeams()) {
            appendBeaconBeams(translucentPositions, translucentUvs, translucentTextures, translucentTints,
                    translucentVertexShades, translucentCullable);
        }

        return new BakedMesh(
                opaquePositions.toArray(), opaqueUvs.toArray(), opaqueTextures.toArray(new TextureData[0]),
                opaqueTints.toArray(), opaqueVertexShades.toArray(), opaqueCullable.toArray(),
                translucentPositions.toArray(), translucentUvs.toArray(), translucentTextures.toArray(new TextureData[0]),
                translucentTints.toArray(), translucentVertexShades.toArray(), translucentCullable.toArray(),
                highlightPositions.toArray(), highlightUvs.toArray(), highlightTextures.toArray(new TextureData[0]),
                highlightColors.toArray(), highlightCullable.toArray(),
                schematic.bounds());
    }

    BufferedImage renderBaked(BakedMesh mesh, int resolution, double yaw, double pitch, double fill) {
        return renderView(mesh, new ViewSpec(resolution, resolution, 1,
                Math.toDegrees(yaw), Math.toDegrees(pitch), fill / PreviewEngine.DEFAULT_FILL,
                false, 0, true, 1.0), true, fill);
    }

    BufferedImage renderView(BakedMesh mesh, ViewSpec view) {
        return renderView(mesh, view, false, 1.0);
    }

    private BufferedImage renderView(BakedMesh mesh, ViewSpec view, boolean explicitFillMode, double explicitFill) {
        RenderCancellation.check();
        int ss = Math.max(1, Math.min(4, view.supersampling()));
        int outWidth = Math.max(1, view.width());
        int outHeight = Math.max(1, view.height());
        int width = Math.multiplyExact(outWidth, ss);
        int height = Math.multiplyExact(outHeight, ss);

        double yawRad = Math.toRadians(view.yawDegrees());
        double pitchRad = Math.toRadians(view.pitchDegrees());
        Camera camera = explicitFillMode
                ? cameraFromBounds(mesh.bounds(), yawRad, pitchRad, width, height, explicitFill)
                : cameraForView(mesh, yawRad, pitchRad, width, height, view.zoom(), view.autoFill());

        boolean wholeHighlight = options.hasWholeSchematicHighlight();
        int opaqueBgPixel = 0xff000000 | (view.backgroundArgb() & 0xffffff);
        int renderBgPixel = (wholeHighlight || view.transparentBackground()) ? 0 : opaqueBgPixel;
        int[] pixels = new int[width * height];
        if (renderBgPixel != 0) Arrays.fill(pixels, renderBgPixel);
        float[] depth = new float[pixels.length];
        Arrays.fill(depth, Float.NEGATIVE_INFINITY);
        float brightness = (float) Math.max(0.25, Math.min(3.0, Double.isFinite(view.brightness()) ? view.brightness() : 1.0));

        // 1. Opaque / cutout pass (writes depth)
        drawOpaqueLayer(mesh, camera, pixels, depth, width, height, brightness);

        // 2. Translucent pass (sorted back-to-front, blends cleanly over opaque & background)
        drawTranslucentLayer(mesh, camera, pixels, depth, width, height, brightness);

        int[] finalPixels = ss == 1
                ? pixels
                : downsampleBox(pixels, width, height, outWidth, outHeight, ss,
                        wholeHighlight || view.transparentBackground(), renderBgPixel);

        // 3. Whole-schematic luminous contour OR per-block through-wall outline pass
        if (wholeHighlight) {
            int allColor = options.blockHighlightAllColor();
            int[] silhouette = new int[finalPixels.length];
            for (int i = 0; i < finalPixels.length; i++) {
                int p = finalPixels[i];
                int alpha = p >>> 24;
                if (alpha > 8) {
                    silhouette[i] = allColor;
                }
                if (!view.transparentBackground()) {
                    finalPixels[i] = alpha == 0 ? opaqueBgPixel
                            : alpha >= 254 ? (0xFF000000 | (p & 0xFFFFFF))
                            : blend(p, opaqueBgPixel, alpha);
                }
            }
            BlockOutlineCompositor.composite(finalPixels, silhouette, outWidth, outHeight, view.transparentBackground(), true,
                    options.blockHighlightThickness(), options.blockHighlightSpread());
        } else if (mesh.highlightColors().length > 0) {
            Camera outCamera = ss == 1
                    ? camera
                    : Camera.create(camera.yaw(), camera.pitch(), camera.scale() / ss,
                            camera.centerX(), camera.centerY(), outWidth, outHeight);
            int[] silhouette = new int[outWidth * outHeight];
            float[] silDepth = new float[silhouette.length];
            Arrays.fill(silDepth, Float.NEGATIVE_INFINITY);
            drawHighlightSilhouette(mesh, outCamera, silhouette, silDepth, outWidth, outHeight);
            BlockOutlineCompositor.composite(finalPixels, silhouette, outWidth, outHeight, view.transparentBackground(), false,
                    options.blockHighlightThickness(), options.blockHighlightSpread());
        }

        BufferedImage image = new BufferedImage(outWidth, outHeight, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, outWidth, outHeight, finalPixels, 0, outWidth);
        return image;
    }

    BufferedImage renderImage(Settings settings, double yaw, double pitch) {
        BakedMesh mesh = bakeMesh();
        int bg = parseColor(settings.background());
        return renderView(mesh, new ViewSpec(settings.resolution(), settings.resolution(), settings.supersampling(),
                Math.toDegrees(yaw), Math.toDegrees(pitch), 1.0, false, bg,
                settings.transparentBackground(), 1.0), true, settings.fill());
    }

    void renderSixFaces(Settings settings, int outputSize, String layout, Path output) throws IOException {
        int size = clamp(outputSize, 128, 4096);
        int gap = Math.max(4, (int) Math.round(size * 0.01));
        boolean vertical = "vertical".equals(layout);
        int columns = vertical ? 2 : 3;
        int rows = vertical ? 3 : 2;
        int tileSize = (size - gap * ((vertical ? rows : columns) + 1)) / (vertical ? rows : columns);
        int width = vertical ? columns * tileSize + gap * (columns + 1) : size;
        int height = vertical ? size : rows * tileSize + gap * (rows + 1);
        int imageType = settings.transparentBackground() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB;
        BufferedImage target = new BufferedImage(width, height, imageType);
        Graphics2D graphics = target.createGraphics();
        if (!settings.transparentBackground()) {
            graphics.setColor(new Color(parseColor(settings.background()), true));
            graphics.fillRect(0, 0, width, height);
        }
        BakedMesh mesh = bakeMesh();
        int bg = parseColor(settings.background());
        double tileFill = Math.max(0.90, settings.fill());
        for (int index = 0; index < SIX_FACES.size(); index++) {
            OrthographicView view = SIX_FACES.get(index);
            int column = index % columns;
            int row = index / columns;
            int x = gap + column * (tileSize + gap);
            int y = gap + row * (tileSize + gap);
            BufferedImage tile = renderView(mesh, new ViewSpec(tileSize, tileSize, settings.supersampling(),
                    Math.toDegrees(view.yaw()), Math.toDegrees(view.pitch()), 1.0, false, bg,
                    settings.transparentBackground(), 1.0), true, tileFill);
            graphics.drawImage(tile, x, y, null);
            drawFaceLabel(graphics, view.glyph(), x, y, tileSize, gap);
        }
        graphics.dispose();
        ImageIO.write(target, "PNG", output.toFile());
    }

    private void drawOpaqueLayer(BakedMesh mesh, Camera camera, int[] pixels, float[] depth,
                                 int width, int height, float brightness) {
        int quads = mesh.opaqueTints().length;
        if (quads == 0) return;

        float[] positions = mesh.opaquePositions();
        float[] uvs = mesh.opaqueUvs();
        TextureData[] textures = mesh.opaqueTextures();
        int[] tints = mesh.opaqueTints();
        float[] shades = mesh.opaqueVertexShades();
        byte[] cullable = mesh.opaqueCullable();

        double cosYaw = camera.cosYaw(), sinYaw = camera.sinYaw();
        double cosPitch = camera.cosPitch(), sinPitch = camera.sinPitch();
        double scale = camera.scale(), centerX = camera.centerX(), centerY = camera.centerY();
        double halfW = width * 0.5, halfH = height * 0.5;

        // Project & filter quads once into compact active arrays
        float[] px = new float[quads * 4];
        float[] py = new float[quads * 4];
        float[] pz = new float[quads * 4];
        int[] origIdx = new int[quads];
        short[] qMinY = new short[quads];
        short[] qMaxY = new short[quads];
        int active = 0;

        for (int q = 0; q < quads; q++) {
            if ((q & 2047) == 0) RenderCancellation.check();
            int basePos = q * 12;
            int dst = active * 4;

            float x0 = projectAndCheck(positions, basePos, cosYaw, sinYaw, cosPitch, sinPitch, scale, centerX, centerY, halfW, halfH, px, py, pz, dst);
            float x1 = projectAndCheck(positions, basePos + 3, cosYaw, sinYaw, cosPitch, sinPitch, scale, centerX, centerY, halfW, halfH, px, py, pz, dst + 1);
            float x2 = projectAndCheck(positions, basePos + 6, cosYaw, sinYaw, cosPitch, sinPitch, scale, centerX, centerY, halfW, halfH, px, py, pz, dst + 2);
            float x3 = projectAndCheck(positions, basePos + 9, cosYaw, sinYaw, cosPitch, sinPitch, scale, centerX, centerY, halfW, halfH, px, py, pz, dst + 3);

            float minX = Math.min(Math.min(x0, x1), Math.min(x2, x3));
            float maxX = Math.max(Math.max(x0, x1), Math.max(x2, x3));
            if (maxX < 0 || minX >= width) continue;

            float y0 = py[dst], y1 = py[dst + 1], y2 = py[dst + 2], y3 = py[dst + 3];
            float minY = Math.min(Math.min(y0, y1), Math.min(y2, y3));
            float maxY = Math.max(Math.max(y0, y1), Math.max(y2, y3));
            if (maxY < 0 || minY >= height) continue;

            if (cullable[q] != 0) {
                double area1 = edge(x0, y0, x1, y1, x2, y2);
                double area2 = edge(x0, y0, x2, y2, x3, y3);
                if (area1 >= 1e-5 && area2 >= 1e-5) continue;
            }

            qMinY[active] = (short) Math.max(0, (int) Math.floor(minY));
            qMaxY[active] = (short) Math.min(height - 1, (int) Math.ceil(maxY));
            origIdx[active] = q;
            active++;
        }

        if (active == 0) return;

        final int activeCount = active;
        int cores = Runtime.getRuntime().availableProcessors();
        int bands = (height >= 128 && activeCount >= 64 && cores > 1)
                ? Math.min(height / 32, Math.min(24, cores * 2)) : 1;
        if (bands <= 1) {
            rasterizeOpaqueRange(0, height - 1, activeCount, origIdx, qMinY, qMaxY,
                    px, py, pz, uvs, shades, textures, tints, pixels, depth, width, brightness);
        } else {
            IntStream.range(0, bands).parallel().forEach(band -> {
                int y0 = band * height / bands;
                int y1 = (band + 1) * height / bands - 1;
                if (y0 <= y1) {
                    rasterizeOpaqueRange(y0, y1, activeCount, origIdx, qMinY, qMaxY,
                            px, py, pz, uvs, shades, textures, tints, pixels, depth, width, brightness);
                }
            });
        }
    }

    private static void rasterizeOpaqueRange(int bandMinY, int bandMaxY, int activeCount, int[] origIdx,
                                             short[] qMinY, short[] qMaxY,
                                             float[] px, float[] py, float[] pz,
                                             float[] uvs, float[] shades, TextureData[] textures, int[] tints,
                                             int[] pixels, float[] depth, int width, float brightness) {
        for (int a = 0; a < activeCount; a++) {
            if ((a & 4095) == 0) RenderCancellation.check();
            if (qMaxY[a] < bandMinY || qMinY[a] > bandMaxY) continue;
            int q = origIdx[a];
            int p = a * 4;
            int uv = q * 8;
            int sh = q * 4;
            TextureData tex = textures[q];
            int tint = tints[q];

            float s0 = shades[sh], s1 = shades[sh + 1], s2 = shades[sh + 2], s3 = shades[sh + 3];
            if (s0 + s2 >= s1 + s3) {
                triangleBand(
                        px[p], py[p], pz[p], uvs[uv], uvs[uv + 1], s0,
                        px[p + 1], py[p + 1], pz[p + 1], uvs[uv + 2], uvs[uv + 3], s1,
                        px[p + 2], py[p + 2], pz[p + 2], uvs[uv + 4], uvs[uv + 5], s2,
                        tex, tint, brightness, pixels, depth, width, bandMinY, bandMaxY, true);
                triangleBand(
                        px[p], py[p], pz[p], uvs[uv], uvs[uv + 1], s0,
                        px[p + 2], py[p + 2], pz[p + 2], uvs[uv + 4], uvs[uv + 5], s2,
                        px[p + 3], py[p + 3], pz[p + 3], uvs[uv + 6], uvs[uv + 7], s3,
                        tex, tint, brightness, pixels, depth, width, bandMinY, bandMaxY, true);
            } else {
                triangleBand(
                        px[p], py[p], pz[p], uvs[uv], uvs[uv + 1], s0,
                        px[p + 1], py[p + 1], pz[p + 1], uvs[uv + 2], uvs[uv + 3], s1,
                        px[p + 3], py[p + 3], pz[p + 3], uvs[uv + 6], uvs[uv + 7], s3,
                        tex, tint, brightness, pixels, depth, width, bandMinY, bandMaxY, true);
                triangleBand(
                        px[p + 1], py[p + 1], pz[p + 1], uvs[uv + 2], uvs[uv + 3], s1,
                        px[p + 2], py[p + 2], pz[p + 2], uvs[uv + 4], uvs[uv + 5], s2,
                        px[p + 3], py[p + 3], pz[p + 3], uvs[uv + 6], uvs[uv + 7], s3,
                        tex, tint, brightness, pixels, depth, width, bandMinY, bandMaxY, true);
            }
        }
    }

    private void drawTranslucentLayer(BakedMesh mesh, Camera camera, int[] pixels, float[] depth,
                                      int width, int height, float brightness) {
        int quads = mesh.translucentTints().length;
        if (quads == 0) return;

        float[] positions = mesh.translucentPositions();
        float[] uvs = mesh.translucentUvs();
        TextureData[] textures = mesh.translucentTextures();
        int[] tints = mesh.translucentTints();
        float[] shades = mesh.translucentVertexShades();
        byte[] cullable = mesh.translucentCullable();

        double cosYaw = camera.cosYaw(), sinYaw = camera.sinYaw();
        double cosPitch = camera.cosPitch(), sinPitch = camera.sinPitch();
        double scale = camera.scale(), centerX = camera.centerX(), centerY = camera.centerY();
        double halfW = width * 0.5, halfH = height * 0.5;

        float[] px = new float[quads * 4];
        float[] py = new float[quads * 4];
        float[] pz = new float[quads * 4];
        float[] avgDepth = new float[quads];
        int[] activeOrder = new int[quads];
        int[] origIdx = new int[quads];
        short[] qMinY = new short[quads];
        short[] qMaxY = new short[quads];
        int active = 0;

        for (int q = 0; q < quads; q++) {
            if ((q & 2047) == 0) RenderCancellation.check();
            int basePos = q * 12;
            int dst = active * 4;

            float x0 = projectAndCheck(positions, basePos, cosYaw, sinYaw, cosPitch, sinPitch, scale, centerX, centerY, halfW, halfH, px, py, pz, dst);
            float x1 = projectAndCheck(positions, basePos + 3, cosYaw, sinYaw, cosPitch, sinPitch, scale, centerX, centerY, halfW, halfH, px, py, pz, dst + 1);
            float x2 = projectAndCheck(positions, basePos + 6, cosYaw, sinYaw, cosPitch, sinPitch, scale, centerX, centerY, halfW, halfH, px, py, pz, dst + 2);
            float x3 = projectAndCheck(positions, basePos + 9, cosYaw, sinYaw, cosPitch, sinPitch, scale, centerX, centerY, halfW, halfH, px, py, pz, dst + 3);

            float minX = Math.min(Math.min(x0, x1), Math.min(x2, x3));
            float maxX = Math.max(Math.max(x0, x1), Math.max(x2, x3));
            if (maxX < 0 || minX >= width) continue;

            float y0 = py[dst], y1 = py[dst + 1], y2 = py[dst + 2], y3 = py[dst + 3];
            float minY = Math.min(Math.min(y0, y1), Math.min(y2, y3));
            float maxY = Math.max(Math.max(y0, y1), Math.max(y2, y3));
            if (maxY < 0 || minY >= height) continue;

            if (cullable[q] != 0) {
                double area1 = edge(x0, y0, x1, y1, x2, y2);
                double area2 = edge(x0, y0, x2, y2, x3, y3);
                if (area1 >= 1e-5 && area2 >= 1e-5) continue;
            }

            qMinY[active] = (short) Math.max(0, (int) Math.floor(minY));
            qMaxY[active] = (short) Math.min(height - 1, (int) Math.ceil(maxY));
            avgDepth[active] = (pz[dst] + pz[dst + 1] + pz[dst + 2] + pz[dst + 3]) * 0.25f;
            origIdx[active] = q;
            activeOrder[active] = active;
            active++;
        }

        if (active == 0) return;

        // Sort back-to-front (ascending avgDepth because +depth points toward camera)
        sortIndicesByDepth(activeOrder, avgDepth, 0, active - 1);

        final int activeCount = active;
        int cores = Runtime.getRuntime().availableProcessors();
        int bands = (height >= 128 && activeCount >= 64 && cores > 1)
                ? Math.min(height / 32, Math.min(24, cores * 2)) : 1;
        if (bands <= 1) {
            rasterizeTranslucentRange(0, height - 1, activeCount, activeOrder, origIdx, qMinY, qMaxY,
                    px, py, pz, uvs, shades, textures, tints, pixels, depth, width, brightness);
        } else {
            IntStream.range(0, bands).parallel().forEach(band -> {
                int y0 = band * height / bands;
                int y1 = (band + 1) * height / bands - 1;
                if (y0 <= y1) {
                    rasterizeTranslucentRange(y0, y1, activeCount, activeOrder, origIdx, qMinY, qMaxY,
                            px, py, pz, uvs, shades, textures, tints, pixels, depth, width, brightness);
                }
            });
        }
    }

    private static void rasterizeTranslucentRange(int bandMinY, int bandMaxY, int activeCount,
                                                   int[] activeOrder, int[] origIdx,
                                                   short[] qMinY, short[] qMaxY,
                                                   float[] px, float[] py, float[] pz,
                                                   float[] uvs, float[] shades, TextureData[] textures, int[] tints,
                                                   int[] pixels, float[] depth, int width, float brightness) {
        for (int idx = 0; idx < activeCount; idx++) {
            if ((idx & 4095) == 0) RenderCancellation.check();
            int a = activeOrder[idx];
            if (qMaxY[a] < bandMinY || qMinY[a] > bandMaxY) continue;
            int q = origIdx[a];
            int p = a * 4;
            int uv = q * 8;
            int sh = q * 4;
            TextureData tex = textures[q];
            int tint = tints[q];

            float s0 = shades[sh], s1 = shades[sh + 1], s2 = shades[sh + 2], s3 = shades[sh + 3];
            if (s0 + s2 >= s1 + s3) {
                triangleBand(
                        px[p], py[p], pz[p], uvs[uv], uvs[uv + 1], s0,
                        px[p + 1], py[p + 1], pz[p + 1], uvs[uv + 2], uvs[uv + 3], s1,
                        px[p + 2], py[p + 2], pz[p + 2], uvs[uv + 4], uvs[uv + 5], s2,
                        tex, tint, brightness, pixels, depth, width, bandMinY, bandMaxY, false);
                triangleBand(
                        px[p], py[p], pz[p], uvs[uv], uvs[uv + 1], s0,
                        px[p + 2], py[p + 2], pz[p + 2], uvs[uv + 4], uvs[uv + 5], s2,
                        px[p + 3], py[p + 3], pz[p + 3], uvs[uv + 6], uvs[uv + 7], s3,
                        tex, tint, brightness, pixels, depth, width, bandMinY, bandMaxY, false);
            } else {
                triangleBand(
                        px[p], py[p], pz[p], uvs[uv], uvs[uv + 1], s0,
                        px[p + 1], py[p + 1], pz[p + 1], uvs[uv + 2], uvs[uv + 3], s1,
                        px[p + 3], py[p + 3], pz[p + 3], uvs[uv + 6], uvs[uv + 7], s3,
                        tex, tint, brightness, pixels, depth, width, bandMinY, bandMaxY, false);
                triangleBand(
                        px[p + 1], py[p + 1], pz[p + 1], uvs[uv + 2], uvs[uv + 3], s1,
                        px[p + 2], py[p + 2], pz[p + 2], uvs[uv + 4], uvs[uv + 5], s2,
                        px[p + 3], py[p + 3], pz[p + 3], uvs[uv + 6], uvs[uv + 7], s3,
                        tex, tint, brightness, pixels, depth, width, bandMinY, bandMaxY, false);
            }
        }
    }

    private static void triangleBand(
            float ax, float ay, float az, float au, float av, float as,
            float bx, float by, float bz, float bu, float bv, float bs,
            float cx, float cy, float cz, float cu, float cv, float cs,
            TextureData texture, int tint, float brightness,
            int[] pixels, float[] depth, int width,
            int bandMinY, int bandMaxY, boolean writeDepth) {

        double area = (cx - ax) * (by - ay) - (cy - ay) * (bx - ax);
        if (Math.abs(area) < 1e-6) return;

        int minX = Math.max(0, (int) Math.floor(Math.min(ax, Math.min(bx, cx))));
        int maxX = Math.min(width - 1, (int) Math.ceil(Math.max(ax, Math.max(bx, cx))));
        int minY = Math.max(bandMinY, (int) Math.floor(Math.min(ay, Math.min(by, cy))));
        int maxY = Math.min(bandMaxY, (int) Math.ceil(Math.max(ay, Math.max(by, cy))));
        if (minX > maxX || minY > maxY) return;

        double invArea = 1.0 / area;
        double dWaDx = (cy - by) * invArea, dWaDy = -(cx - bx) * invArea;
        double dWbDx = (ay - cy) * invArea, dWbDy = -(ax - cx) * invArea;
        double dWcDx = -dWaDx - dWbDx, dWcDy = -dWaDy - dWbDy;

        double dzDx = dWaDx * az + dWbDx * bz + dWcDx * cz;
        double dzDy = dWaDy * az + dWbDy * bz + dWcDy * cz;
        double duDx = dWaDx * au + dWbDx * bu + dWcDx * cu;
        double duDy = dWaDy * au + dWbDy * bu + dWcDy * cu;
        double dvDx = dWaDx * av + dWbDx * bv + dWcDx * cv;
        double dvDy = dWaDy * av + dWbDy * bv + dWcDy * cv;
        double dsDx = dWaDx * as + dWbDx * bs + dWcDx * cs;
        double dsDy = dWaDy * as + dWbDy * bs + dWcDy * cs;

        double startX = minX + 0.5;
        double startY = minY + 0.5;
        double waRow = ((startX - bx) * (cy - by) - (startY - by) * (cx - bx)) * invArea;
        double wbRow = ((startX - cx) * (ay - cy) - (startY - cy) * (ax - cx)) * invArea;
        double wcRow = 1.0 - waRow - wbRow;
        double zRow = waRow * az + wbRow * bz + wcRow * cz;
        double uRow = waRow * au + wbRow * bu + wcRow * cu;
        double vRow = waRow * av + wbRow * bv + wcRow * cv;
        double sRow = waRow * as + wbRow * bs + wcRow * cs;

        int[] argb = texture.argb;
        int texW = texture.width;
        int texH = texture.frameHeight;
        double uScale = texW / 16.0;
        double vScale = texH / 16.0;

        int tr = (tint >>> 16) & 0xFF;
        int tg = (tint >>> 8) & 0xFF;
        int tb = tint & 0xFF;
        boolean tinted = tint != 0xFFFFFF;
        float shadeScale = brightness * 256.0f;

        for (int y = minY; y <= maxY; y++) {
            double wa = waRow, wb = wbRow, wc = wcRow;
            double z = zRow, u = uRow, v = vRow, s = sRow;
            int rowOffset = y * width + minX;

            for (int x = minX; x <= maxX; x++, rowOffset++) {
                if (wa >= -1e-5 && wb >= -1e-5 && wc >= -1e-5) {
                    float fz = (float) z;
                    if (fz >= depth[rowOffset]) {
                        int tx = (int) Math.floor(u * uScale);
                        if (tx < 0) tx = 0; else if (tx >= texW) tx = texW - 1;
                        int ty = (int) Math.floor(v * vScale);
                        if (ty < 0) ty = 0; else if (ty >= texH) ty = texH - 1;
                        int sample = argb[ty * texW + tx];
                        int alpha = sample >>> 24;
                        if (alpha >= 8) {
                            int factor = Math.max(0, (int) (s * shadeScale + 0.5));
                            int sr = (sample >>> 16) & 0xFF;
                            int sg = (sample >>> 8) & 0xFF;
                            int sb = sample & 0xFF;
                            int r, g, b;
                            if (tinted) {
                                r = ((sr * tr + 127) / 255 * factor + 128) >> 8;
                                g = ((sg * tg + 127) / 255 * factor + 128) >> 8;
                                b = ((sb * tb + 127) / 255 * factor + 128) >> 8;
                            } else {
                                r = (sr * factor + 128) >> 8;
                                g = (sg * factor + 128) >> 8;
                                b = (sb * factor + 128) >> 8;
                            }
                            if (r > 255) r = 255;
                            if (g > 255) g = 255;
                            if (b > 255) b = 255;
                            int color = (alpha << 24) | (r << 16) | (g << 8) | b;
                            pixels[rowOffset] = alpha >= 250 ? color : blend(color, pixels[rowOffset], alpha);
                            if (writeDepth) depth[rowOffset] = fz;
                        }
                    }
                }
                wa += dWaDx;
                wb += dWbDx;
                wc += dWcDx;
                z += dzDx;
                u += duDx;
                v += dvDx;
                s += dsDx;
            }

            waRow += dWaDy;
            wbRow += dWbDy;
            wcRow += dWcDy;
            zRow += dzDy;
            uRow += duDy;
            vRow += dvDy;
            sRow += dsDy;
        }
    }

    private void drawHighlightSilhouette(BakedMesh mesh, Camera camera, int[] silhouette, float[] silDepth,
                                         int width, int height) {
        int quads = mesh.highlightColors().length;
        if (quads == 0) return;

        float[] positions = mesh.highlightPositions();
        float[] uvs = mesh.highlightUvs();
        TextureData[] textures = mesh.highlightTextures();
        int[] colors = mesh.highlightColors();

        double cosYaw = camera.cosYaw(), sinYaw = camera.sinYaw();
        double cosPitch = camera.cosPitch(), sinPitch = camera.sinPitch();
        double scale = camera.scale(), centerX = camera.centerX(), centerY = camera.centerY();
        double halfW = width * 0.5, halfH = height * 0.5;

        float[] px = new float[quads * 4];
        float[] py = new float[quads * 4];
        float[] pz = new float[quads * 4];
        int[] origIdx = new int[quads];
        short[] qMinY = new short[quads];
        short[] qMaxY = new short[quads];
        int active = 0;

        for (int q = 0; q < quads; q++) {
            if ((q & 2047) == 0) RenderCancellation.check();
            int basePos = q * 12;
            int dst = active * 4;

            float x0 = projectAndCheck(positions, basePos, cosYaw, sinYaw, cosPitch, sinPitch, scale, centerX, centerY, halfW, halfH, px, py, pz, dst);
            float x1 = projectAndCheck(positions, basePos + 3, cosYaw, sinYaw, cosPitch, sinPitch, scale, centerX, centerY, halfW, halfH, px, py, pz, dst + 1);
            float x2 = projectAndCheck(positions, basePos + 6, cosYaw, sinYaw, cosPitch, sinPitch, scale, centerX, centerY, halfW, halfH, px, py, pz, dst + 2);
            float x3 = projectAndCheck(positions, basePos + 9, cosYaw, sinYaw, cosPitch, sinPitch, scale, centerX, centerY, halfW, halfH, px, py, pz, dst + 3);

            float minX = Math.min(Math.min(x0, x1), Math.min(x2, x3));
            float maxX = Math.max(Math.max(x0, x1), Math.max(x2, x3));
            if (maxX < 0 || minX >= width) continue;

            float y0 = py[dst], y1 = py[dst + 1], y2 = py[dst + 2], y3 = py[dst + 3];
            float minY = Math.min(Math.min(y0, y1), Math.min(y2, y3));
            float maxY = Math.max(Math.max(y0, y1), Math.max(y2, y3));
            if (maxY < 0 || minY >= height) continue;

            qMinY[active] = (short) Math.max(0, (int) Math.floor(minY));
            qMaxY[active] = (short) Math.min(height - 1, (int) Math.ceil(maxY));
            origIdx[active] = q;
            active++;
        }

        if (active == 0) return;

        final int activeCount = active;
        int cores = Runtime.getRuntime().availableProcessors();
        int bands = (height >= 128 && activeCount >= 32 && cores > 1)
                ? Math.min(height / 32, Math.min(24, cores * 2)) : 1;
        if (bands <= 1) {
            rasterizeSilhouetteRange(0, height - 1, activeCount, origIdx, qMinY, qMaxY,
                    px, py, pz, uvs, textures, colors, silhouette, silDepth, width);
        } else {
            IntStream.range(0, bands).parallel().forEach(band -> {
                int y0 = band * height / bands;
                int y1 = (band + 1) * height / bands - 1;
                if (y0 <= y1) {
                    rasterizeSilhouetteRange(y0, y1, activeCount, origIdx, qMinY, qMaxY,
                            px, py, pz, uvs, textures, colors, silhouette, silDepth, width);
                }
            });
        }
    }

    private static void rasterizeSilhouetteRange(int bandMinY, int bandMaxY, int activeCount, int[] origIdx,
                                                 short[] qMinY, short[] qMaxY,
                                                 float[] px, float[] py, float[] pz,
                                                 float[] uvs, TextureData[] textures, int[] colors,
                                                 int[] silhouette, float[] silDepth, int width) {
        for (int a = 0; a < activeCount; a++) {
            if ((a & 4095) == 0) RenderCancellation.check();
            if (qMaxY[a] < bandMinY || qMinY[a] > bandMaxY) continue;
            int q = origIdx[a];
            int p = a * 4;
            int uv = q * 8;
            TextureData tex = textures[q];
            int color = colors[q];

            silhouetteTriangleBand(
                    px[p], py[p], pz[p], uvs[uv], uvs[uv + 1],
                    px[p + 1], py[p + 1], pz[p + 1], uvs[uv + 2], uvs[uv + 3],
                    px[p + 2], py[p + 2], pz[p + 2], uvs[uv + 4], uvs[uv + 5],
                    tex, color, silhouette, silDepth, width, bandMinY, bandMaxY);
            silhouetteTriangleBand(
                    px[p], py[p], pz[p], uvs[uv], uvs[uv + 1],
                    px[p + 2], py[p + 2], pz[p + 2], uvs[uv + 4], uvs[uv + 5],
                    px[p + 3], py[p + 3], pz[p + 3], uvs[uv + 6], uvs[uv + 7],
                    tex, color, silhouette, silDepth, width, bandMinY, bandMaxY);
        }
    }

    private static void silhouetteTriangleBand(
            float ax, float ay, float az, float au, float av,
            float bx, float by, float bz, float bu, float bv,
            float cx, float cy, float cz, float cu, float cv,
            TextureData texture, int flatColor,
            int[] silhouette, float[] silDepth, int width,
            int bandMinY, int bandMaxY) {

        double area = (cx - ax) * (by - ay) - (cy - ay) * (bx - ax);
        if (Math.abs(area) < 1e-6) return;

        int minX = Math.max(0, (int) Math.floor(Math.min(ax, Math.min(bx, cx))));
        int maxX = Math.min(width - 1, (int) Math.ceil(Math.max(ax, Math.max(bx, cx))));
        int minY = Math.max(bandMinY, (int) Math.floor(Math.min(ay, Math.min(by, cy))));
        int maxY = Math.min(bandMaxY, (int) Math.ceil(Math.max(ay, Math.max(by, cy))));
        if (minX > maxX || minY > maxY) return;

        double invArea = 1.0 / area;
        double dWaDx = (cy - by) * invArea, dWaDy = -(cx - bx) * invArea;
        double dWbDx = (ay - cy) * invArea, dWbDy = -(ax - cx) * invArea;
        double dWcDx = -dWaDx - dWbDx, dWcDy = -dWaDy - dWbDy;

        double dzDx = dWaDx * az + dWbDx * bz + dWcDx * cz;
        double dzDy = dWaDy * az + dWbDy * bz + dWcDy * cz;
        double duDx = dWaDx * au + dWbDx * bu + dWcDx * cu;
        double duDy = dWaDy * au + dWbDy * bu + dWcDy * cu;
        double dvDx = dWaDx * av + dWbDx * bv + dWcDx * cv;
        double dvDy = dWaDy * av + dWbDy * bv + dWcDy * cv;

        double startX = minX + 0.5;
        double startY = minY + 0.5;
        double waRow = ((startX - bx) * (cy - by) - (startY - by) * (cx - bx)) * invArea;
        double wbRow = ((startX - cx) * (ay - cy) - (startY - cy) * (ax - cx)) * invArea;
        double wcRow = 1.0 - waRow - wbRow;
        double zRow = waRow * az + wbRow * bz + wcRow * cz;
        double uRow = waRow * au + wbRow * bu + wcRow * cu;
        double vRow = waRow * av + wbRow * bv + wcRow * cv;

        int[] argb = texture.argb;
        int texW = texture.width;
        int texH = texture.frameHeight;
        double uScale = texW / 16.0;
        double vScale = texH / 16.0;

        for (int y = minY; y <= maxY; y++) {
            double wa = waRow, wb = wbRow, wc = wcRow;
            double z = zRow, u = uRow, v = vRow;
            int rowOffset = y * width + minX;

            for (int x = minX; x <= maxX; x++, rowOffset++) {
                if (wa >= -1e-5 && wb >= -1e-5 && wc >= -1e-5) {
                    float fz = (float) z;
                    if (fz >= silDepth[rowOffset]) {
                        int tx = (int) Math.floor(u * uScale);
                        if (tx < 0) tx = 0; else if (tx >= texW) tx = texW - 1;
                        int ty = (int) Math.floor(v * vScale);
                        if (ty < 0) ty = 0; else if (ty >= texH) ty = texH - 1;
                        int alpha = argb[ty * texW + tx] >>> 24;
                        if (alpha >= 8) {
                            silDepth[rowOffset] = fz;
                            silhouette[rowOffset] = flatColor;
                        }
                    }
                }
                wa += dWaDx;
                wb += dWbDx;
                wc += dWcDx;
                z += dzDx;
                u += duDx;
                v += dvDx;
            }

            waRow += dWaDy;
            wbRow += dWbDy;
            wcRow += dWcDy;
            zRow += dzDy;
            uRow += duDy;
            vRow += dvDy;
        }
    }

    private static void appendHighlightQuad(FloatArray positions, FloatArray uvs, List<TextureData> textures,
                                            IntArray colors, ByteArray cullables,
                                            Quad quad, TextureData texture,
                                            double offsetX, double offsetY, double offsetZ, int color) {
        for (int i = 0; i < 4; i++) {
            Vertex vertex = quad.vertices()[i];
            Vec3 world = vertex.position().add(offsetX, offsetY, offsetZ);
            positions.add((float) world.x());
            positions.add((float) world.y());
            positions.add((float) world.z());
            uvs.add((float) vertex.u());
            uvs.add((float) vertex.v());
        }
        textures.add(texture);
        colors.add(color);
        cullables.add((byte) 0);
    }

    private static void appendHighlightFluidQuad(FloatArray positions, FloatArray uvs, List<TextureData> textures,
                                                 IntArray colors, ByteArray cullables,
                                                 Quad quad, TextureData texture,
                                                 double offsetX, double offsetY, double offsetZ,
                                                 int color, boolean waterAbove) {
        double stretchTop = waterAbove ? 1.0 : 8.0 / 9.0;
        for (int i = 0; i < 4; i++) {
            Vertex vertex = quad.vertices()[i];
            double vy = vertex.position().y() > 0.5 ? stretchTop : vertex.position().y();
            positions.add((float) (vertex.position().x() + offsetX));
            positions.add((float) (vy + offsetY));
            positions.add((float) (vertex.position().z() + offsetZ));
            uvs.add((float) vertex.u());
            uvs.add((float) vertex.v());
        }
        textures.add(texture);
        colors.add(color);
        cullables.add((byte) 0);
    }

    private static float projectAndCheck(float[] positions, int posIdx,
                                         double cosYaw, double sinYaw, double cosPitch, double sinPitch,
                                         double scale, double centerX, double centerY,
                                         double halfW, double halfH,
                                         float[] px, float[] py, float[] pz, int dst) {
        double x = positions[posIdx];
        double y = positions[posIdx + 1];
        double z = positions[posIdx + 2];
        double rx = cosYaw * x + sinYaw * z;
        double rz = -sinYaw * x + cosYaw * z;
        double ry = cosPitch * y - sinPitch * rz;
        double depth = sinPitch * y + cosPitch * rz;
        float sx = (float) (halfW + (rx - centerX) * scale);
        float sy = (float) (halfH - (ry - centerY) * scale);
        px[dst] = sx;
        py[dst] = sy;
        pz[dst] = (float) depth;
        return sx;
    }

    private static int[] downsampleBox(int[] src, int srcW, int srcH, int dstW, int dstH, int ss,
                                       boolean transparentBg, int bgPixel) {
        int[] dst = new int[dstW * dstH];
        int area = ss * ss;
        int bgR = (bgPixel >>> 16) & 0xFF;
        int bgG = (bgPixel >>> 8) & 0xFF;
        int bgB = bgPixel & 0xFF;
        IntStream.range(0, dstH).parallel().forEach(dy -> {
            int syBase = dy * ss;
            int dstRow = dy * dstW;
            for (int dx = 0; dx < dstW; dx++) {
                int sxBase = dx * ss;
                int sumA = 0, sumR = 0, sumG = 0, sumB = 0;
                for (int oy = 0; oy < ss; oy++) {
                    int row = (syBase + oy) * srcW + sxBase;
                    for (int ox = 0; ox < ss; ox++) {
                        int p = src[row + ox];
                        int a = p >>> 24;
                        sumA += a;
                        if (transparentBg) {
                            sumR += ((p >>> 16) & 0xFF) * a;
                            sumG += ((p >>> 8) & 0xFF) * a;
                            sumB += (p & 0xFF) * a;
                        } else {
                            sumR += (p >>> 16) & 0xFF;
                            sumG += (p >>> 8) & 0xFF;
                            sumB += p & 0xFF;
                        }
                    }
                }
                if (transparentBg) {
                    int a = (sumA + area / 2) / area;
                    if (sumA == 0) {
                        dst[dstRow + dx] = 0;
                    } else {
                        int r = Math.min(255, (sumR + sumA / 2) / sumA);
                        int g = Math.min(255, (sumG + sumA / 2) / sumA);
                        int b = Math.min(255, (sumB + sumA / 2) / sumA);
                        dst[dstRow + dx] = (a << 24) | (r << 16) | (g << 8) | b;
                    }
                } else {
                    int r = sumA == 0 ? bgR : (sumR + area / 2) / area;
                    int g = sumA == 0 ? bgG : (sumG + area / 2) / area;
                    int b = sumA == 0 ? bgB : (sumB + area / 2) / area;
                    dst[dstRow + dx] = 0xFF000000 | (r << 16) | (g << 8) | b;
                }
            }
        });
        return dst;
    }

    private void computeVertexShades(int bx, int by, int bz, Quad quad, boolean emissive, boolean fullCubeEmissive,
                                     float[] outShades) {
        if (fullCubeEmissive) {
            Vec3 n = outwardNormal(quad);
            double card = 0.88 + 0.12 * clamp(cardinalFactor(n), 0.0, 1.0);
            float f = (float) clamp(card, 0.85, 1.0);
            outShades[0] = outShades[1] = outShades[2] = outShades[3] = f;
            return;
        }
        if (emissive || !quad.shade()) {
            outShades[0] = outShades[1] = outShades[2] = outShades[3] = 1.0f;
            return;
        }

        Vec3 n = outwardNormal(quad);
        double directional = directionalShade(n, quad.cullable());
        if (!options.smoothLighting()) {
            float f = (float) clamp(directional, 0.35, 1.0);
            outShades[0] = outShades[1] = outShades[2] = outShades[3] = f;
            return;
        }

        Direction dir = dominantDirection(n);
        for (int i = 0; i < 4; i++) {
            Vec3 pos = quad.vertices()[i].position();
            double lx = clamp(pos.x(), 0.0, 1.0);
            double ly = clamp(pos.y(), 0.0, 1.0);
            double lz = clamp(pos.z(), 0.0, 1.0);

            int sx = bx, sy = by, sz = bz;
            if (dir == Direction.UP && ly > 0.75) sy = by + 1;
            else if (dir == Direction.DOWN && ly < 0.25) sy = by - 1;
            else if (dir == Direction.EAST && lx > 0.75) sx = bx + 1;
            else if (dir == Direction.WEST && lx < 0.25) sx = bx - 1;
            else if (dir == Direction.SOUTH && lz > 0.75) sz = bz + 1;
            else if (dir == Direction.NORTH && lz < 0.25) sz = bz - 1;

            int o1x = 0, o1y = 0, o1z = 0;
            int o2x = 0, o2y = 0, o2z = 0;
            double edgeFactor;
            if (dir == Direction.UP || dir == Direction.DOWN) {
                o1x = lx >= 0.5 ? 1 : -1;
                o2z = lz >= 0.5 ? 1 : -1;
                edgeFactor = Math.min(Math.abs(2.0 * lx - 1.0), Math.abs(2.0 * lz - 1.0));
            } else if (dir == Direction.NORTH || dir == Direction.SOUTH) {
                o1x = lx >= 0.5 ? 1 : -1;
                o2y = ly >= 0.5 ? 1 : -1;
                edgeFactor = Math.min(Math.abs(2.0 * lx - 1.0), Math.abs(2.0 * ly - 1.0));
            } else {
                o1y = ly >= 0.5 ? 1 : -1;
                o2z = lz >= 0.5 ? 1 : -1;
                edgeFactor = Math.min(Math.abs(2.0 * ly - 1.0), Math.abs(2.0 * lz - 1.0));
            }

            boolean occ1 = isAoOccluder(voxelGrid.get(sx + o1x, sy + o1y, sz + o1z));
            boolean occ2 = isAoOccluder(voxelGrid.get(sx + o2x, sy + o2y, sz + o2z));
            boolean occC = isAoOccluder(voxelGrid.get(sx + o1x + o2x, sy + o1y + o2y, sz + o1z + o2z));
            int aoLevel = (occ1 && occ2) ? 3 : (occ1 ? 1 : 0) + (occ2 ? 1 : 0) + (occC ? 1 : 0);
            float ao = (float) (1.0 - clamp(edgeFactor, 0.0, 1.0) * (1.0 - AO_CURVE[aoLevel]));

            // 4-cell smooth light average (Minecraft formula: skips corner when both sides occlude)
            float totalLight = lightField.lightMultiplier(sx, sy, sz);
            int lightSamples = 1;
            if (!occ1) {
                totalLight += lightField.lightMultiplier(sx + o1x, sy + o1y, sz + o1z);
                lightSamples++;
            }
            if (!occ2) {
                totalLight += lightField.lightMultiplier(sx + o2x, sy + o2y, sz + o2z);
                lightSamples++;
            }
            if (!(occ1 && occ2) && !occC) {
                totalLight += lightField.lightMultiplier(sx + o1x + o2x, sy + o1y + o2y, sz + o1z + o2z);
                lightSamples++;
            }
            float smoothLight = totalLight / lightSamples;
            outShades[i] = (float) clamp(directional * ao * smoothLight, 0.28, 1.0);
        }
    }

    private boolean isAoOccluder(Litematic.BlockState state) {
        return state != null && models.isOpaque(state);
    }

    private static Vec3 outwardNormal(Quad quad) {
        Vec3 first = quad.vertices()[1].position().subtract(quad.vertices()[0].position());
        Vec3 second = quad.vertices()[2].position().subtract(quad.vertices()[0].position());
        return second.cross(first).normalized();
    }

    private static double entityQuadDirectional(Quad quad) {
        Vec3 n = outwardNormal(quad);
        Vec3 center = quad.vertices()[0].position().add(quad.vertices()[2].position().x(),
                quad.vertices()[2].position().y(), quad.vertices()[2].position().z());
        Vec3 mid = new Vec3(center.x() * 0.5, center.y() * 0.5, center.z() * 0.5);
        if (mid.dot(n) < -0.05) n = new Vec3(-n.x(), -n.y(), -n.z());
        return directionalShade(n, true);
    }

    private static double cardinalFactor(Vec3 n) {
        double yFactor = n.y() >= 0 ? 1.00 : 0.56;
        return n.x() * n.x() * 0.72 + n.y() * n.y() * yFactor + n.z() * n.z() * 0.84;
    }

    private static double directionalShade(Vec3 n, boolean singleSided) {
        if (!singleSided) {
            // Double-sided thin elements (foliage cross, panes, rails, water surface): keep crisp and readable from both sides
            double absNy = Math.abs(n.y());
            return clamp(0.84 + 0.16 * absNy, 0.80, 1.0);
        }
        double cardinal = cardinalFactor(n);
        double sunDot = clamp(n.x() * SUN_X + n.y() * SUN_Y + n.z() * SUN_Z, -1.0, 1.0);
        return clamp(cardinal * (0.94 + 0.08 * sunDot), 0.42, 1.0);
    }

    private static Direction dominantDirection(Vec3 n) {
        double ax = Math.abs(n.x()), ay = Math.abs(n.y()), az = Math.abs(n.z());
        if (ay >= ax && ay >= az) return n.y() >= 0 ? Direction.UP : Direction.DOWN;
        if (ax >= az) return n.x() >= 0 ? Direction.EAST : Direction.WEST;
        return n.z() >= 0 ? Direction.SOUTH : Direction.NORTH;
    }

    private static void appendQuad(FloatArray positions, FloatArray uvs, List<TextureData> textures,
                                   IntArray tints, FloatArray vertexShades, ByteArray cullables,
                                   Quad quad, TextureData texture,
                                   double offsetX, double offsetY, double offsetZ, int tint,
                                   float[] fourShades, boolean cullable) {
        for (int i = 0; i < 4; i++) {
            Vertex vertex = quad.vertices()[i];
            Vec3 world = vertex.position().add(offsetX, offsetY, offsetZ);
            positions.add((float) world.x());
            positions.add((float) world.y());
            positions.add((float) world.z());
            uvs.add((float) vertex.u());
            uvs.add((float) vertex.v());
            vertexShades.add(fourShades[i]);
        }
        textures.add(texture);
        tints.add(tint);
        cullables.add((byte) (cullable ? 1 : 0));
    }

    private static void appendFluidQuad(FloatArray positions, FloatArray uvs, List<TextureData> textures,
                                        IntArray tints, FloatArray vertexShades, ByteArray cullables,
                                        Quad quad, TextureData texture,
                                        double offsetX, double offsetY, double offsetZ, int tint,
                                        float[] fourShades, boolean waterAbove) {
        double stretchTop = waterAbove ? 1.0 : 8.0 / 9.0;
        for (int i = 0; i < 4; i++) {
            Vertex vertex = quad.vertices()[i];
            double vy = vertex.position().y() > 0.5 ? stretchTop : vertex.position().y();
            positions.add((float) (vertex.position().x() + offsetX));
            positions.add((float) (vy + offsetY));
            positions.add((float) (vertex.position().z() + offsetZ));
            uvs.add((float) vertex.u());
            uvs.add((float) vertex.v());
            vertexShades.add(fourShades[i]);
        }
        textures.add(texture);
        tints.add(tint);
        cullables.add((byte) 0);
    }

    private Camera cameraForView(BakedMesh mesh, double yaw, double pitch, int width, int height,
                                 double zoom, boolean autoFill) {
        double cosYaw = Math.cos(yaw), sinYaw = Math.sin(yaw);
        double cosPitch = Math.cos(pitch), sinPitch = Math.sin(pitch);

        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;

        if (autoFill && mesh.opaquePositions().length >= 3) {
            float[] opaque = mesh.opaquePositions();
            for (int i = 0; i < opaque.length; i += 3) {
                double x = opaque[i], y = opaque[i + 1], z = opaque[i + 2];
                double rx = cosYaw * x + sinYaw * z;
                double rz = -sinYaw * x + cosYaw * z;
                double ry = cosPitch * y - sinPitch * rz;
                if (rx < minX) minX = rx; if (rx > maxX) maxX = rx;
                if (ry < minY) minY = ry; if (ry > maxY) maxY = ry;
            }
            float[] trans = mesh.translucentPositions();
            for (int i = 0; i < trans.length; i += 3) {
                double x = trans[i], y = trans[i + 1], z = trans[i + 2];
                double rx = cosYaw * x + sinYaw * z;
                double rz = -sinYaw * x + cosYaw * z;
                double ry = cosPitch * y - sinPitch * rz;
                if (rx < minX) minX = rx; if (rx > maxX) maxX = rx;
                if (ry < minY) minY = ry; if (ry > maxY) maxY = ry;
            }
            double spanX = Math.max(0.001, maxX - minX);
            double spanY = Math.max(0.001, maxY - minY);
            double scale = Math.min(width * SMART_FRAME_FILL / spanX, height * SMART_FRAME_FILL / spanY);
            return Camera.create(yaw, pitch, scale, (minX + maxX) * 0.5, (minY + maxY) * 0.5, width, height);
        }

        double fill = Math.max(0.05, Math.min(8.0, SMART_FRAME_FILL * (Double.isFinite(zoom) ? zoom : 1.0)));
        return cameraFromBounds(mesh.bounds(), yaw, pitch, width, height, fill);
    }

    private static Camera cameraFromBounds(Litematic.Bounds bounds, double yaw, double pitch, int width, int height, double fill) {
        double cosYaw = Math.cos(yaw), sinYaw = Math.sin(yaw);
        double cosPitch = Math.cos(pitch), sinPitch = Math.sin(pitch);
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
        for (int xSign = 0; xSign <= 1; xSign++) {
            double x = xSign == 0 ? bounds.minX() : bounds.maxX() + 1;
            for (int ySign = 0; ySign <= 1; ySign++) {
                double y = ySign == 0 ? bounds.minY() : bounds.maxY() + 1;
                for (int zSign = 0; zSign <= 1; zSign++) {
                    double z = zSign == 0 ? bounds.minZ() : bounds.maxZ() + 1;
                    double rx = cosYaw * x + sinYaw * z;
                    double rz = -sinYaw * x + cosYaw * z;
                    double ry = cosPitch * y - sinPitch * rz;
                    if (rx < minX) minX = rx; if (rx > maxX) maxX = rx;
                    if (ry < minY) minY = ry; if (ry > maxY) maxY = ry;
                }
            }
        }
        double spanX = Math.max(0.001, maxX - minX);
        double spanY = Math.max(0.001, maxY - minY);
        double scale = Math.min(width, height) * Math.max(0.05, Math.min(8.0, fill)) / Math.max(spanX, spanY);
        return Camera.create(yaw, pitch, scale, (minX + maxX) * 0.5, (minY + maxY) * 0.5, width, height);
    }

    private double effectiveMaxY(Litematic.Bounds bounds) {
        double maxY = bounds.maxY() + 1.0;
        for (Litematic.Block block : schematic.blocks()) {
            if (isBeacon(block.state())) {
                maxY = Math.max(maxY, block.y() + 1.0 + MIN_BEACON_BEAM_HEIGHT);
            }
        }
        return maxY;
    }

    private void appendBeaconBeams(FloatArray positions, FloatArray uvs, List<TextureData> textures,
                                   IntArray tints, FloatArray vertexShades, ByteArray cullables) {
        float[] full = {1.0f, 1.0f, 1.0f, 1.0f};
        for (BeamSegment segment : beaconSegments()) {
            TextureData texture = textureData(beamTextures.computeIfAbsent(segment.color(), this::createBeamTexture));
            double x0 = segment.x() + 0.39;
            double x1 = segment.x() + 0.61;
            double z0 = segment.z() + 0.39;
            double z1 = segment.z() + 0.61;
            double y0 = segment.minY();
            double y1 = segment.maxY();
            BufferedImage rawTex = beamTextures.get(segment.color());
            appendQuad(positions, uvs, textures, tints, vertexShades, cullables,
                    beamQuad(new Vec3(x0, y0, z0), new Vec3(x1, y1, z0), rawTex), texture, 0, 0, 0, 0xffffff, full, false);
            appendQuad(positions, uvs, textures, tints, vertexShades, cullables,
                    beamQuad(new Vec3(x1, y0, z0), new Vec3(x1, y1, z1), rawTex), texture, 0, 0, 0, 0xffffff, full, false);
            appendQuad(positions, uvs, textures, tints, vertexShades, cullables,
                    beamQuad(new Vec3(x1, y0, z1), new Vec3(x0, y1, z1), rawTex), texture, 0, 0, 0, 0xffffff, full, false);
            appendQuad(positions, uvs, textures, tints, vertexShades, cullables,
                    beamQuad(new Vec3(x0, y0, z1), new Vec3(x0, y1, z0), rawTex), texture, 0, 0, 0, 0xffffff, full, false);
        }
    }

    private Quad beamQuad(Vec3 bottom, Vec3 top, BufferedImage texture) {
        return new Quad(new Vertex[]{
            new Vertex(bottom, 0, 16),
            new Vertex(new Vec3(top.x(), bottom.y(), top.z()), 16, 16),
            new Vertex(top, 16, 0),
            new Vertex(new Vec3(bottom.x(), top.y(), bottom.z()), 0, 0)
        }, texture, null, -1, false, false);
    }

    private BufferedImage createBeamTexture(int color) {
        BufferedImage texture = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
        int rgb = color & 0xffffff;
        for (int y = 0; y < 32; y++) for (int x = 0; x < 32; x++) {
            double edge = Math.sin(Math.PI * (x + 0.5) / 32.0);
            int alpha = (int) Math.round(75 * edge * edge);
            texture.setRGB(x, y, alpha << 24 | rgb);
        }
        return texture;
    }

    private record BeamSegment(int x, int z, int minY, int maxY, int color) {}

    private List<BeamSegment> beaconSegments() {
        List<BeamSegment> result = new ArrayList<>();
        int upperBound = (int) Math.ceil(effectiveMaxY(schematic.bounds()));
        for (Litematic.Block beacon : schematic.blocks()) {
            if (!isBeacon(beacon.state())) continue;
            int start = beacon.y() + 1;
            int end = Math.max(upperBound, start + MIN_BEACON_BEAM_HEIGHT);
            int segmentStart = start;
            int currentColor = 0xffffff;
            for (int y = start; y < end; y++) {
                Litematic.BlockState state = voxelGrid.get(beacon.x(), y, beacon.z());
                if (state == null || isBeamPassThrough(state)) continue;
                int glassColor = beamGlassColor(state);
                if (glassColor >= 0) {
                    if (glassColor != currentColor && y > segmentStart) {
                        result.add(new BeamSegment(beacon.x(), beacon.z(), segmentStart, y, currentColor));
                        segmentStart = y;
                    }
                    currentColor = glassColor;
                    continue;
                }
                end = y;
                break;
            }
            if (end > segmentStart) result.add(new BeamSegment(beacon.x(), beacon.z(), segmentStart, end, currentColor));
        }
        return result;
    }

    private TextureData textureData(BufferedImage image) {
        return ResourcePackCache.textureData(image, models.resources(), localTextureData);
    }

    private boolean hiddenByNeighbor(int x, int y, int z, Litematic.BlockState state, Direction direction) {
        if (direction == null) return false;
        Litematic.BlockState neighbor = voxelGrid.get(x + direction.x, y + direction.y, z + direction.z);
        return neighbor != null && models.hidesNeighborFace(state, neighbor);
    }

    private boolean hiddenByWaterNeighbor(int x, int y, int z, Direction direction) {
        if (direction == null) return false;
        Litematic.BlockState neighbor = voxelGrid.get(x + direction.x, y + direction.y, z + direction.z);
        if (neighbor == null) return false;
        return models.isOpaque(neighbor) || isWaterOrWaterlogged(neighbor);
    }

    private static boolean isWaterOrWaterlogged(Litematic.BlockState state) {
        if (state == null) return false;
        String path = blockPath(state);
        return path.equals("water") || path.equals("bubble_column") || ModelResolver.isWaterlogged(state);
    }

    private static void drawFaceLabel(Graphics2D graphics, String[] glyph, int tileX, int tileY, int tileSize, int gap) {
        int scale = Math.max(1, Math.min(6, tileSize / 80));
        int padding = Math.max(1, scale / 2);
        int x = tileX + Math.max(2, gap / 2);
        int y = tileY + Math.max(2, gap / 2);
        graphics.setColor(Color.BLACK);
        graphics.fillRect(x, y, glyph[0].length() * scale + padding * 2, glyph.length * scale + padding * 2);
        graphics.setColor(Color.WHITE);
        for (int row = 0; row < glyph.length; row++) for (int column = 0; column < glyph[row].length(); column++) {
            if (glyph[row].charAt(column) == '1') {
                graphics.fillRect(x + padding + column * scale, y + padding + row * scale, scale, scale);
            }
        }
    }

    private static void sortIndicesByDepth(int[] order, float[] depths, int low, int high) {
        if (low >= high) return;
        if (high - low < 24) {
            for (int i = low + 1; i <= high; i++) {
                int key = order[i];
                float kd = depths[key];
                int j = i - 1;
                while (j >= low && depths[order[j]] > kd) {
                    order[j + 1] = order[j];
                    j--;
                }
                order[j + 1] = key;
            }
            return;
        }
        int mid = (low + high) >>> 1;
        float pivot = depths[order[mid]];
        int i = low, j = high;
        while (i <= j) {
            while (depths[order[i]] < pivot) i++;
            while (depths[order[j]] > pivot) j--;
            if (i <= j) {
                int tmp = order[i]; order[i] = order[j]; order[j] = tmp;
                i++; j--;
            }
        }
        if (low < j) sortIndicesByDepth(order, depths, low, j);
        if (i < high) sortIndicesByDepth(order, depths, i, high);
    }

    private static double edge(double ax, double ay, double bx, double by, double px, double py) {
        return (px - ax) * (by - ay) - (py - ay) * (bx - ax);
    }

    private static boolean isBeacon(Litematic.BlockState state) {
        return "beacon".equals(blockPath(state));
    }

    private static boolean isBeamPassThrough(Litematic.BlockState state) {
        String path = blockPath(state);
        return path.equals("air") || path.equals("cave_air") || path.equals("void_air")
                || path.equals("glass") || path.equals("glass_pane")
                || path.equals("water") || path.equals("bubble_column");
    }

    private static int beamGlassColor(Litematic.BlockState state) {
        String path = blockPath(state);
        if (!path.endsWith("_stained_glass") && !path.endsWith("_stained_glass_pane")) return -1;
        String name = path.replace("_stained_glass_pane", "").replace("_stained_glass", "");
        return switch (name) {
            case "white" -> 0xf9fffe;
            case "orange" -> 0xf9801d;
            case "magenta" -> 0xc74ebd;
            case "light_blue" -> 0x3ab3da;
            case "yellow" -> 0xfed83d;
            case "lime" -> 0x80c71f;
            case "pink" -> 0xf38baa;
            case "gray" -> 0x474f52;
            case "light_gray" -> 0x9d9d97;
            case "cyan" -> 0x169c9c;
            case "purple" -> 0x8932b8;
            case "blue" -> 0x3c44aa;
            case "brown" -> 0x835432;
            case "green" -> 0x5e7c16;
            case "red" -> 0xb02e26;
            case "black" -> 0x1d1d21;
            default -> -1;
        };
    }

    private static String blockPath(Litematic.BlockState state) {
        String name = state.name();
        int separator = name.indexOf(':');
        return separator < 0 ? name : name.substring(separator + 1);
    }

    private static int tint(Litematic.BlockState state, int tintIndex) {
        if (tintIndex < 0) return 0xffffff;
        String path = blockPath(state);
        if (path.equals("redstone_wire")) {
            int power;
            try { power = Integer.parseInt(state.properties().getOrDefault("power", "0")); }
            catch (NumberFormatException ignored) { power = 0; }
            double value = power / 15.0;
            int red = clamp((int) (255 * (value * 0.6 + 0.4)), 0, 255);
            int green = clamp((int) (255 * Math.max(0, value * value * 0.7 - 0.5)), 0, 255);
            int blue = clamp((int) (255 * Math.max(0, value * value * 0.6 - 0.7)), 0, 255);
            return (red << 16) | (green << 8) | blue;
        }
        if (path.equals("water") || path.equals("bubble_column") || path.equals("water_cauldron")) return 0x3f76e4;
        if (path.equals("spruce_leaves")) return 0x619961;
        if (path.equals("birch_leaves")) return 0x80a755;
        if (path.equals("lily_pad")) return 0x208030;
        if (path.contains("leaves") || path.equals("vine") || path.equals("bush")) return 0x77ab2f;
        if (path.equals("grass_block") || path.equals("short_grass") || path.equals("tall_grass")
                || path.equals("fern") || path.equals("large_fern") || path.equals("sugar_cane")
                || path.equals("pink_petals")) {
            return 0x91bd59;
        }
        if (path.equals("attached_melon_stem") || path.equals("attached_pumpkin_stem")) return 0xe0c71c;
        if (path.equals("melon_stem") || path.equals("pumpkin_stem")) {
            int age = 0;
            try { age = Integer.parseInt(state.properties().getOrDefault("age", "0")); } catch (NumberFormatException ignored) {}
            int r = age * 32;
            int g = 255 - age * 8;
            int b = age * 4;
            return (clamp(r, 0, 255) << 16) | (clamp(g, 0, 255) << 8) | clamp(b, 0, 255);
        }
        return 0xffffff;
    }

    static int emissionLevel(Litematic.BlockState state) {
        if (state == null) return 0;
        String path = blockPath(state);
        return switch (path) {
            case "glowstone", "sea_lantern", "shroomlight", "ochre_froglight", "verdant_froglight",
                 "pearlescent_froglight", "jack_o_lantern", "lava", "beacon", "conduit", "end_rod",
                 "fire", "soul_fire", "torch", "wall_torch", "lantern", "campfire" -> 15;
            case "nether_portal" -> 11;
            case "soul_torch", "soul_wall_torch", "soul_lantern", "soul_campfire" -> 10;
            case "magma_block", "crying_obsidian" -> 10;
            case "redstone_lamp", "copper_bulb", "furnace", "blast_furnace", "smoker",
                 "redstone_torch", "redstone_wall_torch", "candle" ->
                    "true".equals(state.properties().get("lit")) ? 15 : 0;
            case "repeater", "comparator" ->
                    "true".equals(state.properties().get("powered")) ? 9 : 0;
            case "respawn_anchor" -> {
                try { yield Integer.parseInt(state.properties().getOrDefault("charges", "0")) > 0 ? 15 : 0; }
                catch (NumberFormatException ignored) { yield 0; }
            }
            default -> path.endsWith("_froglight") || path.endsWith("_lantern") || path.endsWith("_torch") ? 14 : 0;
        };
    }

    private static boolean isEmissive(Litematic.BlockState state) {
        return emissionLevel(state) > 0;
    }

    private static boolean isFullCubeEmissive(Litematic.BlockState state) {
        String path = blockPath(state);
        return path.equals("glowstone") || path.equals("sea_lantern") || path.equals("shroomlight")
                || path.endsWith("_froglight") || path.equals("jack_o_lantern")
                || path.equals("redstone_lamp") || path.equals("copper_bulb")
                || path.equals("magma_block") || path.equals("furnace")
                || path.equals("blast_furnace") || path.equals("smoker");
    }

    private static int blend(int foreground, int background, int alpha) {
        int backgroundAlpha = background >>> 24;
        if (backgroundAlpha == 0) return foreground;
        int inverse = 255 - alpha;
        if (backgroundAlpha >= 254) {
            int red = (((foreground >> 16) & 255) * alpha + ((background >> 16) & 255) * inverse + 127) / 255;
            int green = (((foreground >> 8) & 255) * alpha + ((background >> 8) & 255) * inverse + 127) / 255;
            int blue = ((foreground & 255) * alpha + (background & 255) * inverse + 127) / 255;
            return 0xFF000000 | (red << 16) | (green << 8) | blue;
        }
        int outputAlpha = alpha + backgroundAlpha * inverse / 255;
        if (outputAlpha == 0) return 0;
        int denom = outputAlpha * 255;
        int red = (((foreground >> 16) & 255) * alpha * 255 + ((background >> 16) & 255) * backgroundAlpha * inverse) / denom;
        int green = (((foreground >> 8) & 255) * alpha * 255 + ((background >> 8) & 255) * backgroundAlpha * inverse) / denom;
        int blue = ((foreground & 255) * alpha * 255 + (background & 255) * backgroundAlpha * inverse) / denom;
        return (outputAlpha << 24) | (red << 16) | (green << 8) | blue;
    }

    private static int parseColor(String value) {
        try {
            Color color = Color.decode(value);
            return 0xff000000 | (color.getRGB() & 0xffffff);
        } catch (RuntimeException exception) {
            return 0xff000000;
        }
    }

    private static int clamp(int value, int min, int max) { return Math.max(min, Math.min(max, value)); }
    private static double clamp(double value, double min, double max) { return Math.max(min, Math.min(max, value)); }

    record BakedMesh(
            float[] opaquePositions, float[] opaqueUvs, TextureData[] opaqueTextures,
            int[] opaqueTints, float[] opaqueVertexShades, byte[] opaqueCullable,
            float[] translucentPositions, float[] translucentUvs, TextureData[] translucentTextures,
            int[] translucentTints, float[] translucentVertexShades, byte[] translucentCullable,
            float[] highlightPositions, float[] highlightUvs, TextureData[] highlightTextures,
            int[] highlightColors, byte[] highlightCullable,
            Litematic.Bounds bounds) {}

    private static final class FloatArray {
        private float[] values = new float[2048];
        private int length;
        void add(float value) {
            if (length == values.length) values = Arrays.copyOf(values, values.length * 2);
            values[length++] = value;
        }
        float[] toArray() { return Arrays.copyOf(values, length); }
    }

    private static final class IntArray {
        private int[] values = new int[512];
        private int length;
        void add(int value) {
            if (length == values.length) values = Arrays.copyOf(values, values.length * 2);
            values[length++] = value;
        }
        int[] toArray() { return Arrays.copyOf(values, length); }
    }

    private static final class ByteArray {
        private byte[] values = new byte[512];
        private int length;
        void add(byte value) {
            if (length == values.length) values = Arrays.copyOf(values, values.length * 2);
            values[length++] = value;
        }
        byte[] toArray() { return Arrays.copyOf(values, length); }
    }

    private static final class BlockEntityMap {
        private final long[] keys;
        private final Litematic.BlockEntity[] values;
        private final int mask;

        BlockEntityMap(List<Litematic.BlockEntity> entities) {
            int cap = 16;
            while (cap < entities.size() * 2) cap <<= 1;
            this.keys = new long[cap];
            this.values = new Litematic.BlockEntity[cap];
            this.mask = cap - 1;
            Arrays.fill(keys, Long.MIN_VALUE);
            for (Litematic.BlockEntity e : entities) {
                long k = pack(e.x(), e.y(), e.z());
                int idx = mix(k) & mask;
                while (keys[idx] != Long.MIN_VALUE && keys[idx] != k) idx = (idx + 1) & mask;
                keys[idx] = k;
                values[idx] = e;
            }
        }

        Litematic.BlockEntity get(int x, int y, int z) {
            long k = pack(x, y, z);
            if (k == Long.MIN_VALUE) k++;
            int idx = mix(k) & mask;
            while (keys[idx] != Long.MIN_VALUE) {
                if (keys[idx] == k) return values[idx];
                idx = (idx + 1) & mask;
            }
            return null;
        }

        private static long pack(int x, int y, int z) {
            long k = ((long) (x & 0x1FFFFF) << 42) | ((long) (y & 0x1FFFFF) << 21) | (z & 0x1FFFFFL);
            return k == Long.MIN_VALUE ? 1L : k;
        }

        private static int mix(long z) {
            z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
            z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
            return (int) (z ^ (z >>> 31));
        }
    }

    /** Fast flat-array or open-addressing voxel storage avoiding boxed Position keys. */
    private static final class VoxelGrid {
        final int minX, minY, minZ, maxX, maxY, maxZ;
        final int sizeX, sizeY, sizeZ;
        private final Litematic.BlockState[] flat;
        private final long[] hashKeys;
        private final Litematic.BlockState[] hashValues;
        private final int hashMask;

        VoxelGrid(Litematic.Bounds bounds, List<Litematic.Block> blocks) {
            this.minX = bounds.minX(); this.minY = bounds.minY(); this.minZ = bounds.minZ();
            this.maxX = bounds.maxX(); this.maxY = bounds.maxY(); this.maxZ = bounds.maxZ();
            this.sizeX = Math.max(1, maxX - minX + 1);
            this.sizeY = Math.max(1, maxY - minY + 1);
            this.sizeZ = Math.max(1, maxZ - minZ + 1);
            long vol = (long) sizeX * sizeY * sizeZ;
            if (vol <= 24_000_000L) {
                this.flat = new Litematic.BlockState[(int) vol];
                this.hashKeys = null;
                this.hashValues = null;
                this.hashMask = 0;
                int strideY = sizeX * sizeZ;
                for (Litematic.Block b : blocks) {
                    int rx = b.x() - minX, ry = b.y() - minY, rz = b.z() - minZ;
                    if (rx >= 0 && rx < sizeX && ry >= 0 && ry < sizeY && rz >= 0 && rz < sizeZ) {
                        flat[ry * strideY + rz * sizeX + rx] = b.state();
                    }
                }
            } else {
                this.flat = null;
                int cap = 16;
                while (cap < blocks.size() * 2) cap <<= 1;
                this.hashKeys = new long[cap];
                this.hashValues = new Litematic.BlockState[cap];
                this.hashMask = cap - 1;
                Arrays.fill(hashKeys, Long.MIN_VALUE);
                for (Litematic.Block b : blocks) {
                    long k = key(b.x(), b.y(), b.z());
                    int idx = mix(k) & hashMask;
                    while (hashKeys[idx] != Long.MIN_VALUE && hashKeys[idx] != k) idx = (idx + 1) & hashMask;
                    hashKeys[idx] = k;
                    hashValues[idx] = b.state();
                }
            }
        }

        Litematic.BlockState get(int x, int y, int z) {
            int rx = x - minX, ry = y - minY, rz = z - minZ;
            if (rx < 0 || rx >= sizeX || ry < 0 || ry >= sizeY || rz < 0 || rz >= sizeZ) return null;
            if (flat != null) return flat[(ry * sizeZ + rz) * sizeX + rx];
            long k = key(x, y, z);
            int idx = mix(k) & hashMask;
            while (hashKeys[idx] != Long.MIN_VALUE) {
                if (hashKeys[idx] == k) return hashValues[idx];
                idx = (idx + 1) & hashMask;
            }
            return null;
        }

        Litematic.BlockState getRelative(int rx, int ry, int rz) {
            return flat[(ry * sizeZ + rz) * sizeX + rx];
        }

        private static long key(int x, int y, int z) {
            long k = ((long) (x & 0x1FFFFF) << 42) | ((long) (y & 0x1FFFFF) << 21) | (z & 0x1FFFFFL);
            return k == Long.MIN_VALUE ? 1L : k;
        }

        private static int mix(long z) {
            z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
            z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
            return (int) (z ^ (z >>> 31));
        }
    }

    /** Computes fast Minecraft-style 3D sky & block light propagation across the schematic bounds. */
    private static final class LightField {
        private final int minX, minY, minZ, sizeX, sizeY, sizeZ;
        private final byte[] light;
        private final int[] heightMap;
        private final int minLevel;

        private LightField(int minX, int minY, int minZ, int sizeX, int sizeY, int sizeZ,
                           byte[] light, int[] heightMap, int minLevel) {
            this.minX = minX; this.minY = minY; this.minZ = minZ;
            this.sizeX = sizeX; this.sizeY = sizeY; this.sizeZ = sizeZ;
            this.light = light;
            this.heightMap = heightMap;
            this.minLevel = minLevel;
        }

        static LightField compute(Litematic schematic, VoxelGrid grid, ModelResolver models, RenderOptions options) {
            int minLevel = options.nightVision() ? options.nightVisionLevel() : 0;
            if (!options.smoothLighting()) {
                return new LightField(grid.minX, grid.minY, grid.minZ, grid.sizeX, grid.sizeY, grid.sizeZ, null, null, 15);
            }
            long vol = (long) grid.sizeX * grid.sizeY * grid.sizeZ;
            int sx = grid.sizeX, sy = grid.sizeY, sz = grid.sizeZ;

            if (vol > 6_000_000L || grid.flat == null) {
                int[] hm = new int[sx * sz];
                Arrays.fill(hm, grid.minY - 1);
                for (Litematic.Block b : schematic.blocks()) {
                    if (models.isOpaque(b.state())) {
                        int col = (b.z() - grid.minZ) * sx + (b.x() - grid.minX);
                        if (col >= 0 && col < hm.length && b.y() > hm[col]) hm[col] = b.y();
                    }
                }
                return new LightField(grid.minX, grid.minY, grid.minZ, sx, sy, sz, null, hm, minLevel);
            }

            int total = (int) vol;
            byte[] light = new byte[total];
            int strideY = sx * sz;
            int[] queue = new int[Math.min(total, 262144)];
            int head = 0, tail = 0;

            // Step 1: Top-down sky column fill + seed border & emissive lights
            for (int rz = 0; rz < sz; rz++) {
                for (int rx = 0; rx < sx; rx++) {
                    int sky = 15;
                    for (int ry = sy - 1; ry >= 0; ry--) {
                        int idx = ry * strideY + rz * sx + rx;
                        Litematic.BlockState st = grid.getRelative(rx, ry, rz);
                        int emission = st == null ? 0 : SoftwareRenderer.emissionLevel(st);
                        boolean opaque = st != null && models.isOpaque(st);

                        if (opaque) {
                            sky = 0;
                        } else if (st != null && sky > 0 && lightAttenuation(st) > 0) {
                            sky = Math.max(0, sky - lightAttenuation(st));
                        }

                        boolean onOuterWall = rx == 0 || rx == sx - 1 || rz == 0 || rz == sz - 1;
                        int val = Math.max(sky, emission);
                        if (onOuterWall && !opaque) val = 15;
                        light[idx] = (byte) val;
                    }
                }
            }

            // Step 2: Enqueue light sources (cells > 1 next to darker non-opaque neighbors)
            for (int ry = 0; ry < sy; ry++) {
                int yOff = ry * strideY;
                for (int rz = 0; rz < sz; rz++) {
                    int zOff = yOff + rz * sx;
                    for (int rx = 0; rx < sx; rx++) {
                        int idx = zOff + rx;
                        int lv = light[idx] & 0xFF;
                        if (lv <= 1) continue;
                        if (hasDarkerOpenNeighbor(grid, models, light, rx, ry, rz, sx, sy, sz, strideY, lv)) {
                            if (tail == queue.length) {
                                if (head > 0) {
                                    System.arraycopy(queue, head, queue, 0, tail - head);
                                    tail -= head; head = 0;
                                } else {
                                    queue = Arrays.copyOf(queue, queue.length * 2);
                                }
                            }
                            queue[tail++] = idx;
                        }
                    }
                }
            }

            // Step 3: Flood-fill light propagation into overhangs and interiors
            while (head < tail) {
                int idx = queue[head++];
                int lv = light[idx] & 0xFF;
                if (lv <= 1) continue;
                int ry = idx / strideY;
                int rem = idx - ry * strideY;
                int rz = rem / sx;
                int rx = rem - rz * sx;
                int nextLv = lv - 1;

                if (rx + 1 < sx) tail = tryRelax(grid, models, light, idx + 1, nextLv, queue, head, tail);
                if (rx > 0) tail = tryRelax(grid, models, light, idx - 1, nextLv, queue, head, tail);
                if (rz + 1 < sz) tail = tryRelax(grid, models, light, idx + sx, nextLv, queue, head, tail);
                if (rz > 0) tail = tryRelax(grid, models, light, idx - sx, nextLv, queue, head, tail);
                if (ry + 1 < sy) tail = tryRelax(grid, models, light, idx + strideY, nextLv, queue, head, tail);
                if (ry > 0) tail = tryRelax(grid, models, light, idx - strideY, nextLv, queue, head, tail);
                if (tail >= queue.length - 6) {
                    if (head > queue.length / 2) {
                        System.arraycopy(queue, head, queue, 0, tail - head);
                        tail -= head; head = 0;
                    } else if (queue.length < total) {
                        queue = Arrays.copyOf(queue, Math.min(total + 16, queue.length * 2));
                    } else {
                        break;
                    }
                }
            }

            return new LightField(grid.minX, grid.minY, grid.minZ, sx, sy, sz, light, null, minLevel);
        }

        private static boolean hasDarkerOpenNeighbor(VoxelGrid grid, ModelResolver models, byte[] light,
                                                     int rx, int ry, int rz, int sx, int sy, int sz, int strideY, int lv) {
            int idx = ry * strideY + rz * sx + rx;
            int need = lv - 1;
            if (rx + 1 < sx && canTransmit(grid, models, idx + 1, light, need)) return true;
            if (rx > 0 && canTransmit(grid, models, idx - 1, light, need)) return true;
            if (rz + 1 < sz && canTransmit(grid, models, idx + sx, light, need)) return true;
            if (rz > 0 && canTransmit(grid, models, idx - sx, light, need)) return true;
            if (ry + 1 < sy && canTransmit(grid, models, idx + strideY, light, need)) return true;
            return ry > 0 && canTransmit(grid, models, idx - strideY, light, need);
        }

        private static boolean canTransmit(VoxelGrid grid, ModelResolver models, int idx, byte[] light, int need) {
            if ((light[idx] & 0xFF) >= need) return false;
            Litematic.BlockState st = grid.flat[idx];
            return st == null || !models.isOpaque(st);
        }

        private static int tryRelax(VoxelGrid grid, ModelResolver models, byte[] light, int nIdx, int candidate,
                                    int[] queue, int head, int tail) {
            if ((light[nIdx] & 0xFF) >= candidate) return tail;
            Litematic.BlockState st = grid.flat[nIdx];
            if (st != null && models.isOpaque(st)) return tail;
            int loss = st == null ? 0 : lightAttenuation(st);
            int finalLv = candidate - loss;
            if (finalLv <= (light[nIdx] & 0xFF)) return tail;
            light[nIdx] = (byte) finalLv;
            if (finalLv > 1 && tail < queue.length) queue[tail++] = nIdx;
            return tail;
        }

        private static int lightAttenuation(Litematic.BlockState state) {
            String path = blockPath(state);
            if (path.contains("water") || path.equals("ice") || path.equals("frosted_ice")
                    || path.contains("leaves") || path.equals("tinted_glass") || path.equals("cobweb")) {
                return 1;
            }
            return 0;
        }

        float lightMultiplier(int x, int y, int z) {
            int level = levelAt(x, y, z);
            return 0.56f + 0.44f * (level / 15.0f);
        }

        private int levelAt(int x, int y, int z) {
            int rx = x - minX, ry = y - minY, rz = z - minZ;
            if (rx < 0 || rx >= sizeX || ry < 0 || ry >= sizeY || rz < 0 || rz >= sizeZ) {
                return 15;
            }
            if (light != null) {
                int raw = light[(ry * sizeZ + rz) * sizeX + rx] & 0xFF;
                return Math.max(minLevel, raw);
            }
            if (heightMap != null) {
                int topY = heightMap[rz * sizeX + rx];
                int raw = y > topY ? 15 : 10;
                return Math.max(minLevel, raw);
            }
            return 15;
        }
    }
}
