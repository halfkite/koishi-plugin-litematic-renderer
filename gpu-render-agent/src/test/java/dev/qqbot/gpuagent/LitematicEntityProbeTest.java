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
        assertFalse(result.hasModdedBlocks());
    }

    @Test
    void detectsVanillaStructureEntitiesAndKeepsCreateModdedBlueprintsOnStandalone() throws IOException {
        byte[] vanilla = buildStructureNbt(List.of("minecraft:stone"), List.of("minecraft:armor_stand"), List.of("minecraft:chest"));
        LitematicEntityProbe.Result vanillaProbe = LitematicEntityProbe.inspect(vanilla);
        assertFalse(vanillaProbe.hasModdedBlocks());
        assertEquals(1, vanillaProbe.entityCount());
        assertEquals(1, vanillaProbe.visualBlockEntityCount());
        assertTrue(vanillaProbe.needsClientEngine());

        byte[] create = buildStructureNbt(List.of("create:andesite_casing", "create:shaft"), List.of("create:super_glue"), List.of("create:copycat"));
        LitematicEntityProbe.Result createProbe = LitematicEntityProbe.inspect(create);
        assertTrue(createProbe.hasModdedBlocks());
        assertFalse(createProbe.needsClientEngine());
    }

    @Test
    void inspectsSpongeSchemEntitiesAndModdedPalettes() throws IOException {
        byte[] vanillaSchem = buildSpongeSchem("minecraft:stone", "minecraft:armor_stand", "minecraft:white_banner");
        LitematicEntityProbe.Result vanilla = LitematicEntityProbe.inspect(vanillaSchem);
        assertFalse(vanilla.hasModdedBlocks());
        assertEquals(1, vanilla.entityCount());
        assertEquals(1, vanilla.visualBlockEntityCount());
        assertTrue(vanilla.needsClientEngine());

        byte[] moddedSchem = buildSpongeSchem("create:shaft[axis=y]", "minecraft:armor_stand", "minecraft:white_banner");
        LitematicEntityProbe.Result modded = LitematicEntityProbe.inspect(moddedSchem);
        assertTrue(modded.hasModdedBlocks());
        assertFalse(modded.needsClientEngine());
    }

    private static byte[] buildSpongeSchem(String blockKey, String entityId, String beId) throws IOException {
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(raw); DataOutputStream out = new DataOutputStream(gzip)) {
            out.writeByte(10); out.writeUTF("Schematic");
            out.writeByte(10); out.writeUTF("Palette");
            out.writeByte(3); out.writeUTF(blockKey); out.writeInt(0);
            out.writeByte(0);
            out.writeByte(9); out.writeUTF("BlockEntities"); out.writeByte(10); out.writeInt(1);
            out.writeByte(8); out.writeUTF("Id"); out.writeUTF(beId); out.writeByte(0);
            out.writeByte(9); out.writeUTF("Entities"); out.writeByte(10); out.writeInt(1);
            out.writeByte(8); out.writeUTF("Id"); out.writeUTF(entityId); out.writeByte(0);
            out.writeByte(0);
        }
        return raw.toByteArray();
    }

    private static byte[] buildStructureNbt(List<String> paletteNames, List<String> entityIds, List<String> beIds) throws IOException {
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(raw); DataOutputStream out = new DataOutputStream(gzip)) {
            out.writeByte(10); out.writeUTF("");
            out.writeByte(9); out.writeUTF("palette"); out.writeByte(10); out.writeInt(paletteNames.size());
            for (String name : paletteNames) {
                out.writeByte(8); out.writeUTF("Name"); out.writeUTF(name); out.writeByte(0);
            }
            out.writeByte(9); out.writeUTF("blocks"); out.writeByte(10); out.writeInt(beIds.size());
            for (String beId : beIds) {
                out.writeByte(3); out.writeUTF("state"); out.writeInt(0);
                out.writeByte(10); out.writeUTF("nbt");
                out.writeByte(8); out.writeUTF("id"); out.writeUTF(beId); out.writeByte(0);
                out.writeByte(0);
            }
            out.writeByte(9); out.writeUTF("entities"); out.writeByte(10); out.writeInt(entityIds.size());
            for (String entityId : entityIds) {
                out.writeByte(10); out.writeUTF("nbt");
                out.writeByte(8); out.writeUTF("id"); out.writeUTF(entityId); out.writeByte(0);
                out.writeByte(0);
            }
            out.writeByte(0);
        }
        return raw.toByteArray();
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
