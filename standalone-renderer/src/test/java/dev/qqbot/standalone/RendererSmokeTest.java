package dev.qqbot.standalone;

import dev.qqbot.standalone.Geometry.BakedModel;
import dev.qqbot.standalone.Geometry.Quad;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public final class RendererSmokeTest {
    private RendererSmokeTest() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Expected bundled resource pack path");
        try (ResourcePacks resources = new ResourcePacks(Path.of(args[0]), List.of())) {
            ModelResolver models = new ModelResolver(resources);
            models.resolve(state("minecraft:not_a_real_block", Map.of()));
            require(!models.diagnostics().isEmpty(), "missing block diagnostic was not recorded");
            BakedModel verticalChain = models.resolve(state("minecraft:chain", Map.of("axis", "y", "waterlogged", "false")));
            BakedModel horizontalChain = models.resolve(state("minecraft:chain", Map.of("axis", "x", "waterlogged", "false")));
            require(verticalChain.quads().size() == 4 && horizontalChain.quads().size() == 4, "chain model was not rendered");
            require(verticalChain.quads().stream().noneMatch(quad -> quad.texture() == resources.missingTexture()), "chain used the missing texture");
            EntityModelResolver entityModels = new EntityModelResolver(resources, models);
            Litematic.Entity itemFrame = new Litematic.Entity("minecraft:item_frame", 0.5, 0.5, 0.5, 0, 0,
                Map.of("Facing", 3, "Item", Map.of("id", "minecraft:diamond", "Count", 1)));
            BakedModel frameModel = entityModels.resolve(itemFrame);
            require(frameModel.quads().size() > 6, "item frame and contained item were not rendered");
            for (Quad q : frameModel.quads()) {
                for (Geometry.Vertex v : q.vertices()) {
                    require(Math.abs(v.position().x()) <= 0.55 && Math.abs(v.position().y()) <= 0.55 && Math.abs(v.position().z()) <= 0.55,
                            "item frame must be centered on (0,0,0), found " + v.position());
                }
            }
            BakedModel enchantedAppleFrame = entityModels.resolve(new Litematic.Entity("minecraft:glow_item_frame",
                    0.5, 0.5, 0.5, 0, 0, Map.of("Facing", 1, "ItemRotation", 1,
                    "Item", Map.of("id", "minecraft:enchanted_golden_apple", "count", 1))));
            require(enchantedAppleFrame.quads().stream().noneMatch(q -> q.texture() == resources.missingTexture()),
                    "enchanted golden apple in glow_item_frame must resolve golden_apple sprite");
            require(enchantedAppleFrame.quads().stream().noneMatch(Quad::shade),
                    "glow_item_frame quads must be fullbright (shade=false)");
            for (String itemCheck : List.of("minecraft:heavy_core", "minecraft:clock", "minecraft:compass", "minecraft:sculk_sensor")) {
                BakedModel checkModel = entityModels.resolve(new Litematic.Entity("minecraft:item_frame",
                        0.5, 0.5, 0.5, 0, 0, Map.of("Facing", 3, "Item", Map.of("id", itemCheck, "count", 1))));
                require(checkModel.quads().stream().noneMatch(q -> q.texture() == resources.missingTexture()),
                        itemCheck + " in item frame must not use missing texture");
            }
            for (String otherId : List.of("minecraft:chest_minecart", "minecraft:armor_stand", "minecraft:painting", "minecraft:oak_chest_boat")) {
                BakedModel m = entityModels.resolve(new Litematic.Entity(otherId, 0.5, 0.5, 0.5, 45f, 0f, Map.of()));
                require(!m.quads().isEmpty(), otherId + " entity was not rendered");
                require(m.quads().stream().noneMatch(q -> q.texture() == resources.missingTexture()),
                        otherId + " used missing texture");
            }
            require(Litematic.isContainerBlockEntity("minecraft:chest"), "chest container was not filtered");
            require(Litematic.isContainerBlockEntity("minecraft:shulker_box"), "shulker container was not filtered");
            require(!Litematic.isContainerBlockEntity("minecraft:banner"), "banner data must remain available for rendering");

            BakedModel playerHead = models.resolve(
                state("minecraft:player_head", Map.of("rotation", "4")),
                blockEntity("minecraft:skull", Map.of()));
            require(playerHead.quads().size() == 12, "player head base and overlay were not rendered");

            BakedModel wallHead = models.resolve(
                state("minecraft:wither_skeleton_wall_skull", Map.of("facing", "east")),
                blockEntity("minecraft:skull", Map.of()));
            require(wallHead.quads().size() == 6, "wall skull was not rendered");
            require(wallHead.quads().stream().noneMatch(quad -> quad.texture() == resources.missingTexture()),
                "wall skull used the missing texture");

            Litematic.BlockState bannerState = state("minecraft:white_banner", Map.of("rotation", "2"));
            BakedModel plainBanner = models.resolve(bannerState, blockEntity("minecraft:banner", Map.of()));
            BakedModel patternedBanner = models.resolve(bannerState, blockEntity("minecraft:banner", Map.of(
                "patterns", List.of(Map.of("pattern", "minecraft:creeper", "color", "red")))));
            require(patternedBanner.quads().size() == 18, "standing banner cloth, bar, and pole were not rendered");
            require(imageHash(firstTexture(plainBanner)) != imageHash(firstTexture(patternedBanner)),
                "banner pattern did not change the composed texture");

            BakedModel wallBanner = models.resolve(
                state("minecraft:blue_wall_banner", Map.of("facing", "south")),
                blockEntity("minecraft:banner", Map.of("Patterns", List.of(Map.of("Pattern", "bo", "Color", 15)))));
            require(wallBanner.quads().size() == 12, "wall banner cloth and bar were not rendered");

            BakedModel grass = models.resolve(state("minecraft:grass", Map.of()));
            require(!grass.quads().isEmpty(), "legacy grass was not mapped to short_grass");
            BakedModel structureVoid = models.resolve(state("minecraft:structure_void", Map.of()));
            require(structureVoid.quads().isEmpty(), "structure void must not render as a solid cube");
            BakedModel decoratedPot = models.resolve(state("minecraft:decorated_pot", Map.of()));
            require(!decoratedPot.quads().isEmpty(), "decorated pot model was not rendered");

            Litematic.BlockState playerState = state("minecraft:player_head", Map.of("rotation", "4"));
            Litematic.BlockState bannerBlockState = state("minecraft:white_banner", Map.of("rotation", "2"));
            Litematic.BlockState skullState = state("minecraft:wither_skeleton_wall_skull", Map.of("facing", "east"));
            Litematic schematic = new Litematic(
                List.of(
                    new Litematic.Block(0, 0, 0, playerState),
                    new Litematic.Block(1, 0, 0, bannerBlockState),
                    new Litematic.Block(2, 0, 0, skullState)),
                List.of(
                    new Litematic.BlockEntity(0, 0, 0, "minecraft:skull", Map.of()),
                    new Litematic.BlockEntity(1, 0, 0, "minecraft:banner", Map.of(
                        "patterns", List.of(Map.of("pattern", "minecraft:creeper", "color", "red")))),
                    new Litematic.BlockEntity(2, 0, 0, "minecraft:skull", Map.of())),
                List.of(), new Litematic.Bounds(0, 0, 0, 2, 1, 0));
            SoftwareRenderer renderer = new SoftwareRenderer(schematic, models, entityModels);
            Path output = Files.createTempFile("litematic-head-banner-smoke-", ".png");
            Path sixFaceOutput = Files.createTempFile("litematic-six-face-smoke-", ".png");
            Path verticalOutput = Files.createTempFile("litematic-six-face-vertical-smoke-", ".png");
            try {
                SoftwareRenderer.Settings settings = new SoftwareRenderer.Settings(256, 1, 135, 36, 0.78, "#000000", true);
                renderer.render(settings, 135, output);
                BufferedImage rendered = javax.imageio.ImageIO.read(output.toFile());
                require(rendered != null && rendered.getWidth() == 256 && rendered.getHeight() == 256,
                    "head and banner integration render did not create a valid PNG");
                require(opaquePixels(rendered) > 100, "head and banner integration render was empty");

                renderer.renderSixFaces(settings, 300, "horizontal", sixFaceOutput);
                BufferedImage sixFaces = javax.imageio.ImageIO.read(sixFaceOutput.toFile());
                require(sixFaces != null && sixFaces.getWidth() == 300 && sixFaces.getHeight() == 200,
                    "horizontal six-face render did not use the requested 3x2 dimensions");
                require(opaquePixels(sixFaces) > 500, "horizontal six-face material render was empty");
                requireWhitePixel(sixFaces, 7, 19, "up label");
                requireWhitePixel(sixFaces, 105, 8, "down label");
                requireWhitePixel(sixFaces, 204, 9, "east label");
                requireWhitePixel(sixFaces, 7, 114, "south label");
                requireWhitePixel(sixFaces, 106, 116, "west label");
                requireWhitePixel(sixFaces, 207, 117, "north label");

                renderer.renderSixFaces(settings, 300, "vertical", verticalOutput);
                BufferedImage vertical = javax.imageio.ImageIO.read(verticalOutput.toFile());
                require(vertical != null && vertical.getWidth() == 200 && vertical.getHeight() == 300,
                    "vertical six-face render did not use the requested 2x3 dimensions");
                require(opaquePixels(vertical) > 500, "vertical six-face material render was empty");
            } finally {
                Files.deleteIfExists(output);
                Files.deleteIfExists(sixFaceOutput);
                Files.deleteIfExists(verticalOutput);
            }

            Litematic beaconSchematic = new Litematic(
                List.of(new Litematic.Block(0, 0, 0, state("minecraft:beacon", Map.of()))),
                List.of(), List.of(), new Litematic.Bounds(0, 0, 0, 0, 0, 0));
            SoftwareRenderer beaconRenderer = new SoftwareRenderer(beaconSchematic, models, entityModels);
            SoftwareRenderer.BakedMesh beaconMesh = beaconRenderer.bakeMesh();
            float maximumBeamY = 0.0f;
            for (int index = 1; index < beaconMesh.translucentPositions().length; index += 3) {
                maximumBeamY = Math.max(maximumBeamY, beaconMesh.translucentPositions()[index]);
            }
            require(maximumBeamY >= 17.0f, "beacon beam geometry was not added above the beacon");
            Path beaconOutput = Files.createTempFile("litematic-beacon-smoke-", ".png");
            try {
                beaconRenderer.render(new SoftwareRenderer.Settings(256, 1, 135, 36, 0.78, "#000000", true),
                    135, beaconOutput);
                BufferedImage beaconImage = javax.imageio.ImageIO.read(beaconOutput.toFile());
                require(beaconImage != null && opaquePixels(beaconImage) > 100,
                    "beacon render did not create visible pixels");
            } finally {
                Files.deleteIfExists(beaconOutput);
            }

            // Verify grass_block opacity fix and smooth lighting (UP brighter than side, AO corner darker than open)
            require(models.isOpaque(state("minecraft:grass_block", Map.of("snowy", "false"))),
                    "grass_block must be opaque");
            require(!models.isOpaque(state("minecraft:ice", Map.of())), "ice must be non-opaque");
            require(models.isOpaque(state("minecraft:oak_slab", Map.of("type", "double", "waterlogged", "false"))),
                    "double oak_slab must be opaque");

            Litematic smoothRoom = new Litematic(
                    List.of(
                            new Litematic.Block(0, 0, 0, state("minecraft:white_concrete", Map.of())),
                            new Litematic.Block(1, 0, 0, state("minecraft:white_concrete", Map.of())),
                            new Litematic.Block(2, 0, 0, state("minecraft:white_concrete", Map.of())),
                            new Litematic.Block(0, 1, 0, state("minecraft:white_concrete", Map.of())),
                            new Litematic.Block(0, 0, 1, state("minecraft:oak_stairs", Map.of(
                                    "facing", "north", "half", "bottom", "shape", "straight", "waterlogged", "true")))),
                    List.of(), List.of(), new Litematic.Bounds(0, 0, 0, 2, 1, 1));
            SoftwareRenderer smoothRenderer = new SoftwareRenderer(smoothRoom, models, entityModels, RenderOptions.CLIENTLESS_DEFAULT);
            SoftwareRenderer.BakedMesh smoothMesh = smoothRenderer.bakeMesh();
            require(smoothMesh.translucentTints().length > 0, "waterlogged stairs must emit translucent water quads");

            BufferedImage topView = smoothRenderer.renderView(smoothMesh, new SoftwareRenderer.ViewSpec(
                    128, 128, 1, 0, 89.9, 1.0, true, 0, true, 1.0));
            BufferedImage sideView = smoothRenderer.renderView(smoothMesh, new SoftwareRenderer.ViewSpec(
                    128, 128, 1, 180, 0, 1.0, true, 0, true, 1.0));
            require(averageLuma(topView) > averageLuma(sideView),
                    "top face must be brighter than side face under fixed outward normals");

            // Verify BlockHighlightRule matching & normalization
            require("minecraft:observer".equals(BlockHighlightRule.normalizePattern("observer")),
                    "bare pattern must normalize to minecraft: namespace");
            require("*_shulker_box".equals(BlockHighlightRule.normalizePattern("*_shulker_box")),
                    "leading wildcard pattern must be preserved");
            require(BlockHighlightRule.DEFAULT_COLOR_ARGB == BlockHighlightRule.parseColorArgb("", BlockHighlightRule.DEFAULT_COLOR_ARGB),
                    "blank color must fall back to default white");
            List<BlockHighlightRule> hlRules = List.of(
                    new BlockHighlightRule("*_block", 0xFF00FF00),
                    new BlockHighlightRule("minecraft:gold_block", 0xFFFFFFFF),
                    new BlockHighlightRule("*shulker_box", 0xFF00FFFF));
            require(Integer.valueOf(0xFFFFFFFF).equals(BlockHighlightRule.matchColor(hlRules, "gold_block")),
                    "exact rule must take precedence over wildcard rule");
            require(Integer.valueOf(0xFF00FF00).equals(BlockHighlightRule.matchColor(hlRules, "minecraft:diamond_block")),
                    "wildcard *_block must match diamond_block");
            require(Integer.valueOf(0xFF00FFFF).equals(BlockHighlightRule.matchColor(hlRules, "minecraft:red_shulker_box")),
                    "wildcard *shulker_box must match red_shulker_box");
            require(BlockHighlightRule.matchColor(hlRules, "minecraft:stone") == null,
                    "unmatched block must return null");

            // Verify BlockOutlineCompositor pure white edge + tight outer halo + multi-color boundary
            int compSize = 96;
            int[] compBg = new int[compSize * compSize];
            int[] compSil = new int[compSize * compSize];
            for (int y = 16; y < 80; y++) {
                for (int x = 16; x < 48; x++) compSil[y * compSize + x] = 0xFFFFFFFF;
                for (int x = 48; x < 80; x++) compSil[y * compSize + x] = 0xFF00FFFF;
            }
            BlockOutlineCompositor.composite(compBg, compSil, compSize, compSize, true);
            require((compBg[15 * compSize + 16] & 0xFFFFFFFF) == 0xFFFFFFFF,
                    "1px outer white silhouette edge pixel must stay pure #FFFFFF");
            require((compBg[16 * compSize + 16] >>> 24) < 128,
                    "interior corner pixel must not be overwritten by solid 1px outer rim");
            require((compBg[48 * compSize + 32] & 0xFFFFFFFF) == 0,
                    "deep interior pixels away from glow halo must stay untouched");
            require((compBg[13 * compSize + 32] >>> 24) > 0 && (compBg[13 * compSize + 32] & 0x00FFFFFF) == 0x00FFFFFF,
                    "outer halo next to white silhouette must glow white");
            require((compBg[3 * compSize + 32] >>> 24) == 0,
                    "tight default halo (spread=3) must not leak 12px away from silhouette");
            require((compBg[48 * compSize + 47] & 0x00FFFFFF) == 0x00FFFFFF
                    && (compBg[48 * compSize + 48] & 0x00FFFFFF) == 0x00FFFF,
                    "adjacent differently colored silhouettes must render a dividing outline");

            // Verify zero-spread crisp rim & tunable thickness / spread controls
            int[] zeroSpreadBg = new int[compSize * compSize];
            BlockOutlineCompositor.composite(zeroSpreadBg, compSil, compSize, compSize, true, true, 1.0f, 0.0f);
            require((zeroSpreadBg[15 * compSize + 32] & 0xFFFFFFFF) == 0xFFFFFFFF
                    && (zeroSpreadBg[14 * compSize + 32] >>> 24) == 0
                    && (zeroSpreadBg[16 * compSize + 32] >>> 24) == 0,
                    "spread=0 + thickness=1 must emit only a 1px crisp outer rim with zero halo");

            int[] thickBg = new int[compSize * compSize];
            BlockOutlineCompositor.composite(thickBg, compSil, compSize, compSize, true, true, 3.0f, 0.0f);
            require((thickBg[14 * compSize + 32] & 0xFFFFFFFF) == 0xFFFFFFFF
                    && (thickBg[17 * compSize + 32] >>> 24) == 0,
                    "thickness=3 must grow crisp rim outward to 3px without eating interior");

            int[] tightSpreadBg = new int[compSize * compSize];
            int[] wideSpreadBg = new int[compSize * compSize];
            BlockOutlineCompositor.composite(tightSpreadBg, compSil, compSize, compSize, true, true, 1.0f, 2.0f);
            BlockOutlineCompositor.composite(wideSpreadBg, compSil, compSize, compSize, true, true, 1.0f, 8.0f);
            require((tightSpreadBg[6 * compSize + 32] >>> 24) == 0
                    && (wideSpreadBg[6 * compSize + 32] >>> 24) > 0,
                    "spread=8 must extend outer halo farther than spread=2");

            // Verify hollow glass-frame holes & specular streaks do NOT emit inner contours in wholeSilhouette mode
            int[] glassBg = new int[compSize * compSize];
            int[] glassSil = new int[compSize * compSize];
            for (int y = 16; y < 80; y++) {
                for (int x = 16; x < 80; x++) {
                    if (x == 16 || x == 79 || y == 16 || y == 79) {
                        glassSil[y * compSize + x] = 0xFFFFFFFF;
                    }
                }
            }
            // Add a 1px pinhole on the top border + an isolated specular streak inside the hollow cavity.
            glassSil[16 * compSize + 48] = 0;
            glassSil[35 * compSize + 35] = 0xFFFFFFFF;
            BlockOutlineCompositor.composite(glassBg, glassSil, compSize, compSize, true, true, 1.0f, 3.0f);
            require((glassBg[48 * compSize + 15] & 0xFFFFFFFF) == 0xFFFFFFFF,
                    "hollow frame outer boundary must emit pure white contour");
            require((glassBg[35 * compSize + 34] >>> 24) == 0 && (glassBg[48 * compSize + 26] >>> 24) == 0
                    && (glassBg[48 * compSize + 17] >>> 24) < 32,
                    "enclosed glass interior and reflection streaks must stay completely free of inner contours/glow");

            // Verify through-wall buried block highlight in full SoftwareRenderer pipeline
            List<Litematic.Block> buriedBlocks = new java.util.ArrayList<>();
            for (int x = 0; x < 3; x++) {
                for (int y = 0; y < 3; y++) {
                    for (int z = 0; z < 3; z++) {
                        boolean center = x == 1 && y == 1 && z == 1;
                        buriedBlocks.add(new Litematic.Block(x, y, z, state(
                                center ? "minecraft:observer" : "minecraft:black_concrete", Map.of())));
                    }
                }
            }
            Litematic buriedSchematic = new Litematic(buriedBlocks, List.of(), List.of(), new Litematic.Bounds(0, 0, 0, 2, 2, 2));
            RenderOptions hlOptions = new RenderOptions(false, true, false, 15,
                    List.of(new BlockHighlightRule("observer", BlockHighlightRule.DEFAULT_COLOR_ARGB)));
            SoftwareRenderer hlRenderer = new SoftwareRenderer(buriedSchematic, models, entityModels, hlOptions);
            SoftwareRenderer.BakedMesh hlMesh = hlRenderer.bakeMesh();
            require(hlMesh.highlightColors().length > 0, "buried highlighted block must retain highlight quads");
            BufferedImage hlImage = hlRenderer.renderView(hlMesh, new SoftwareRenderer.ViewSpec(
                    128, 128, 2, 135, 36, 1.0, true, 0x000000, false, 1.0));
            int pureWhiteCount = 0;
            for (int y = 0; y < hlImage.getHeight(); y++) {
                for (int x = 0; x < hlImage.getWidth(); x++) {
                    if ((hlImage.getRGB(x, y) & 0x00FFFFFF) == 0x00FFFFFF) pureWhiteCount++;
                }
            }
            require(pureWhiteCount >= 20, "buried observer must project pure white through-wall outline on black shell, got " + pureWhiteCount);

            // Verify whole-schematic luminous contour glow (BlockHighlightMode.ALL)
            RenderOptions allGlowOptions = new RenderOptions(false, true, false, 15,
                    BlockHighlightMode.ALL, BlockHighlightRule.DEFAULT_COLOR_ARGB, List.of());
            SoftwareRenderer allGlowRenderer = new SoftwareRenderer(buriedSchematic, models, entityModels, allGlowOptions);
            BufferedImage allGlowImage = allGlowRenderer.renderView(allGlowRenderer.bakeMesh(),
                    new SoftwareRenderer.ViewSpec(256, 256, 1, 135, 36, 1.0, true, 0x000000, false, 1.0));
            int rimWhite = 0;
            int haloGlow = 0;
            for (int y = 0; y < allGlowImage.getHeight(); y++) {
                for (int x = 0; x < allGlowImage.getWidth(); x++) {
                    int rgb = allGlowImage.getRGB(x, y) & 0xFFFFFF;
                    int r = (rgb >>> 16) & 0xFF, g = (rgb >>> 8) & 0xFF, b = rgb & 0xFF;
                    if (rgb == 0xFFFFFF) rimWhite++;
                    else if (r == g && g == b && r >= 20 && r <= 240) haloGlow++;
                }
            }
            require(rimWhite >= 100 && haloGlow >= 200,
                    "whole-schematic glow must emit pure white contour and soft outer halo (rim="
                            + rimWhite + ", halo=" + haloGlow + ")");

            // Verify clear glass wall has outer contour glow without inner face outlines
            List<Litematic.Block> glassBlocks = new java.util.ArrayList<>();
            for (int x = 0; x < 3; x++) {
                for (int y = 0; y < 3; y++) {
                    glassBlocks.add(new Litematic.Block(x, y, 0, state("minecraft:glass", Map.of())));
                }
            }
            Litematic glassSchematic = new Litematic(glassBlocks, List.of(), List.of(), new Litematic.Bounds(0, 0, 0, 2, 2, 0));
            RenderOptions glassGlowOptions = new RenderOptions(false, true, false, 15,
                    BlockHighlightMode.ALL, BlockHighlightRule.DEFAULT_COLOR_ARGB, List.of(), 1.0f, 0.0f);
            SoftwareRenderer glassRenderer = new SoftwareRenderer(glassSchematic, models, entityModels, glassGlowOptions);
            BufferedImage glassGlowImg = glassRenderer.renderView(glassRenderer.bakeMesh(),
                    new SoftwareRenderer.ViewSpec(256, 256, 1, 135, 36, 1.0, true, 0x000000, false, 1.0));
            int centerWhite = 0;
            int minCenter = 96, maxCenter = 160;
            for (int y = minCenter; y < maxCenter; y++) {
                for (int x = minCenter; x < maxCenter; x++) {
                    if ((glassGlowImg.getRGB(x, y) & 0xFFFFFF) == 0xFFFFFF) centerWhite++;
                }
            }
            require(centerWhite == 0,
                    "interior of 3x3 clear glass wall must not emit pure white inner outlines, found " + centerWhite);

            // Verify MapArtRenderer renders a valid PNG without Minecraft client
            Path mapSource = Files.createTempFile("litematic-mapart-src-", ".litematic");
            Path mapOut = Files.createTempFile("litematic-mapart-out-", ".png");
            try {
                writeTinyLitematic(mapSource);
                MapArtRenderer.MapArtResult mapRes = MapArtRenderer.renderMapArt(mapSource, Path.of(args[0]), List.of(), mapOut);
                require(mapRes.width() == 256 && mapRes.height() == 256, "unexpected map art dimensions: " + mapRes);
                BufferedImage mapImg = javax.imageio.ImageIO.read(mapOut.toFile());
                require(mapImg != null && opaquePixels(mapImg) > 60000, "map art output was empty");
            } finally {
                Files.deleteIfExists(mapSource);
                Files.deleteIfExists(mapOut);
                PreviewEngine.invalidateCache();
            }

            // Verify Vanilla Structure (.nbt) and Create blueprint (.nbt) support
            Path vanillaNbt = Files.createTempFile("vanilla-structure-", ".nbt");
            Path multiPaletteNbt = Files.createTempFile("vanilla-palettes-", ".nbt");
            Path createNbt = Files.createTempFile("create-blueprint-", ".nbt");
            Path nbtMapOut = Files.createTempFile("nbt-mapart-out-", ".png");
            try {
                writeTinyVanillaStructure(vanillaNbt, true, false);
                Litematic loadedVanilla = Litematic.read(vanillaNbt);
                require(loadedVanilla.blocks().size() == 2, "vanilla structure should skip air and structure_void");
                require(loadedVanilla.entities().size() == 1, "vanilla structure entity should be loaded");
                SoftwareRenderer vanillaRenderer = new SoftwareRenderer(loadedVanilla, models, entityModels);
                BufferedImage vanillaImg = vanillaRenderer.renderView(vanillaRenderer.bakeMesh(),
                        new SoftwareRenderer.ViewSpec(128, 128, 1, 135, 36, 1.0, true, 0, true, 1.0));
                require(opaquePixels(vanillaImg) > 50, "vanilla .nbt render was empty");

                writeTinyVanillaStructure(multiPaletteNbt, false, true);
                Litematic loadedMulti = Litematic.read(multiPaletteNbt);
                require(loadedMulti.blocks().size() == 2, "multi-palette uncompressed .nbt should read palette 0");

                writeCreateBlueprint(createNbt);
                Litematic loadedCreate = Litematic.read(createNbt);
                require(loadedCreate.blocks().size() == 5, "create blueprint blocks count mismatch: " + loadedCreate.blocks().size());
                require(loadedCreate.entities().isEmpty(), "create:super_glue technical entity should be skipped");
                require(!models.isOpaque(state("create:shaft", Map.of("axis", "y"))), "create:shaft must not be opaque");
                SoftwareRenderer createRenderer = new SoftwareRenderer(loadedCreate, models, entityModels);
                BufferedImage createImg = createRenderer.renderView(createRenderer.bakeMesh(),
                        new SoftwareRenderer.ViewSpec(192, 192, 1, 135, 36, 1.0, true, 0, true, 1.0));
                require(opaquePixels(createImg) > 100, "create blueprint render was empty");

                MapArtRenderer.MapArtResult nbtMap = MapArtRenderer.renderMapArt(vanillaNbt, Path.of(args[0]), List.of(), nbtMapOut);
                require(nbtMap.width() > 0 && nbtMap.height() > 0, "map art failed for .nbt structure");
            } finally {
                Files.deleteIfExists(vanillaNbt);
                Files.deleteIfExists(multiPaletteNbt);
                Files.deleteIfExists(createNbt);
                Files.deleteIfExists(nbtMapOut);
                PreviewEngine.invalidateCache();
            }

            // Verify Sponge Schematic v2 & v3 (.schem) support
            Path spongeV2 = Files.createTempFile("sponge-v2-", ".schem");
            Path spongeV3 = Files.createTempFile("sponge-v3-", ".schem");
            Path schemMapOut = Files.createTempFile("schem-mapart-", ".png");
            try {
                writeSpongeV2(spongeV2);
                Litematic v2Loaded = Litematic.read(spongeV2);
                require(v2Loaded.blocks().size() == 3, "sponge v2 should load 3 non-air blocks, got " + v2Loaded.blocks().size());
                require(v2Loaded.blockEntities().size() == 1, "sponge v2 banner block entity should be loaded");
                SoftwareRenderer v2Renderer = new SoftwareRenderer(v2Loaded, models, entityModels);
                BufferedImage v2Img = v2Renderer.renderView(v2Renderer.bakeMesh(),
                        new SoftwareRenderer.ViewSpec(128, 128, 1, 135, 36, 1.0, true, 0, true, 1.0));
                require(opaquePixels(v2Img) > 50, "sponge v2 .schem render was empty");

                writeSpongeV3(spongeV3);
                Litematic v3Loaded = Litematic.read(spongeV3);
                require(v3Loaded.blocks().size() == 2, "sponge v3 should load 2 non-air blocks, got " + v3Loaded.blocks().size());
                SoftwareRenderer v3Renderer = new SoftwareRenderer(v3Loaded, models, entityModels);
                BufferedImage v3Img = v3Renderer.renderView(v3Renderer.bakeMesh(),
                        new SoftwareRenderer.ViewSpec(128, 128, 1, 135, 36, 1.0, true, 0, true, 1.0));
                require(opaquePixels(v3Img) > 50, "sponge v3 .schem render was empty");

                MapArtRenderer.MapArtResult schemMap = MapArtRenderer.renderMapArt(spongeV2, Path.of(args[0]), List.of(), schemMapOut);
                require(schemMap.width() > 0 && schemMap.height() > 0, "map art failed for .schem");
            } finally {
                Files.deleteIfExists(spongeV2);
                Files.deleteIfExists(spongeV3);
                Files.deleteIfExists(schemMapOut);
                PreviewEngine.invalidateCache();
            }
        }
        System.out.println("Renderer smoke test passed: heads, banners, beacon, smooth lighting, waterlogged, map art, nbt/create & schem");
    }

    private static double averageLuma(BufferedImage image) {
        long sum = 0;
        long count = 0;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int p = image.getRGB(x, y);
                if ((p >>> 24) < 128) continue;
                int r = (p >>> 16) & 0xFF, g = (p >>> 8) & 0xFF, b = p & 0xFF;
                sum += (299L * r + 587L * g + 114L * b) / 1000L;
                count++;
            }
        }
        return count == 0 ? 0.0 : (double) sum / count;
    }

    private static void writeTinyLitematic(Path path) throws Exception {
        var baos = new java.io.ByteArrayOutputStream();
        try (var out = new java.io.DataOutputStream(new java.util.zip.GZIPOutputStream(baos))) {
            // Root Compound ""
            out.writeByte(10); out.writeUTF("");
            out.writeByte(3); out.writeUTF("Version"); out.writeInt(7);
            out.writeByte(10); out.writeUTF("Regions");
            out.writeByte(10); out.writeUTF("Main");
            out.writeByte(10); out.writeUTF("Position");
            out.writeByte(3); out.writeUTF("x"); out.writeInt(0);
            out.writeByte(3); out.writeUTF("y"); out.writeInt(0);
            out.writeByte(3); out.writeUTF("z"); out.writeInt(0);
            out.writeByte(0);
            out.writeByte(10); out.writeUTF("Size");
            out.writeByte(3); out.writeUTF("x"); out.writeInt(2);
            out.writeByte(3); out.writeUTF("y"); out.writeInt(1);
            out.writeByte(3); out.writeUTF("z"); out.writeInt(2);
            out.writeByte(0);
            out.writeByte(9); out.writeUTF("BlockStatePalette");
            out.writeByte(10); out.writeInt(2);
            out.writeByte(8); out.writeUTF("Name"); out.writeUTF("minecraft:air"); out.writeByte(0);
            out.writeByte(8); out.writeUTF("Name"); out.writeUTF("minecraft:gold_block"); out.writeByte(0);
            out.writeByte(12); out.writeUTF("BlockStates"); out.writeInt(1);
            out.writeLong(0b01_01_01_01L);
            out.writeByte(0); // end Main
            out.writeByte(0); // end Regions
            out.writeByte(0); // end Root
        }
        Files.write(path, baos.toByteArray());
    }

    private static void writeTinyVanillaStructure(Path path, boolean gzip, boolean multiPalette) throws Exception {
        var baos = new java.io.ByteArrayOutputStream();
        try (var out = new java.io.DataOutputStream(gzip ? new java.util.zip.GZIPOutputStream(baos) : baos)) {
            out.writeByte(10); out.writeUTF("");
            out.writeByte(3); out.writeUTF("DataVersion"); out.writeInt(3955);
            out.writeByte(9); out.writeUTF("size"); out.writeByte(3); out.writeInt(3);
            out.writeInt(3); out.writeInt(2); out.writeInt(2);

            if (multiPalette) {
                out.writeByte(9); out.writeUTF("palettes"); out.writeByte(9); out.writeInt(1);
                out.writeByte(10); out.writeInt(3);
            } else {
                out.writeByte(9); out.writeUTF("palette"); out.writeByte(10); out.writeInt(3);
            }
            out.writeByte(8); out.writeUTF("Name"); out.writeUTF("minecraft:structure_void"); out.writeByte(0);
            out.writeByte(8); out.writeUTF("Name"); out.writeUTF("minecraft:stone"); out.writeByte(0);
            out.writeByte(8); out.writeUTF("Name"); out.writeUTF("minecraft:gold_block"); out.writeByte(0);

            out.writeByte(9); out.writeUTF("blocks"); out.writeByte(10); out.writeInt(3);
            writeStructureBlock(out, 0, 0, 0, 1);
            writeStructureBlock(out, 1, 0, 0, 2);
            writeStructureBlock(out, 2, 1, 1, 0);

            out.writeByte(9); out.writeUTF("entities"); out.writeByte(10); out.writeInt(1);
            out.writeByte(9); out.writeUTF("pos"); out.writeByte(6); out.writeInt(3);
            out.writeDouble(0.5); out.writeDouble(1.0); out.writeDouble(0.5);
            out.writeByte(10); out.writeUTF("nbt");
            out.writeByte(8); out.writeUTF("id"); out.writeUTF("minecraft:armor_stand"); out.writeByte(0);
            out.writeByte(0);

            out.writeByte(0);
        }
        Files.write(path, baos.toByteArray());
    }

    private static void writeCreateBlueprint(Path path) throws Exception {
        var baos = new java.io.ByteArrayOutputStream();
        try (var out = new java.io.DataOutputStream(new java.util.zip.GZIPOutputStream(baos))) {
            out.writeByte(10); out.writeUTF("");
            out.writeByte(3); out.writeUTF("DataVersion"); out.writeInt(3465);
            out.writeByte(9); out.writeUTF("size"); out.writeByte(3); out.writeInt(3);
            out.writeInt(5); out.writeInt(2); out.writeInt(1);

            out.writeByte(9); out.writeUTF("palette"); out.writeByte(10); out.writeInt(5);
            out.writeByte(8); out.writeUTF("Name"); out.writeUTF("create:andesite_casing"); out.writeByte(0);
            out.writeByte(8); out.writeUTF("Name"); out.writeUTF("create:shaft");
            out.writeByte(10); out.writeUTF("Properties"); out.writeByte(8); out.writeUTF("axis"); out.writeUTF("y"); out.writeByte(0);
            out.writeByte(0);
            out.writeByte(8); out.writeUTF("Name"); out.writeUTF("create:cogwheel");
            out.writeByte(10); out.writeUTF("Properties"); out.writeByte(8); out.writeUTF("axis"); out.writeUTF("y"); out.writeByte(0);
            out.writeByte(0);
            out.writeByte(8); out.writeUTF("Name"); out.writeUTF("create:belt");
            out.writeByte(10); out.writeUTF("Properties"); out.writeByte(8); out.writeUTF("horizontal_facing"); out.writeUTF("north"); out.writeByte(0);
            out.writeByte(0);
            out.writeByte(8); out.writeUTF("Name"); out.writeUTF("create:copycat_panel");
            out.writeByte(10); out.writeUTF("Properties"); out.writeByte(8); out.writeUTF("facing"); out.writeUTF("north"); out.writeByte(0);
            out.writeByte(0);

            out.writeByte(9); out.writeUTF("blocks"); out.writeByte(10); out.writeInt(5);
            writeStructureBlock(out, 0, 0, 0, 0);
            writeStructureBlock(out, 1, 0, 0, 1);
            writeStructureBlock(out, 2, 0, 0, 2);
            writeStructureBlock(out, 3, 0, 0, 3);
            out.writeByte(9); out.writeUTF("pos"); out.writeByte(3); out.writeInt(3);
            out.writeInt(4); out.writeInt(0); out.writeInt(0);
            out.writeByte(3); out.writeUTF("state"); out.writeInt(4);
            out.writeByte(10); out.writeUTF("nbt");
            out.writeByte(8); out.writeUTF("id"); out.writeUTF("create:copycat");
            out.writeByte(10); out.writeUTF("Material"); out.writeByte(8); out.writeUTF("Name"); out.writeUTF("minecraft:oak_planks"); out.writeByte(0);
            out.writeByte(0);
            out.writeByte(0);

            out.writeByte(9); out.writeUTF("entities"); out.writeByte(10); out.writeInt(1);
            out.writeByte(9); out.writeUTF("pos"); out.writeByte(6); out.writeInt(3);
            out.writeDouble(0.0); out.writeDouble(0.0); out.writeDouble(0.0);
            out.writeByte(10); out.writeUTF("nbt");
            out.writeByte(8); out.writeUTF("id"); out.writeUTF("create:super_glue"); out.writeByte(0);
            out.writeByte(0);

            out.writeByte(0);
        }
        Files.write(path, baos.toByteArray());
    }

    private static void writeSpongeV2(Path path) throws Exception {
        var baos = new java.io.ByteArrayOutputStream();
        try (var out = new java.io.DataOutputStream(new java.util.zip.GZIPOutputStream(baos))) {
            out.writeByte(10); out.writeUTF("Schematic");
            out.writeByte(3); out.writeUTF("Version"); out.writeInt(2);
            out.writeByte(3); out.writeUTF("DataVersion"); out.writeInt(3105);
            out.writeByte(2); out.writeUTF("Width"); out.writeShort(2);
            out.writeByte(2); out.writeUTF("Height"); out.writeShort(2);
            out.writeByte(2); out.writeUTF("Length"); out.writeShort(1);
            out.writeByte(10); out.writeUTF("Palette");
            out.writeByte(3); out.writeUTF("minecraft:air"); out.writeInt(0);
            out.writeByte(3); out.writeUTF("minecraft:oak_stairs[facing=north,half=bottom,shape=straight,waterlogged=true]"); out.writeInt(1);
            out.writeByte(3); out.writeUTF("minecraft:white_banner[rotation=2]"); out.writeInt(2);
            out.writeByte(3); out.writeUTF("minecraft:smooth_stone"); out.writeInt(3);
            out.writeByte(0);
            byte[] blockData = new byte[] {1, 3, 2, 0};
            out.writeByte(7); out.writeUTF("BlockData"); out.writeInt(blockData.length); out.write(blockData);
            out.writeByte(9); out.writeUTF("BlockEntities"); out.writeByte(10); out.writeInt(1);
            out.writeByte(8); out.writeUTF("Id"); out.writeUTF("minecraft:banner");
            out.writeByte(11); out.writeUTF("Pos"); out.writeInt(3); out.writeInt(0); out.writeInt(1); out.writeInt(0);
            out.writeByte(0);
            out.writeByte(0);
        }
        Files.write(path, baos.toByteArray());
    }

    private static void writeSpongeV3(Path path) throws Exception {
        var baos = new java.io.ByteArrayOutputStream();
        try (var out = new java.io.DataOutputStream(new java.util.zip.GZIPOutputStream(baos))) {
            out.writeByte(10); out.writeUTF("");
            out.writeByte(10); out.writeUTF("Schematic");
            out.writeByte(3); out.writeUTF("Version"); out.writeInt(3);
            out.writeByte(3); out.writeUTF("DataVersion"); out.writeInt(3955);
            out.writeByte(2); out.writeUTF("Width"); out.writeShort(2);
            out.writeByte(2); out.writeUTF("Height"); out.writeShort(1);
            out.writeByte(2); out.writeUTF("Length"); out.writeShort(1);
            out.writeByte(10); out.writeUTF("Blocks");
            out.writeByte(10); out.writeUTF("Palette");
            out.writeByte(3); out.writeUTF("minecraft:air"); out.writeInt(0);
            out.writeByte(3); out.writeUTF("minecraft:deepslate_bricks"); out.writeInt(1);
            out.writeByte(3); out.writeUTF("minecraft:gold_block"); out.writeInt(2);
            out.writeByte(0);
            byte[] data = new byte[] {1, 2};
            out.writeByte(7); out.writeUTF("Data"); out.writeInt(data.length); out.write(data);
            out.writeByte(0);
            out.writeByte(0);
            out.writeByte(0);
        }
        Files.write(path, baos.toByteArray());
    }

    private static void writeStructureBlock(java.io.DataOutputStream out, int x, int y, int z, int state) throws Exception {
        out.writeByte(9); out.writeUTF("pos"); out.writeByte(3); out.writeInt(3);
        out.writeInt(x); out.writeInt(y); out.writeInt(z);
        out.writeByte(3); out.writeUTF("state"); out.writeInt(state);
        out.writeByte(0);
    }

    private static void requireWhitePixel(BufferedImage image, int x, int y, String label) {
        require((image.getRGB(x, y) & 0xffffffffL) == 0xffffffffL, label + " bitmap stroke is missing");
    }

    private static Litematic.BlockState state(String name, Map<String, String> properties) {
        return new Litematic.BlockState(name, properties);
    }

    private static Litematic.BlockEntity blockEntity(String id, Map<String, Object> data) {
        return new Litematic.BlockEntity(0, 0, 0, id, data);
    }

    private static BufferedImage firstTexture(BakedModel model) {
        return model.quads().stream().findFirst().map(Quad::texture).orElseThrow();
    }

    private static int imageHash(BufferedImage image) {
        int hash = 1;
        for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
            hash = 31 * hash + image.getRGB(x, y);
        }
        return hash;
    }

    private static int opaquePixels(BufferedImage image) {
        int count = 0;
        for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
            if ((image.getRGB(x, y) >>> 24) != 0) count++;
        }
        return count;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
