package dev.qqbot.standalone;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class Litematic {
    record BlockState(String name, Map<String, String> properties) {
        BlockState {
            properties = Collections.unmodifiableMap(new LinkedHashMap<>(properties));
        }
    }

    record Block(int x, int y, int z, BlockState state) {}

    record BlockEntity(int x, int y, int z, String id, Map<String, Object> data) {
        BlockEntity {
            data = Collections.unmodifiableMap(new LinkedHashMap<>(data));
        }
    }

    record Entity(String id, double x, double y, double z, float yaw, float pitch, Map<String, Object> data) {
        Entity {
            data = Collections.unmodifiableMap(new LinkedHashMap<>(data));
        }
    }

    record Bounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        double centerX() { return (minX + maxX + 1) / 2.0; }
        double centerY() { return (minY + maxY + 1) / 2.0; }
        double centerZ() { return (minZ + maxZ + 1) / 2.0; }
    }

    private final List<Block> blocks;
    private final List<BlockEntity> blockEntities;
    private final List<Entity> entities;
    private final Bounds bounds;

    Litematic(List<Block> blocks, List<BlockEntity> blockEntities, List<Entity> entities, Bounds bounds) {
        this.blocks = List.copyOf(blocks);
        this.blockEntities = List.copyOf(blockEntities);
        this.entities = List.copyOf(entities);
        this.bounds = bounds;
    }

    List<Block> blocks() { return blocks; }
    List<BlockEntity> blockEntities() { return blockEntities; }
    List<Entity> entities() { return entities; }
    Bounds bounds() { return bounds; }

    static Litematic read(Path path) throws IOException {
        Map<String, Object> root = NbtReader.read(path);
        Map<String, Object> regions = compound(root.get("Regions"));
        if (regions != null && !regions.isEmpty()) {
            return readLitematicRegions(regions);
        }
        if (isStructureNbt(root)) {
            return readStructure(root);
        }
        Map<String, Object> sponge = unwrapSpongeSchematic(root);
        if (sponge != null) {
            return readSpongeSchematic(sponge);
        }
        throw new IOException("Schematic NBT has neither Litematic Regions, Vanilla Structure blocks/palette, nor Sponge Schematic Palette/BlockData");
    }

    private static Map<String, Object> unwrapSpongeSchematic(Map<String, Object> root) {
        Map<String, Object> wrapped = compound(root.get("Schematic"));
        Map<String, Object> candidate = wrapped != null ? wrapped : root;
        if (number(candidate.get("Width")) == null || number(candidate.get("Height")) == null
                || number(candidate.get("Length")) == null) {
            return null;
        }
        if (compound(candidate.get("Palette")) != null && candidate.get("BlockData") instanceof byte[]) {
            return candidate;
        }
        Map<String, Object> blocks = compound(candidate.get("Blocks"));
        if (blocks != null && compound(blocks.get("Palette")) != null && blocks.get("Data") instanceof byte[]) {
            return candidate;
        }
        return null;
    }

    private static boolean isStructureNbt(Map<String, Object> root) {
        return list(root.get("blocks")) != null
                && (list(root.get("palette")) != null || list(root.get("palettes")) != null);
    }

    private static Litematic readLitematicRegions(Map<String, Object> regions) throws IOException {

        List<Block> blocks = new ArrayList<>();
        List<BlockEntity> blockEntities = new ArrayList<>();
        List<Entity> entities = new ArrayList<>();
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;

        for (Map.Entry<String, Object> regionEntry : regions.entrySet()) {
            RenderCancellation.check();
            Map<String, Object> region = compound(regionEntry.getValue());
            if (region == null) continue;
            Map<String, Object> position = compound(region.get("Position"));
            Map<String, Object> size = compound(region.get("Size"));
            List<Object> paletteValues = list(region.get("BlockStatePalette"));
            long[] states = region.get("BlockStates") instanceof long[] words ? words : null;
            if (position == null || size == null || paletteValues == null || states == null) continue;

            int px = integer(position.get("x")), py = integer(position.get("y")), pz = integer(position.get("z"));
            int rawX = integer(size.get("x")), rawY = integer(size.get("y")), rawZ = integer(size.get("z"));
            int sx = Math.abs(rawX), sy = Math.abs(rawY), sz = Math.abs(rawZ);
            if (sx == 0 || sy == 0 || sz == 0) continue;
            int ox = rawX < 0 ? px + rawX + 1 : px;
            int oy = rawY < 0 ? py + rawY + 1 : py;
            int oz = rawZ < 0 ? pz + rawZ + 1 : pz;
            if (Boolean.getBoolean("litematic.debugRegions")) {
                System.out.println("Region " + regionEntry.getKey() + ": position=" + px + "," + py + "," + pz
                    + " size=" + rawX + "," + rawY + "," + rawZ + " storageOrigin=" + ox + "," + oy + "," + oz);
            }

            List<Object> tileEntityValues = list(region.get("TileEntities"));
            if (tileEntityValues != null) {
                for (Object tileEntityValue : tileEntityValues) {
                    Map<String, Object> data = compound(tileEntityValue);
                    if (data == null || !(data.get("id") instanceof String id)) continue;
                    // Inventory contents are not visible in a schematic preview. Do not retain
                    // container NBT, which can be very large for storage and redstone builds.
                    if (isContainerBlockEntity(id)) continue;
                    Number x = number(data.get("x")), y = number(data.get("y")), z = number(data.get("z"));
                    if (x == null || y == null || z == null) continue;
                    blockEntities.add(new BlockEntity(ox + x.intValue(), oy + y.intValue(), oz + z.intValue(), id, data));
                }
            }

            List<Object> entityValues = list(region.get("Entities"));
            if (entityValues != null) {
                for (Object entityValue : entityValues) {
                    Map<String, Object> data = compound(entityValue);
                    List<Object> entityPosition = data == null ? null : list(data.get("Pos"));
                    if (data == null || !(data.get("id") instanceof String id) || entityPosition == null || entityPosition.size() < 3) continue;
                    Number x = number(entityPosition.get(0)), y = number(entityPosition.get(1)), z = number(entityPosition.get(2));
                    if (x == null || y == null || z == null) continue;
                    List<Object> entityRotation = list(data.get("Rotation"));
                    float yaw = listNumber(entityRotation, 0, 0).floatValue();
                    float pitch = listNumber(entityRotation, 1, 0).floatValue();
                    entities.add(new Entity(id, px + x.doubleValue(), py + y.doubleValue(), pz + z.doubleValue(), yaw, pitch, data));
                }
            }

            List<BlockState> palette = new ArrayList<>(paletteValues.size());
            for (Object paletteValue : paletteValues) palette.add(parseState(compound(paletteValue)));
            int bits = Math.max(2, 32 - Integer.numberOfLeadingZeros(Math.max(1, palette.size() - 1)));
            int total = Math.multiplyExact(Math.multiplyExact(sx, sy), sz);
            for (int index = 0; index < total; index++) {
                if ((index & 4095) == 0) RenderCancellation.check();
                int paletteIndex = unpack(states, index, bits);
                if (paletteIndex < 0 || paletteIndex >= palette.size()) continue;
                BlockState state = palette.get(paletteIndex);
                if (state.name().equals("minecraft:air") || state.name().equals("minecraft:cave_air") || state.name().equals("minecraft:void_air")) continue;
                int x = index % sx;
                int z = (index / sx) % sz;
                int y = index / (sx * sz);
                int wx = ox + x, wy = oy + y, wz = oz + z;
                blocks.add(new Block(wx, wy, wz, state));
                minX = Math.min(minX, wx); minY = Math.min(minY, wy); minZ = Math.min(minZ, wz);
                maxX = Math.max(maxX, wx); maxY = Math.max(maxY, wy); maxZ = Math.max(maxZ, wz);
            }
        }
        if (blocks.isEmpty()) throw new IOException("Litematic contains no non-air blocks");
        for (Entity entity : entities) {
            minX = Math.min(minX, (int) Math.floor(entity.x() - 0.8));
            minY = Math.min(minY, (int) Math.floor(entity.y() - 0.1));
            minZ = Math.min(minZ, (int) Math.floor(entity.z() - 0.8));
            maxX = Math.max(maxX, (int) Math.ceil(entity.x() + 0.8) - 1);
            maxY = Math.max(maxY, (int) Math.ceil(entity.y() + 1.4) - 1);
            maxZ = Math.max(maxZ, (int) Math.ceil(entity.z() + 0.8) - 1);
        }
        if (Boolean.getBoolean("litematic.debugEntities")) {
            System.out.println("Block entities: " + blockEntities.size());
            blockEntities.forEach(entity -> System.out.println("  " + entity.id() + " @ " + entity.x() + "," + entity.y() + "," + entity.z()));
            System.out.println("Entities: " + entities.size());
            entities.forEach(entity -> System.out.println("  " + entity.id() + " @ " + entity.x() + "," + entity.y() + "," + entity.z() + " yaw=" + entity.yaw()));
        }
        return new Litematic(blocks, blockEntities, entities, new Bounds(minX, minY, minZ, maxX, maxY, maxZ));
    }

    private static Litematic readSpongeSchematic(Map<String, Object> schem) throws IOException {
        int width = unsignedDimension(schem.get("Width"));
        int height = unsignedDimension(schem.get("Height"));
        int length = unsignedDimension(schem.get("Length"));
        if (width <= 0 || height <= 0 || length <= 0) {
            throw new IOException("Sponge schematic has invalid dimensions");
        }
        Map<String, Object> blocksSection = compound(schem.get("Blocks"));
        Map<String, Object> source = blocksSection != null ? blocksSection : schem;
        Map<String, Object> paletteMap = compound(source.get("Palette"));
        byte[] blockData = source.get("BlockData") instanceof byte[] b ? b
                : source.get("Data") instanceof byte[] d ? d : null;
        if (paletteMap == null || blockData == null) {
            throw new IOException("Sponge schematic is missing Palette or BlockData");
        }

        int maxPaletteIndex = -1;
        Map<Integer, BlockState> paletteByIndex = new LinkedHashMap<>(paletteMap.size());
        for (Map.Entry<String, Object> entry : paletteMap.entrySet()) {
            Number indexNum = number(entry.getValue());
            if (indexNum == null) continue;
            int idx = indexNum.intValue();
            if (idx < 0) continue;
            paletteByIndex.put(idx, parseBlockStateString(entry.getKey()));
            if (idx > maxPaletteIndex) maxPaletteIndex = idx;
        }
        BlockState[] fastPalette = maxPaletteIndex >= 0 && maxPaletteIndex < 262144 ? new BlockState[maxPaletteIndex + 1] : null;
        if (fastPalette != null) {
            paletteByIndex.forEach((idx, state) -> fastPalette[idx] = state);
        }

        int total = Math.multiplyExact(Math.multiplyExact(width, height), length);
        int slice = Math.multiplyExact(width, length);
        List<Block> blocks = new ArrayList<>();
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;

        int bytePos = 0;
        for (int index = 0; index < total && bytePos < blockData.length; index++) {
            if ((index & 4095) == 0) RenderCancellation.check();
            int paletteIndex = 0;
            int shift = 0;
            while (bytePos < blockData.length) {
                int b = blockData[bytePos++] & 0xFF;
                paletteIndex |= (b & 0x7F) << shift;
                if ((b & 0x80) == 0) break;
                shift += 7;
                if (shift > 35) throw new IOException("Malformed VarInt in Sponge schematic BlockData");
            }
            BlockState state = fastPalette != null
                    ? (paletteIndex >= 0 && paletteIndex < fastPalette.length ? fastPalette[paletteIndex] : null)
                    : paletteByIndex.get(paletteIndex);
            if (state == null || isSkippedStructureBlock(state.name())) continue;
            int x = index % width;
            int z = (index / width) % length;
            int y = index / slice;
            blocks.add(new Block(x, y, z, state));
            minX = Math.min(minX, x); minY = Math.min(minY, y); minZ = Math.min(minZ, z);
            maxX = Math.max(maxX, x); maxY = Math.max(maxY, y); maxZ = Math.max(maxZ, z);
        }
        if (blocks.isEmpty()) throw new IOException("Sponge schematic contains no non-air blocks");

        List<BlockEntity> blockEntities = new ArrayList<>();
        List<Object> beValues = list(source.get("BlockEntities"));
        if (beValues == null) beValues = list(schem.get("TileEntities"));
        if (beValues != null) {
            for (Object beValue : beValues) {
                Map<String, Object> entry = compound(beValue);
                if (entry == null) continue;
                Map<String, Object> data = compound(entry.get("Data"));
                if (data == null) data = entry;
                String id = entry.get("Id") instanceof String s ? s
                        : entry.get("id") instanceof String s ? s
                        : data.get("id") instanceof String s ? s : null;
                if (id == null || id.isBlank() || isContainerBlockEntity(id)) continue;
                int[] pos = intPos(entry.get("Pos"));
                if (pos == null) continue;
                blockEntities.add(new BlockEntity(pos[0], pos[1], pos[2], id, data));
            }
        }

        List<Entity> entities = new ArrayList<>();
        List<Object> entityValues = list(schem.get("Entities"));
        if (entityValues != null) {
            for (Object entityValue : entityValues) {
                Map<String, Object> entry = compound(entityValue);
                if (entry == null) continue;
                Map<String, Object> data = compound(entry.get("Data"));
                if (data == null) data = entry;
                String id = entry.get("Id") instanceof String s ? s
                        : entry.get("id") instanceof String s ? s
                        : data.get("id") instanceof String s ? s : null;
                if (id == null || id.isBlank() || isIgnoredTechnicalEntity(id)) continue;
                List<Object> entityPos = list(entry.get("Pos"));
                if (entityPos == null || entityPos.size() < 3) entityPos = list(data.get("Pos"));
                if (entityPos == null || entityPos.size() < 3) continue;
                Number ex = number(entityPos.get(0)), ey = number(entityPos.get(1)), ez = number(entityPos.get(2));
                if (ex == null || ey == null || ez == null) continue;
                List<Object> rotation = list(data.get("Rotation"));
                float yaw = listNumber(rotation, 0, 0).floatValue();
                float pitch = listNumber(rotation, 1, 0).floatValue();
                entities.add(new Entity(id, ex.doubleValue(), ey.doubleValue(), ez.doubleValue(), yaw, pitch, data));
            }
        }
        for (Entity entity : entities) {
            minX = Math.min(minX, (int) Math.floor(entity.x() - 0.8));
            minY = Math.min(minY, (int) Math.floor(entity.y() - 0.1));
            minZ = Math.min(minZ, (int) Math.floor(entity.z() - 0.8));
            maxX = Math.max(maxX, (int) Math.ceil(entity.x() + 0.8) - 1);
            maxY = Math.max(maxY, (int) Math.ceil(entity.y() + 1.4) - 1);
            maxZ = Math.max(maxZ, (int) Math.ceil(entity.z() + 0.8) - 1);
        }
        return new Litematic(blocks, blockEntities, entities, new Bounds(minX, minY, minZ, maxX, maxY, maxZ));
    }

    private static int unsignedDimension(Object value) {
        if (value instanceof Short s) return Short.toUnsignedInt(s);
        if (value instanceof Number n) return Math.abs(n.intValue());
        return 0;
    }

    private static int[] intPos(Object value) {
        if (value instanceof int[] arr && arr.length >= 3) return arr;
        List<Object> items = list(value);
        if (items != null && items.size() >= 3) {
            Number x = number(items.get(0)), y = number(items.get(1)), z = number(items.get(2));
            if (x != null && y != null && z != null) return new int[]{x.intValue(), y.intValue(), z.intValue()};
        }
        return null;
    }

    private static BlockState parseBlockStateString(String raw) {
        if (raw == null || raw.isBlank()) return new BlockState("minecraft:air", Map.of());
        int open = raw.indexOf('[');
        if (open < 0 || !raw.endsWith("]")) {
            return new BlockState(raw.trim(), Map.of());
        }
        String name = raw.substring(0, open).trim();
        String propBody = raw.substring(open + 1, raw.length() - 1).trim();
        Map<String, String> properties = new LinkedHashMap<>();
        if (!propBody.isEmpty()) {
            for (String pair : propBody.split(",")) {
                int eq = pair.indexOf('=');
                if (eq > 0) {
                    properties.put(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
                }
            }
        }
        return new BlockState(name, properties);
    }

    private static Litematic readStructure(Map<String, Object> root) throws IOException {
        List<Object> paletteValues = list(root.get("palette"));
        if (paletteValues == null || paletteValues.isEmpty()) {
            List<Object> palettes = list(root.get("palettes"));
            if (palettes != null && !palettes.isEmpty()) {
                paletteValues = list(palettes.get(0));
            }
        }
        if (paletteValues == null || paletteValues.isEmpty()) {
            throw new IOException("Structure NBT has no palette");
        }
        List<BlockState> palette = new ArrayList<>(paletteValues.size());
        for (Object entry : paletteValues) palette.add(parseState(compound(entry)));

        List<Object> blockValues = list(root.get("blocks"));
        if (blockValues == null) throw new IOException("Structure NBT has no blocks");

        List<Block> blocks = new ArrayList<>(blockValues.size());
        List<BlockEntity> blockEntities = new ArrayList<>();
        List<Entity> entities = new ArrayList<>();
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;

        for (int i = 0; i < blockValues.size(); i++) {
            if ((i & 4095) == 0) RenderCancellation.check();
            Map<String, Object> blockEntry = compound(blockValues.get(i));
            if (blockEntry == null) continue;
            List<Object> pos = list(blockEntry.get("pos"));
            Number stateNum = number(blockEntry.get("state"));
            if (pos == null || pos.size() < 3 || stateNum == null) continue;
            Number nx = number(pos.get(0)), ny = number(pos.get(1)), nz = number(pos.get(2));
            if (nx == null || ny == null || nz == null) continue;
            int paletteIndex = stateNum.intValue();
            if (paletteIndex < 0 || paletteIndex >= palette.size()) continue;
            BlockState state = palette.get(paletteIndex);
            if (isSkippedStructureBlock(state.name())) continue;

            int x = nx.intValue(), y = ny.intValue(), z = nz.intValue();
            blocks.add(new Block(x, y, z, state));
            minX = Math.min(minX, x); minY = Math.min(minY, y); minZ = Math.min(minZ, z);
            maxX = Math.max(maxX, x); maxY = Math.max(maxY, y); maxZ = Math.max(maxZ, z);

            Map<String, Object> beNbt = compound(blockEntry.get("nbt"));
            if (beNbt != null) {
                String id = beNbt.get("id") instanceof String s && !s.isBlank() ? s : state.name();
                if (!isContainerBlockEntity(id)) {
                    blockEntities.add(new BlockEntity(x, y, z, id, beNbt));
                }
            }
        }
        if (blocks.isEmpty()) throw new IOException("Structure contains no non-air blocks");

        List<Object> entityValues = list(root.get("entities"));
        if (entityValues != null) {
            for (Object entityValue : entityValues) {
                Map<String, Object> entry = compound(entityValue);
                if (entry == null) continue;
                Map<String, Object> data = compound(entry.get("nbt"));
                if (data == null || !(data.get("id") instanceof String id)) continue;
                if (isIgnoredTechnicalEntity(id)) continue;
                List<Object> entityPos = list(entry.get("pos"));
                if (entityPos == null || entityPos.size() < 3) entityPos = list(data.get("Pos"));
                if (entityPos == null || entityPos.size() < 3) continue;
                Number x = number(entityPos.get(0)), y = number(entityPos.get(1)), z = number(entityPos.get(2));
                if (x == null || y == null || z == null) continue;
                List<Object> rotation = list(data.get("Rotation"));
                float yaw = listNumber(rotation, 0, 0).floatValue();
                float pitch = listNumber(rotation, 1, 0).floatValue();
                entities.add(new Entity(id, x.doubleValue(), y.doubleValue(), z.doubleValue(), yaw, pitch, data));
            }
        }
        for (Entity entity : entities) {
            minX = Math.min(minX, (int) Math.floor(entity.x() - 0.8));
            minY = Math.min(minY, (int) Math.floor(entity.y() - 0.1));
            minZ = Math.min(minZ, (int) Math.floor(entity.z() - 0.8));
            maxX = Math.max(maxX, (int) Math.ceil(entity.x() + 0.8) - 1);
            maxY = Math.max(maxY, (int) Math.ceil(entity.y() + 1.4) - 1);
            maxZ = Math.max(maxZ, (int) Math.ceil(entity.z() + 0.8) - 1);
        }
        return new Litematic(blocks, blockEntities, entities, new Bounds(minX, minY, minZ, maxX, maxY, maxZ));
    }

    private static boolean isSkippedStructureBlock(String name) {
        return name.equals("minecraft:air") || name.equals("minecraft:cave_air")
                || name.equals("minecraft:void_air") || name.equals("minecraft:structure_void")
                || name.equals("air") || name.equals("cave_air")
                || name.equals("void_air") || name.equals("structure_void");
    }

    private static boolean isIgnoredTechnicalEntity(String id) {
        return "create:super_glue".equalsIgnoreCase(id) || "create:seat".equalsIgnoreCase(id);
    }

    private static BlockState parseState(Map<String, Object> state) throws IOException {
        if (state == null || !(state.get("Name") instanceof String name)) throw new IOException("Invalid block palette entry");
        Map<String, String> properties = new LinkedHashMap<>();
        Map<String, Object> values = compound(state.get("Properties"));
        if (values != null) values.forEach((key, value) -> properties.put(key, String.valueOf(value)));
        return new BlockState(name, properties);
    }

    private static int unpack(long[] words, int index, int bits) {
        long bitIndex = (long) index * bits;
        int word = (int) (bitIndex >>> 6);
        int shift = (int) (bitIndex & 63);
        if (word >= words.length) return 0;
        long mask = (1L << bits) - 1;
        long value = words[word] >>> shift;
        if (shift + bits > 64 && word + 1 < words.length) value |= words[word + 1] << (64 - shift);
        return (int) (value & mask);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> compound(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object value) {
        return value instanceof List<?> values ? (List<Object>) values : null;
    }

    private static int integer(Object value) throws IOException {
        if (value instanceof Number number) return number.intValue();
        throw new IOException("Expected integer NBT value");
    }

    private static Number number(Object value) {
        return value instanceof Number number ? number : null;
    }

    private static Number listNumber(List<Object> values, int index, Number fallback) {
        if (values == null || index < 0 || index >= values.size()) return fallback;
        Number number = number(values.get(index));
        return number == null ? fallback : number;
    }

    static boolean isContainerBlockEntity(String id) {
        String path = id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id;
        return switch (path) {
            case "chest", "trapped_chest", "ender_chest", "barrel", "shulker_box",
                "hopper", "dropper", "dispenser", "furnace", "blast_furnace", "smoker",
                "brewing_stand", "crafter", "chiseled_bookshelf", "decorated_pot",
                "jukebox", "campfire", "suspicious_sand", "suspicious_gravel" -> true;
            default -> false;
        };
    }
}
