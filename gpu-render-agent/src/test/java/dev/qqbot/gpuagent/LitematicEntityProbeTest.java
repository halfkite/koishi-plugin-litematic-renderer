package dev.qqbot.gpuagent;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class LitematicEntityProbeTest {
    @Test
    void detectsBlockOnlySchematicWithoutClientEngine() throws IOException {
        byte[] data = buildLitematic(List.of(), List.of("minecraft:furnace", "minecraft:hopper"));
        LitematicEntityProbe.Result result = LitematicEntityProbe.inspect(data);
        assertEquals(0, result.entityCount());
        assertEquals(0, result.visualBlockEntityCount());
        assertFalse(result.needsClientEngine());
    }

    @Test
    void detectsEntitiesAndRequiresClientEngine() throws IOException {
        byte[] data = buildLitematic(List.of("minecraft:item_frame", "minecraft:armor_stand"), List.of());
        LitematicEntityProbe.Result result = LitematicEntityProbe.inspect(data);
        assertEquals(2, result.entityCount());
        assertEquals(0, result.visualBlockEntityCount());
        assertTrue(result.needsClientEngine());
    }

    @Test
    void detectsVisualBlockEntitiesSuchAsChestsAndBanners() throws IOException {
        byte[] data = buildLitematic(List.of(), List.of("minecraft:oak_wall_sign", "minecraft:white_banner", "minecraft:hopper"));
        LitematicEntityProbe.Result result = LitematicEntityProbe.inspect(data);
        assertEquals(0, result.entityCount());
        assertEquals(2, result.visualBlockEntityCount());
        assertTrue(result.needsClientEngine());
    }

    private static byte[] buildLitematic(List<String> entityIds, List<String> tileEntityIds) throws IOException {
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(raw); DataOutputStream out = new DataOutputStream(gzip)) {
            out.writeByte(10);
            out.writeUTF("");

            out.writeByte(10);
            out.writeUTF("Regions");

            out.writeByte(10);
            out.writeUTF("Main");

            out.writeByte(12);
            out.writeUTF("BlockStates");
            out.writeInt(2);
            out.writeLong(0L);
            out.writeLong(1L);

            out.writeByte(9);
            out.writeUTF("Entities");
            out.writeByte(entityIds.isEmpty() ? 0 : 10);
            out.writeInt(entityIds.size());
            for (String entityId : entityIds) {
                out.writeByte(8);
                out.writeUTF("id");
                out.writeUTF(entityId);
                out.writeByte(0);
            }

            out.writeByte(9);
            out.writeUTF("TileEntities");
            out.writeByte(tileEntityIds.isEmpty() ? 0 : 10);
            out.writeInt(tileEntityIds.size());
            for (String tileId : tileEntityIds) {
                out.writeByte(8);
                out.writeUTF("id");
                out.writeUTF(tileId);
                out.writeByte(0);
            }

            out.writeByte(0);
            out.writeByte(0);
            out.writeByte(0);
        }
        return raw.toByteArray();
    }
}
