package dev.qqbot.gpuagent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class LitematicVersionConverterTest {
    @Test
    void convertsBetweenV7AndV6WithoutMinecraftClient(@TempDir Path dir) throws Exception {
        Path v7File = dir.resolve("test-v7.litematic");
        writeMinimalLitematic(v7File, 7, 5023);

        Path v6File = dir.resolve("test-v6.litematic");
        LitematicVersionConverter.convert(v7File, 6, v6File);
        assertTrue(Files.isRegularFile(v6File));
        LitematicMetadata.Values v6Meta = LitematicMetadata.parse(v6File);
        assertEquals(6L, v6Meta.litematicVersion());
        assertEquals(3700L, v6Meta.minecraftDataVersion());
        assertNotNull(v6Meta.size());

        Path backToV7 = dir.resolve("test-v7-again.litematic");
        LitematicVersionConverter.convert(v6File, 7, backToV7);
        LitematicMetadata.Values v7Meta = LitematicMetadata.parse(backToV7);
        assertEquals(7L, v7Meta.litematicVersion());
        assertEquals(3955L, v7Meta.minecraftDataVersion());
    }

    @Test
    void convertsVanillaStructureNbtToLitematicV6AndV7(@TempDir Path dir) throws Exception {
        Path nbtFile = dir.resolve("house.nbt");
        writeMinimalStructureNbt(nbtFile);
        assertTrue(LitematicVersionConverter.isStructureNbt(nbtFile));

        Path v6Out = dir.resolve("house-v6.litematic");
        LitematicVersionConverter.convert(nbtFile, 6, v6Out);
        assertFalse(LitematicVersionConverter.isStructureNbt(v6Out));
        LitematicMetadata.Values v6Meta = LitematicMetadata.parse(v6Out);
        assertEquals(ProjectionFormats.Format.LITEMATIC, v6Meta.format());
        assertEquals(6L, v6Meta.litematicVersion());
        assertEquals(2L, v6Meta.totalBlocks());
        assertArrayEquals(new int[] {2, 2, 2}, v6Meta.size());

        LitematicMaterials.Report report = LitematicMaterials.analyze(v6Out);
        assertEquals(2, report.blocks().size());
        assertEquals(1, report.containerItems().size());
        assertEquals("minecraft:diamond", report.containerItems().getFirst().id());

        Path v7Out = dir.resolve("house-v7.litematic");
        LitematicVersionConverter.convert(nbtFile, 7, v7Out);
        LitematicMetadata.Values v7Meta = LitematicMetadata.parse(v7Out);
        assertEquals(7L, v7Meta.litematicVersion());
        assertEquals(5023L, v7Meta.minecraftDataVersion());
    }

    @Test
    void convertsSpongeV2AndV3SchemToLitematicV6AndV7(@TempDir Path dir) throws Exception {
        Path v2Schem = dir.resolve("castle.schem");
        writeMinimalSpongeSchem(v2Schem, false);
        assertTrue(LitematicVersionConverter.isStructureNbt(v2Schem));

        Path v6Out = dir.resolve("castle-v6.litematic");
        LitematicVersionConverter.convert(v2Schem, 6, v6Out);
        LitematicMetadata.Values v6Meta = LitematicMetadata.parse(v6Out);
        assertEquals(ProjectionFormats.Format.LITEMATIC, v6Meta.format());
        assertEquals(6L, v6Meta.litematicVersion());
        assertEquals(2L, v6Meta.totalBlocks());
        assertArrayEquals(new int[] {2, 1, 2}, v6Meta.size());
        LitematicMaterials.Report report = LitematicMaterials.analyze(v6Out);
        assertEquals(2, report.blocks().size());
        assertEquals(1, report.containerItems().size());
        assertEquals("minecraft:gold_ingot", report.containerItems().getFirst().id());

        Path v3Schem = dir.resolve("castle-v3.schem");
        writeMinimalSpongeSchem(v3Schem, true);
        assertTrue(LitematicVersionConverter.isStructureNbt(v3Schem));
        Path v7Out = dir.resolve("castle-v7.litematic");
        LitematicVersionConverter.convert(v3Schem, 7, v7Out);
        LitematicMetadata.Values v7Meta = LitematicMetadata.parse(v7Out);
        assertEquals(7L, v7Meta.litematicVersion());
        assertEquals(2L, v7Meta.totalBlocks());
    }

    private static void writeMinimalSpongeSchem(Path target, boolean v3) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(baos))) {
            out.writeByte(10); out.writeUTF(v3 ? "" : "Schematic");
            if (v3) { out.writeByte(10); out.writeUTF("Schematic"); }
            out.writeByte(3); out.writeUTF("Version"); out.writeInt(v3 ? 3 : 2);
            out.writeByte(3); out.writeUTF("DataVersion"); out.writeInt(5023);
            out.writeByte(2); out.writeUTF("Width"); out.writeShort(2);
            out.writeByte(2); out.writeUTF("Height"); out.writeShort(1);
            out.writeByte(2); out.writeUTF("Length"); out.writeShort(2);
            if (v3) { out.writeByte(10); out.writeUTF("Blocks"); }
            out.writeByte(10); out.writeUTF("Palette");
            out.writeByte(3); out.writeUTF("minecraft:air"); out.writeInt(0);
            out.writeByte(3); out.writeUTF("minecraft:smooth_stone"); out.writeInt(1);
            out.writeByte(3); out.writeUTF("minecraft:chest[facing=north]"); out.writeInt(2);
            out.writeByte(0);
            byte[] data = new byte[] {1, 0, 2, 0};
            out.writeByte(7); out.writeUTF(v3 ? "Data" : "BlockData");
            out.writeInt(data.length); out.write(data);
            out.writeByte(9); out.writeUTF("BlockEntities"); out.writeByte(10); out.writeInt(1);
            out.writeByte(8); out.writeUTF("Id"); out.writeUTF("minecraft:chest");
            out.writeByte(11); out.writeUTF("Pos"); out.writeInt(3); out.writeInt(0); out.writeInt(0); out.writeInt(1);
            if (v3) { out.writeByte(10); out.writeUTF("Data"); }
            out.writeByte(9); out.writeUTF("Items"); out.writeByte(10); out.writeInt(1);
            out.writeByte(8); out.writeUTF("id"); out.writeUTF("minecraft:gold_ingot");
            out.writeByte(1); out.writeUTF("Count"); out.writeByte(5);
            out.writeByte(0);
            if (v3) out.writeByte(0);
            out.writeByte(0);
            if (v3) out.writeByte(0); // end Blocks
            if (v3) out.writeByte(0); // end Schematic
            out.writeByte(0);
        }
        Files.write(target, baos.toByteArray());
    }

    private static void writeMinimalStructureNbt(Path target) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(baos))) {
            out.writeByte(10); out.writeUTF("");
            out.writeByte(3); out.writeUTF("DataVersion"); out.writeInt(5023);
            out.writeByte(8); out.writeUTF("author"); out.writeUTF("Builder");
            out.writeByte(9); out.writeUTF("size"); out.writeByte(3); out.writeInt(3);
            out.writeInt(2); out.writeInt(2); out.writeInt(2);
            out.writeByte(9); out.writeUTF("palette"); out.writeByte(10); out.writeInt(3);
            out.writeByte(8); out.writeUTF("Name"); out.writeUTF("minecraft:structure_void"); out.writeByte(0);
            out.writeByte(8); out.writeUTF("Name"); out.writeUTF("minecraft:stone"); out.writeByte(0);
            out.writeByte(8); out.writeUTF("Name"); out.writeUTF("minecraft:chest"); out.writeByte(0);
            out.writeByte(9); out.writeUTF("blocks"); out.writeByte(10); out.writeInt(3);
            out.writeByte(9); out.writeUTF("pos"); out.writeByte(3); out.writeInt(3);
            out.writeInt(0); out.writeInt(0); out.writeInt(0);
            out.writeByte(3); out.writeUTF("state"); out.writeInt(1); out.writeByte(0);
            out.writeByte(9); out.writeUTF("pos"); out.writeByte(3); out.writeInt(3);
            out.writeInt(1); out.writeInt(0); out.writeInt(1);
            out.writeByte(3); out.writeUTF("state"); out.writeInt(2);
            out.writeByte(10); out.writeUTF("nbt");
            out.writeByte(8); out.writeUTF("id"); out.writeUTF("minecraft:chest");
            out.writeByte(9); out.writeUTF("Items"); out.writeByte(10); out.writeInt(1);
            out.writeByte(8); out.writeUTF("id"); out.writeUTF("minecraft:diamond");
            out.writeByte(1); out.writeUTF("Count"); out.writeByte(3);
            out.writeByte(0);
            out.writeByte(0); out.writeByte(0);
            out.writeByte(9); out.writeUTF("pos"); out.writeByte(3); out.writeInt(3);
            out.writeInt(1); out.writeInt(1); out.writeInt(1);
            out.writeByte(3); out.writeUTF("state"); out.writeInt(0); out.writeByte(0);
            out.writeByte(9); out.writeUTF("entities"); out.writeByte(10); out.writeInt(1);
            out.writeByte(9); out.writeUTF("pos"); out.writeByte(6); out.writeInt(3);
            out.writeDouble(0.5); out.writeDouble(1.0); out.writeDouble(0.5);
            out.writeByte(10); out.writeUTF("nbt");
            out.writeByte(8); out.writeUTF("id"); out.writeUTF("minecraft:armor_stand"); out.writeByte(0);
            out.writeByte(0);
            out.writeByte(0);
        }
        Files.write(target, baos.toByteArray());
    }

    private static void writeMinimalLitematic(Path target, int version, int dataVersion) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(baos))) {
            out.writeByte(10); out.writeUTF("");
            out.writeByte(3); out.writeUTF("Version"); out.writeInt(version);
            out.writeByte(3); out.writeUTF("SubVersion"); out.writeInt(1);
            out.writeByte(3); out.writeUTF("MinecraftDataVersion"); out.writeInt(dataVersion);
            out.writeByte(10); out.writeUTF("Metadata");
            out.writeByte(8); out.writeUTF("Author"); out.writeUTF("Tester");
            out.writeByte(10); out.writeUTF("EnclosingSize");
            out.writeByte(3); out.writeUTF("x"); out.writeInt(2);
            out.writeByte(3); out.writeUTF("y"); out.writeInt(1);
            out.writeByte(3); out.writeUTF("z"); out.writeInt(2);
            out.writeByte(0);
            out.writeByte(0);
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
            out.writeByte(8); out.writeUTF("Name"); out.writeUTF("minecraft:stone"); out.writeByte(0);
            out.writeByte(12); out.writeUTF("BlockStates"); out.writeInt(1);
            out.writeLong(0b01_01_01_01L);
            out.writeByte(0);
            out.writeByte(0);
            out.writeByte(0);
        }
        Files.write(target, baos.toByteArray());
    }
}
