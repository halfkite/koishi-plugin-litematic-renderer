package dev.qqbot.gpuagent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
