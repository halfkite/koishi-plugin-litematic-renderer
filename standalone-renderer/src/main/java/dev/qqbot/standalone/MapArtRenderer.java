package dev.qqbot.standalone;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Renders top-down Minecraft map-art PNGs directly from .litematic block palettes and textures
 * without requiring a running Minecraft client.
 */
public final class MapArtRenderer {
    public record MapArtResult(int width, int height) {}

    private static final int MAP_COLOR_NONE = -1;
    private static final Map<String, Integer> COLOR_BY_PATH = buildColorMap();
    private static final Map<String, Integer> DYE_RGB = Map.ofEntries(
            Map.entry("white", 0xFFFFFF),
            Map.entry("orange", 0xD87F33),
            Map.entry("magenta", 0xB24CD8),
            Map.entry("light_blue", 0x6699D8),
            Map.entry("yellow", 0xE5E533),
            Map.entry("lime", 0x7FCC19),
            Map.entry("pink", 0xF27FA5),
            Map.entry("gray", 0x4C4C4C),
            Map.entry("light_gray", 0x999999),
            Map.entry("silver", 0x999999),
            Map.entry("cyan", 0x4C7F99),
            Map.entry("purple", 0x7F3FB2),
            Map.entry("blue", 0x334CB2),
            Map.entry("brown", 0x664C33),
            Map.entry("green", 0x667F33),
            Map.entry("red", 0x993333),
            Map.entry("black", 0x191919)
    );
    private static final Map<String, Integer> TERRACOTTA_RGB = Map.ofEntries(
            Map.entry("white", 0xD1B1A1),
            Map.entry("orange", 0x9F5224),
            Map.entry("magenta", 0x95576C),
            Map.entry("light_blue", 0x706C8A),
            Map.entry("yellow", 0xBA8524),
            Map.entry("lime", 0x677535),
            Map.entry("pink", 0xA04D4E),
            Map.entry("gray", 0x392923),
            Map.entry("light_gray", 0x876B62),
            Map.entry("cyan", 0x575C5C),
            Map.entry("purple", 0x7A4958),
            Map.entry("blue", 0x4C3E5C),
            Map.entry("brown", 0x4C3223),
            Map.entry("green", 0x4C522A),
            Map.entry("red", 0x8E3C2E),
            Map.entry("black", 0x251610)
    );

    private MapArtRenderer() {}

    public static MapArtResult renderMapArt(Path schematicPath, Path baseResourcePack, List<Path> customPacks,
                                            Path outputPath) throws IOException {
        RenderCancellation.check();
        Litematic schematic = Litematic.read(schematicPath);
        Litematic.Bounds bounds = schematic.bounds();
        int width = bounds.maxX() - bounds.minX() + 1;
        int height = bounds.maxZ() - bounds.minZ() + 1;
        long pixels = (long) width * height;
        if (width <= 0 || height <= 0 || width > 4096 || height > 4096 || pixels > 4_194_304L) {
            throw new IOException("Map art exceeds the 4096-block side or 4M-pixel limit");
        }

        ResourcePackCache.Bundle bundle = baseResourcePack != null ? ResourcePackCache.get(baseResourcePack, customPacks) : null;
        int[] colors = new int[(int) pixels];
        int[] highest = new int[(int) pixels];
        Arrays.fill(highest, Integer.MIN_VALUE);

        List<Litematic.Block> blocks = schematic.blocks();
        for (int i = 0; i < blocks.size(); i++) {
            if ((i & 4095) == 0) RenderCancellation.check();
            Litematic.Block block = blocks.get(i);
            int idx = (block.z() - bounds.minZ()) * width + (block.x() - bounds.minX());
            if (idx < 0 || idx >= colors.length || block.y() <= highest[idx]) continue;
            int mapRgb = mapColorRgb(block.state(), bundle);
            if (mapRgb == MAP_COLOR_NONE) continue;
            colors[idx] = mapRgb;
            highest[idx] = block.y();
        }

        int scale = Math.max(1, Math.min(128, 1024 / Math.max(width, height)));
        BufferedImage pixelsImage = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        int[] raw = new int[(int) pixels];
        for (int i = 0; i < raw.length; i++) {
            if (highest[i] == Integer.MIN_VALUE) continue;
            raw[i] = applyNormalBrightness(colors[i]);
        }
        pixelsImage.setRGB(0, 0, width, height, raw, 0, width);

        int imageWidth = width * scale;
        int imageHeight = height * scale;
        BufferedImage image = new BufferedImage(imageWidth, imageHeight, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
            graphics.drawImage(pixelsImage, 0, 0, imageWidth, imageHeight, null);
        } finally {
            graphics.dispose();
            pixelsImage.flush();
        }
        try {
            Path normalized = outputPath.toAbsolutePath().normalize();
            if (normalized.getParent() != null) Files.createDirectories(normalized.getParent());
            if (!ImageIO.write(image, "PNG", normalized.toFile())) {
                throw new IOException("Unable to encode map art PNG");
            }
        } finally {
            image.flush();
        }
        return new MapArtResult(imageWidth, imageHeight);
    }

    /** Applies Minecraft MapColor.Brightness.NORMAL (220 / 255). */
    private static int applyNormalBrightness(int rgb) {
        int r = ((rgb >>> 16) & 0xFF) * 220 / 255;
        int g = ((rgb >>> 8) & 0xFF) * 220 / 255;
        int b = (rgb & 0xFF) * 220 / 255;
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    static int mapColorRgb(Litematic.BlockState state, ResourcePackCache.Bundle bundle) {
        if (state == null) return MAP_COLOR_NONE;
        String name = state.name();
        int sep = name.indexOf(':');
        String path = (sep < 0 ? name : name.substring(sep + 1)).toLowerCase(Locale.ROOT);
        if (isInvisibleToMap(path)) return MAP_COLOR_NONE;

        Integer exact = COLOR_BY_PATH.get(path);
        if (exact != null) return exact;

        for (Map.Entry<String, Integer> entry : TERRACOTTA_RGB.entrySet()) {
            String color = entry.getKey();
            if (path.equals(color + "_terracotta")) return entry.getValue();
        }
        for (Map.Entry<String, Integer> entry : DYE_RGB.entrySet()) {
            String color = entry.getKey();
            if (path.startsWith(color + "_") && !path.contains("glass_pane")) {
                return entry.getValue();
            }
        }

        // Pattern matching for wood/stone/copper/leaves families
        if (path.contains("leaves") || path.equals("vine") || path.equals("fern") || path.equals("short_grass")
                || path.equals("tall_grass") || path.equals("sugar_cane") || path.equals("lily_pad")
                || path.equals("cactus") || path.equals("bamboo")) return 0x007C00;
        if (path.contains("deepslate") || path.contains("tuff")) return 0x646464;
        if (path.contains("blackstone") || path.contains("basalt") || path.contains("obsidian")
                || path.contains("netherite") || path.contains("coal_block")) return 0x191919;
        if (path.contains("quartz") || path.contains("diorite") || path.contains("calcite")
                || path.contains("snow") || path.contains("bone_block")) return 0xFFFCF5;
        if (path.contains("red_sandstone") || path.contains("acacia_")) return 0xD87F33;
        if (path.contains("sandstone") || path.contains("birch_") || path.contains("end_stone")
                || path.equals("sand") || path.equals("suspicious_sand")) return 0xF7E9A3;
        if (path.contains("granite") || path.contains("terracotta") || path.contains("jungle_")
                || path.contains("dirt") || path.contains("mud_brick")) return 0x976D4D;
        if (path.contains("spruce_")) return 0x815631;
        if (path.contains("dark_oak_")) return 0x664C33;
        if (path.contains("mangrove_")) return 0x993333;
        if (path.contains("crimson_")) return 0x943F61;
        if (path.contains("warped_")) return 0x3A8E8C;
        if (path.contains("cherry_")) return 0xD1B1A1;
        if (path.contains("pale_oak_") || path.contains("pale_moss")) return 0xA4A8B8;
        if (path.contains("oak_") || path.contains("planks") || path.contains("chest")
                || path.contains("barrel") || path.contains("crafting_table") || path.contains("bookshelf")) return 0x8F7748;
        if (path.contains("brass")) return 0xFAEE4D;
        if (path.contains("zinc") || path.contains("chute") || path.contains("flywheel")) return 0xA7A7A7;
        if (path.contains("belt")) return 0x252525;
        if (path.contains("sail")) return 0xF7E9A3;
        if (path.contains("asurine")) return 0x4A80FF;
        if (path.contains("crimsite")) return 0x993333;
        if (path.contains("limestone")) return 0xF7E9A3;
        if (path.contains("ochrum")) return 0xBA8524;
        if (path.contains("scoria") || path.contains("scorchia")) return 0x392923;
        if (path.contains("veridium")) return 0x167E86;
        if (path.contains("oxidized_copper")) return 0x167E86;
        if (path.contains("weathered_copper")) return 0x3A8E8C;
        if (path.contains("exposed_copper")) return 0x876B62;
        if (path.contains("copper")) return 0xD87F33;
        if (path.contains("prismarine")) return 0x5CDBD5;
        if (path.contains("nether_brick")) return 0x700200;
        if (path.contains("netherrack") || path.contains("crimson_nylium")) return 0x700200;
        if (path.contains("stone") || path.contains("andesite") || path.contains("cobble")
                || path.contains("gravel") || path.contains("furnace") || path.contains("dispenser")
                || path.contains("dropper") || path.contains("observer") || path.contains("piston")
                || path.contains("hopper") || path.contains("anvil")) return 0x707070;
        if (path.contains("iron") || path.contains("cauldron")) return 0xA7A7A7;
        if (path.contains("gold")) return 0xFAEE4D;
        if (path.contains("diamond")) return 0x5CDBD5;
        if (path.contains("emerald")) return 0x00D93A;
        if (path.contains("lapis")) return 0x4A80FF;
        if (path.contains("redstone")) return 0xFF0000;
        if (path.contains("ice")) return 0xA0A0FF;
        if (path.contains("sculk")) return 0x0D1217;

        // Texture fallback: average top face texture RGB from ResourcePacks
        if (bundle != null) {
            Geometry.BakedModel model = bundle.models().resolve(state);
            for (Geometry.Quad q : model.quads()) {
                if (q.cullFace() == Geometry.Direction.UP || q == model.quads().getFirst()) {
                    TextureData data = bundle.resources().textureData(q.texture());
                    return averageOpaqueRgb(data);
                }
            }
        }
        return 0x707070;
    }

    private static int averageOpaqueRgb(TextureData data) {
        long r = 0, g = 0, b = 0, count = 0;
        for (int p : data.argb) {
            if ((p >>> 24) < 128) continue;
            r += (p >>> 16) & 0xFF;
            g += (p >>> 8) & 0xFF;
            b += p & 0xFF;
            count++;
        }
        if (count == 0) return MAP_COLOR_NONE;
        return ((int) (r / count) << 16) | ((int) (g / count) << 8) | (int) (b / count);
    }

    private static boolean isInvisibleToMap(String path) {
        return switch (path) {
            case "air", "cave_air", "void_air", "barrier", "structure_void", "light",
                 "glass", "tinted_glass", "glass_pane", "iron_bars", "chain", "iron_chain",
                 "torch", "wall_torch", "soul_torch", "soul_wall_torch", "redstone_torch",
                 "redstone_wall_torch", "ladder", "redstone_wire", "lever", "tripwire",
                 "tripwire_hook", "string", "flower_pot", "end_rod", "lightning_rod" -> true;
            default -> path.endsWith("_glass_pane") || path.endsWith("_button")
                    || path.startsWith("potted_") || path.contains("skull") || path.contains("head");
        };
    }

    private static Map<String, Integer> buildColorMap() {
        Map<String, Integer> m = new ConcurrentHashMap<>();
        m.put("grass_block", 0x7FB238);
        m.put("slime_block", 0x7FB238);
        m.put("honey_block", 0xD87F33);
        m.put("sand", 0xF7E9A3);
        m.put("gravel", 0x707070);
        m.put("clay", 0xA4A8B8);
        m.put("ice", 0xA0A0FF);
        m.put("packed_ice", 0xA0A0FF);
        m.put("blue_ice", 0xA0A0FF);
        m.put("frosted_ice", 0xA0A0FF);
        m.put("snow", 0xFFFFFF);
        m.put("snow_block", 0xFFFFFF);
        m.put("water", 0x4040FF);
        m.put("bubble_column", 0x4040FF);
        m.put("lava", 0xFF0000);
        m.put("fire", 0xFF0000);
        m.put("bedrock", 0x707070);
        m.put("sponge", 0xE5E533);
        m.put("wet_sponge", 0xE5E533);
        m.put("podzol", 0x815631);
        m.put("mycelium", 0x7F3FB2);
        m.put("dirt", 0x976D4D);
        m.put("coarse_dirt", 0x976D4D);
        m.put("rooted_dirt", 0x976D4D);
        m.put("farmland", 0x976D4D);
        m.put("dirt_path", 0x976D4D);
        m.put("mud", 0x575C5C);
        m.put("packed_mud", 0x976D4D);
        m.put("terracotta", 0xD87F33);
        m.put("bricks", 0x993333);
        m.put("tnt", 0xFF0000);
        m.put("glowstone", 0xF7E9A3);
        m.put("sea_lantern", 0xFFFCF5);
        m.put("shroomlight", 0x993333);
        m.put("soul_sand", 0x664C33);
        m.put("soul_soil", 0x664C33);
        m.put("moss_block", 0x667F33);
        m.put("moss_carpet", 0x667F33);
        m.put("azalea_leaves", 0x007C00);
        m.put("flowering_azalea_leaves", 0x007C00);
        m.put("ochre_froglight", 0xF7E9A3);
        m.put("verdant_froglight", 0x7FA796);
        m.put("pearlescent_froglight", 0xF27FA5);
        m.put("amethyst_block", 0x7F3FB2);
        m.put("budding_amethyst", 0x7F3FB2);
        m.put("purpur_block", 0xB24CD8);
        m.put("purpur_pillar", 0xB24CD8);
        m.put("purpur_slab", 0xB24CD8);
        m.put("purpur_stairs", 0xB24CD8);
        m.put("chorus_flower", 0x7F3FB2);
        m.put("chorus_plant", 0x7F3FB2);
        m.put("end_stone", 0xF7E9A3);
        m.put("end_stone_bricks", 0xF7E9A3);
        m.put("hay_block", 0xE5E533);
        m.put("pumpkin", 0xD87F33);
        m.put("carved_pumpkin", 0xD87F33);
        m.put("jack_o_lantern", 0xD87F33);
        m.put("melon", 0x7FCC19);
        m.put("emerald_block", 0x00D93A);
        m.put("diamond_block", 0x5CDBD5);
        m.put("gold_block", 0xFAEE4D);
        m.put("raw_gold_block", 0xFAEE4D);
        m.put("iron_block", 0xA7A7A7);
        m.put("raw_iron_block", 0xD8AF93);
        m.put("lapis_block", 0x4A80FF);
        m.put("redstone_block", 0xFF0000);
        m.put("beacon", 0x5CDBD5);
        m.put("repeater", 0x999999);
        m.put("comparator", 0x999999);
        return m;
    }
}
