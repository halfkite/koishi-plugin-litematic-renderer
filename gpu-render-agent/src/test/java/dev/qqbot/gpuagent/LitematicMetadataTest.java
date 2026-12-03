package dev.qqbot.gpuagent;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class LitematicMetadataTest {
    @Test
    void readsGzipMetadataAndFormatsProjectionInformation() throws Exception {
        byte[] data = sample("半筝", 75, 105, 3, 5, 7);
        LitematicMetadata.Values values = LitematicMetadata.parse(data);

        assertEquals("半筝", values.author());
        assertEquals(75L, values.totalBlocks());
        assertEquals(105L, values.totalVolume());
        assertArrayEquals(new int[] {3, 5, 7}, values.size());
        assertEquals(7L, values.litematicVersion());
        assertEquals(3953L, values.minecraftDataVersion());
        assertEquals("1.21", values.minecraftVersion());
        assertEquals("2024-11-06 22:19:46", values.createdAt());

        AgentConfig config = new AgentConfig();
        String text = LitematicMetadata.format(data, "铁合块.litematic", config);
        assertEquals("投影名称：铁合块\n保存者游戏 ID：半筝\n创建时间：2024-11-06 22:19:46\n"
                        + "方块数体积：75/105\n尺寸：3 × 5 × 7\nLitematic 版本：7\n游戏版本：1.21（数据版本：3953）", text);
    }

    @Test
    void eachMetadataFieldCanBeHiddenWithoutAffectingTheOthers() throws Exception {
        AgentConfig config = new AgentConfig();
        config.showMetadataAuthor = false;
        config.showMetadataSize = false;
        String text = LitematicMetadata.format(sample("作者", 1, 2, 3, 4, 5), "demo.litematic", config);
        assertTrue(text.contains("投影名称：demo"));
        assertFalse(text.contains("保存者游戏 ID"));
        assertFalse(text.contains("尺寸"));
        assertTrue(text.contains("方块数体积：1/2"));
        assertTrue(text.contains("游戏版本：1.21（数据版本：3953）"));
    }

    @Test
    void compactFormatUsesTheFourLineProjectionSummary() throws Exception {
        AgentConfig config = new AgentConfig();
        config.metadataFormat = "compact";
        String text = LitematicMetadata.format(sample("half_kite", 72, 210, 7, 6, 5), "门2.litematic", config);
        assertEquals("门2\n[half_kite]于2024-11-06 22:19:46 保存\n方块数72-体积210-尺寸7×6×5\n投影版本7-游戏版本1.21-数据版本3953", text);
    }

    @Test
    void parsesVanillaAndCreateStructureNbtIncludingPalettesAndBlocksFirstOrder() throws Exception {
        byte[] vanillaMultiPalette = structureNbt(false, true, false, true);
        LitematicMetadata.Values vanillaMeta = LitematicMetadata.parse(vanillaMultiPalette);
        assertEquals(ProjectionFormats.Format.VANILLA_STRUCTURE, vanillaMeta.format());
        assertEquals("BuilderA", vanillaMeta.author());
        assertEquals(2L, vanillaMeta.totalBlocks());
        assertEquals(12L, vanillaMeta.totalVolume());
        assertArrayEquals(new int[] {2, 2, 3}, vanillaMeta.size());
        assertEquals(3955L, vanillaMeta.minecraftDataVersion());
        assertEquals("1.21.1", vanillaMeta.minecraftVersion());

        AgentConfig config = new AgentConfig();
        String full = LitematicMetadata.format(vanillaMultiPalette, "塔楼.nbt", config);
        assertTrue(full.contains("投影名称：塔楼"));
        assertTrue(full.contains("结构格式：原版结构 (.nbt)"));
        assertTrue(full.contains("游戏版本：1.21.1（数据版本：3955）"));

        byte[] createBlueprint = structureNbt(true, false, true, false);
        LitematicMetadata.Values createMeta = LitematicMetadata.parse(createBlueprint);
        assertEquals(ProjectionFormats.Format.CREATE_BLUEPRINT, createMeta.format());
        assertEquals(2L, createMeta.totalBlocks());

        config.metadataFormat = "compact";
        String compact = LitematicMetadata.format(createBlueprint, "自动农场.nbt", config);
        assertTrue(compact.startsWith("自动农场\n"));
        assertTrue(compact.contains("机械动力蓝图(.nbt)-游戏版本1.21.1-数据版本3955"));
    }

    @Test
    void parsesSpongeV2AndV3SchemMetadata() throws Exception {
        byte[] v2 = spongeSchem(false);
        LitematicMetadata.Values v2Meta = LitematicMetadata.parse(v2);
        assertEquals(ProjectionFormats.Format.SPONGE_SCHEMATIC, v2Meta.format());
        assertNull(v2Meta.litematicVersion());
        assertEquals("WEBuilder", v2Meta.author());
        assertEquals(3L, v2Meta.totalBlocks());
        assertEquals(4L, v2Meta.totalVolume());
        assertArrayEquals(new int[] {2, 2, 1}, v2Meta.size());
        assertEquals(3105L, v2Meta.minecraftDataVersion());
        assertEquals("1.19", v2Meta.minecraftVersion());

        AgentConfig config = new AgentConfig();
        String formatted = LitematicMetadata.format(v2, "icecastle.schem", config);
        assertTrue(formatted.contains("投影名称：icecastle"));
        assertTrue(formatted.contains("结构格式：WorldEdit 蓝图 (.schem)"));
        assertTrue(formatted.contains("游戏版本：1.19（数据版本：3105）"));

        byte[] v3 = spongeSchem(true);
        LitematicMetadata.Values v3Meta = LitematicMetadata.parse(v3);
        assertEquals(ProjectionFormats.Format.SPONGE_SCHEMATIC, v3Meta.format());
        assertNull(v3Meta.litematicVersion());
        assertEquals(3L, v3Meta.totalBlocks());
        assertEquals(4L, v3Meta.totalVolume());
        assertEquals(3955L, v3Meta.minecraftDataVersion());
    }

    private static byte[] spongeSchem(boolean v3) throws IOException {
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(raw); DataOutputStream out = new DataOutputStream(gzip)) {
            out.writeByte(10); writeString(out, v3 ? "" : "Schematic");
            if (v3) {
                out.writeByte(10); writeString(out, "Schematic");
            }
            tagInt(out, "Version", v3 ? 3 : 2);
            tagInt(out, "DataVersion", v3 ? 3955 : 3105);
            out.writeByte(2); writeString(out, "Width"); out.writeShort(2);
            out.writeByte(2); writeString(out, "Height"); out.writeShort(2);
            out.writeByte(2); writeString(out, "Length"); out.writeShort(1);
            out.writeByte(10); writeString(out, "Metadata");
            tagString(out, "Author", "WEBuilder");
            tagLong(out, "Date", 1730902786000L);
            out.writeByte(0);
            if (v3) {
                out.writeByte(10); writeString(out, "Blocks");
            }
            out.writeByte(10); writeString(out, "Palette");
            tagInt(out, "minecraft:air", 0);
            tagInt(out, "minecraft:smooth_stone", 1);
            tagInt(out, "minecraft:oak_stairs[facing=north,waterlogged=true]", 2);
            out.writeByte(0);
            byte[] blockData = new byte[] {1, 2, 1, 0};
            out.writeByte(7); writeString(out, v3 ? "Data" : "BlockData");
            out.writeInt(blockData.length); out.write(blockData);
            if (v3) out.writeByte(0); // end Blocks
            if (v3) out.writeByte(0); // end Schematic
            out.writeByte(0);
        }
        return raw.toByteArray();
    }

    private static byte[] structureNbt(boolean gzip, boolean multiPalette, boolean createMod, boolean blocksBeforePalette) throws IOException {
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        try (DataOutputStream output = new DataOutputStream(gzip ? new GZIPOutputStream(raw) : raw)) {
            output.writeByte(10); writeString(output, "");
            tagInt(output, "DataVersion", 3955);
            tagString(output, "author", "BuilderA");
            output.writeByte(9); writeString(output, "size"); output.writeByte(3); output.writeInt(3);
            output.writeInt(2); output.writeInt(2); output.writeInt(3);

            Runnable writeBlocks = () -> {
                try {
                    output.writeByte(9); writeString(output, "blocks"); output.writeByte(10); output.writeInt(3);
                    output.writeByte(9); writeString(output, "pos"); output.writeByte(3); output.writeInt(3);
                    output.writeInt(0); output.writeInt(0); output.writeInt(0);
                    tagInt(output, "state", 1); output.writeByte(0);
                    output.writeByte(9); writeString(output, "pos"); output.writeByte(3); output.writeInt(3);
                    output.writeInt(1); output.writeInt(0); output.writeInt(0);
                    tagInt(output, "state", 2); output.writeByte(0);
                    output.writeByte(9); writeString(output, "pos"); output.writeByte(3); output.writeInt(3);
                    output.writeInt(1); output.writeInt(1); output.writeInt(0);
                    tagInt(output, "state", 0); output.writeByte(0);
                } catch (IOException e) { throw new RuntimeException(e); }
            };
            Runnable writePalette = () -> {
                try {
                    if (multiPalette) {
                        output.writeByte(9); writeString(output, "palettes"); output.writeByte(9); output.writeInt(1);
                        output.writeByte(10); output.writeInt(3);
                    } else {
                        output.writeByte(9); writeString(output, "palette"); output.writeByte(10); output.writeInt(3);
                    }
                    tagString(output, "Name", "minecraft:structure_void"); output.writeByte(0);
                    tagString(output, "Name", createMod ? "create:andesite_casing" : "minecraft:stone"); output.writeByte(0);
                    tagString(output, "Name", createMod ? "create:shaft" : "minecraft:oak_planks"); output.writeByte(0);
                } catch (IOException e) { throw new RuntimeException(e); }
            };
            if (blocksBeforePalette) {
                writeBlocks.run();
                writePalette.run();
            } else {
                writePalette.run();
                writeBlocks.run();
            }
            output.writeByte(0);
        }
        return raw.toByteArray();
    }

    private static byte[] sample(String author, int blocks, int volume, int x, int y, int z) throws IOException {
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(compressed);
             DataOutputStream output = new DataOutputStream(gzip)) {
            output.writeByte(10); writeString(output, "");
            tagInt(output, "Version", 7);
            tagInt(output, "MinecraftDataVersion", 3953);
            output.writeByte(10); writeString(output, "Metadata");
            tagString(output, "Author", author);
            tagLong(output, "TimeCreated", 1730902786L);
            tagLong(output, "TotalBlocks", blocks);
            tagLong(output, "TotalVolume", volume);
            output.writeByte(10); writeString(output, "EnclosingSize");
            tagInt(output, "x", x); tagInt(output, "y", y); tagInt(output, "z", z); output.writeByte(0);
            output.writeByte(0);
            output.writeByte(0);
        }
        return compressed.toByteArray();
    }

    private static void tagString(DataOutputStream output, String name, String value) throws IOException {
        output.writeByte(8); writeString(output, name); writeString(output, value);
    }

    private static void tagInt(DataOutputStream output, String name, int value) throws IOException {
        output.writeByte(3); writeString(output, name); output.writeInt(value);
    }

    private static void tagLong(DataOutputStream output, String name, long value) throws IOException {
        output.writeByte(4); writeString(output, name); output.writeLong(value);
    }

    private static void writeString(DataOutputStream output, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        output.writeShort(bytes.length); output.write(bytes);
    }
}
