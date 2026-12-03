package dev.qqbot.gpuagent;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Pure-Java Litematica NBT format converter (V6/V7 and Vanilla Structure / Create .nbt -> Litematic V6/V7)
 * without needing a running Minecraft client.
 */
final class LitematicVersionConverter {
    private static final int V6_DATA_VERSION = 3700; // Minecraft 1.20.4
    private static final int V7_DATA_VERSION = 3955; // Minecraft 1.21.1

    private record TypedValue(int type, Object value) {}
    private record ListValue(int elementType, List<Object> items) {}

    private LitematicVersionConverter() {}

    static boolean isStructureNbt(Path path) {
        if (path == null || !Files.isRegularFile(path)) return false;
        try {
            RootTag root = readRoot(path);
            return isStructureMap(root.values()) || isSpongeMap(root.values());
        } catch (IOException | RuntimeException ignored) {
            return false;
        }
    }

    private static boolean isStructureMap(Map<String, TypedValue> map) {
        return map != null && !map.containsKey("Regions")
                && map.containsKey("blocks")
                && (map.containsKey("palette") || map.containsKey("palettes"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, TypedValue> unwrapSponge(Map<String, TypedValue> map) {
        if (map == null || map.containsKey("Regions")) return null;
        Map<String, TypedValue> candidate = map;
        if (map.get("Schematic") != null && map.get("Schematic").value() instanceof Map<?, ?> nested) {
            candidate = (Map<String, TypedValue>) nested;
        }
        if (!candidate.containsKey("Width") || !candidate.containsKey("Height") || !candidate.containsKey("Length")) {
            return null;
        }
        if (candidate.containsKey("Palette") && candidate.containsKey("BlockData")) return candidate;
        if (candidate.get("Blocks") != null && candidate.get("Blocks").value() instanceof Map<?, ?> blocks
                && blocks.containsKey("Palette") && blocks.containsKey("Data")) {
            return candidate;
        }
        return null;
    }

    private static boolean isSpongeMap(Map<String, TypedValue> map) {
        return unwrapSponge(map) != null;
    }

    static Path convert(Path input, int targetVersion, Path output) throws IOException {
        if (targetVersion != 6 && targetVersion != 7) {
            throw new IllegalArgumentException("仅支持转换为 Litematic 格式版本 6 或 7");
        }
        Path source = input.toAbsolutePath().normalize();
        Path target = output.toAbsolutePath().normalize();
        if (!Files.isRegularFile(source)) throw new IOException("待转换的投影文件不存在：" + source);
        if (target.getParent() == null || source.equals(target)) throw new IOException("投影输出路径无效");

        RootTag root = readRoot(source);
        Map<String, TypedValue> map = root.values();
        if (isStructureMap(map)) {
            root = convertStructureToLitematic(root, source, targetVersion);
        } else if (isSpongeMap(map)) {
            root = convertSpongeToLitematic(root, source, targetVersion);
        } else {
            map.put("Version", new TypedValue(3, targetVersion));
            map.put("SubVersion", new TypedValue(3, 1));
            int dataVersion = targetVersion == 6 ? V6_DATA_VERSION : V7_DATA_VERSION;
            TypedValue existingDataVersion = map.get("MinecraftDataVersion");
            if (targetVersion == 7 && existingDataVersion != null && existingDataVersion.value() instanceof Number n && n.intValue() >= V7_DATA_VERSION) {
                dataVersion = n.intValue();
            }
            map.put("MinecraftDataVersion", new TypedValue(3, dataVersion));
        }

        Files.createDirectories(target.getParent());
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        try {
            writeRoot(tmp, root);
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return target;
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private record RootTag(String name, Map<String, TypedValue> values) {}

    @SuppressWarnings("unchecked")
    private static RootTag convertStructureToLitematic(RootTag sourceRoot, Path sourcePath, int targetVersion) throws IOException {
        Map<String, TypedValue> src = sourceRoot.values();
        ListValue rawPalette = null;
        if (src.get("palette") != null && src.get("palette").value() instanceof ListValue lv) {
            rawPalette = lv;
        } else if (src.get("palettes") != null && src.get("palettes").value() instanceof ListValue lvs && !lvs.items().isEmpty()) {
            if (lvs.items().getFirst() instanceof ListValue firstLv) rawPalette = firstLv;
        }
        if (rawPalette == null || rawPalette.items().isEmpty()) {
            throw new IOException("结构文件缺少 palette 数据");
        }
        List<Map<String, TypedValue>> srcPalette = new ArrayList<>(rawPalette.items().size());
        for (Object item : rawPalette.items()) {
            srcPalette.add(item instanceof Map<?, ?> m ? (Map<String, TypedValue>) m : Map.of());
        }

        List<Map<String, TypedValue>> srcBlocks = new ArrayList<>();
        if (src.get("blocks") != null && src.get("blocks").value() instanceof ListValue blv) {
            for (Object item : blv.items()) {
                if (item instanceof Map<?, ?> m) srcBlocks.add((Map<String, TypedValue>) m);
            }
        }

        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (Map<String, TypedValue> block : srcBlocks) {
            int[] pos = intList3(block.get("pos"));
            if (pos == null) continue;
            minX = Math.min(minX, pos[0]); minY = Math.min(minY, pos[1]); minZ = Math.min(minZ, pos[2]);
            maxX = Math.max(maxX, pos[0]); maxY = Math.max(maxY, pos[1]); maxZ = Math.max(maxZ, pos[2]);
        }
        int[] declSize = intList3(src.get("size"));
        if (minX == Integer.MAX_VALUE) {
            if (declSize == null || declSize[0] <= 0 || declSize[1] <= 0 || declSize[2] <= 0) {
                throw new IOException("结构文件不包含有效尺寸或方块");
            }
            minX = 0; minY = 0; minZ = 0;
            maxX = declSize[0] - 1; maxY = declSize[1] - 1; maxZ = declSize[2] - 1;
        } else if (declSize != null && declSize[0] > 0 && declSize[1] > 0 && declSize[2] > 0 && minX >= 0 && minY >= 0 && minZ >= 0) {
            minX = 0; minY = 0; minZ = 0;
            maxX = Math.max(maxX, declSize[0] - 1);
            maxY = Math.max(maxY, declSize[1] - 1);
            maxZ = Math.max(maxZ, declSize[2] - 1);
        }
        int sx = Math.max(1, maxX - minX + 1);
        int sy = Math.max(1, maxY - minY + 1);
        int sz = Math.max(1, maxZ - minZ + 1);
        long totalLong = (long) sx * sy * sz;
        if (totalLong > Integer.MAX_VALUE) throw new IOException("结构文件体积超出 Litematic 转换上限");
        int total = (int) totalLong;

        List<Map<String, TypedValue>> litematicPalette = new ArrayList<>();
        Map<String, TypedValue> airEntry = new LinkedHashMap<>();
        airEntry.put("Name", new TypedValue(8, "minecraft:air"));
        litematicPalette.add(airEntry);

        Map<Integer, Integer> srcIndexToLitematic = new HashMap<>();
        Map<String, Integer> dedupKeyToLitematic = new HashMap<>();
        dedupKeyToLitematic.put("minecraft:air|", 0);
        for (int i = 0; i < srcPalette.size(); i++) {
            Map<String, TypedValue> entry = srcPalette.get(i);
            String name = entry.get("Name") != null && entry.get("Name").value() instanceof String s ? s : "minecraft:air";
            if ("minecraft:air".equals(name) || "minecraft:cave_air".equals(name) || "minecraft:void_air".equals(name)
                    || "minecraft:structure_void".equals(name) || "air".equals(name) || "structure_void".equals(name)) {
                srcIndexToLitematic.put(i, 0);
                continue;
            }
            Map<String, TypedValue> copy = deepCopyCompound(entry);
            String key = name + "|" + String.valueOf(copy.get("Properties"));
            Integer existing = dedupKeyToLitematic.get(key);
            if (existing == null) {
                existing = litematicPalette.size();
                litematicPalette.add(copy);
                dedupKeyToLitematic.put(key, existing);
            }
            srcIndexToLitematic.put(i, existing);
        }

        int bits = Math.max(2, 32 - Integer.numberOfLeadingZeros(Math.max(1, litematicPalette.size() - 1)));
        int wordCount = (int) (((long) total * bits + 63L) >>> 6);
        long[] blockStates = new long[wordCount];
        long totalNonAirBlocks = 0;
        List<Object> tileEntities = new ArrayList<>();

        for (Map<String, TypedValue> block : srcBlocks) {
            int[] pos = intList3(block.get("pos"));
            if (pos == null) continue;
            int srcState = block.get("state") != null && block.get("state").value() instanceof Number n ? n.intValue() : -1;
            int palIdx = srcIndexToLitematic.getOrDefault(srcState, 0);
            int lx = pos[0] - minX, ly = pos[1] - minY, lz = pos[2] - minZ;
            if (lx < 0 || lx >= sx || ly < 0 || ly >= sy || lz < 0 || lz >= sz) continue;
            if (palIdx != 0) {
                totalNonAirBlocks++;
                int index = (ly * sz + lz) * sx + lx;
                long bitIndex = (long) index * bits;
                int word = (int) (bitIndex >>> 6);
                int shift = (int) (bitIndex & 63);
                long mask = (1L << bits) - 1L;
                long v = ((long) palIdx) & mask;
                blockStates[word] |= v << shift;
                if (shift + bits > 64) {
                    blockStates[word + 1] |= v >>> (64 - shift);
                }
            }
            if (block.get("nbt") != null && block.get("nbt").value() instanceof Map<?, ?> rawBe) {
                Map<String, TypedValue> be = deepCopyCompound((Map<String, TypedValue>) rawBe);
                be.put("x", new TypedValue(3, lx));
                be.put("y", new TypedValue(3, ly));
                be.put("z", new TypedValue(3, lz));
                tileEntities.add(be);
            }
        }

        List<Object> entities = new ArrayList<>();
        if (src.get("entities") != null && src.get("entities").value() instanceof ListValue elv) {
            for (Object item : elv.items()) {
                if (!(item instanceof Map<?, ?> rawEntry)) continue;
                Map<String, TypedValue> entry = (Map<String, TypedValue>) rawEntry;
                if (entry.get("nbt") == null || !(entry.get("nbt").value() instanceof Map<?, ?> rawNbt)) continue;
                Map<String, TypedValue> entity = deepCopyCompound((Map<String, TypedValue>) rawNbt);
                double[] ePos = doubleList3(entry.get("pos"));
                if (ePos != null) {
                    entity.put("Pos", new TypedValue(9, new ListValue(6, List.of(
                            ePos[0] - minX, ePos[1] - minY, ePos[2] - minZ))));
                }
                entities.add(entity);
            }
        }

        int dataVersion = targetVersion == 6 ? V6_DATA_VERSION : V7_DATA_VERSION;
        TypedValue srcDv = src.get("DataVersion");
        if (targetVersion == 7 && srcDv != null && srcDv.value() instanceof Number n && n.intValue() >= V7_DATA_VERSION) {
            dataVersion = n.intValue();
        }
        String author = src.get("author") != null && src.get("author").value() instanceof String s && !s.isBlank()
                ? s.trim() : "Minecraft";
        String stem = ProjectionFormats.stripExtension(sourcePath.getFileName().toString());
        long now = System.currentTimeMillis();

        Map<String, TypedValue> enclosing = new LinkedHashMap<>();
        enclosing.put("x", new TypedValue(3, sx));
        enclosing.put("y", new TypedValue(3, sy));
        enclosing.put("z", new TypedValue(3, sz));

        Map<String, TypedValue> metadata = new LinkedHashMap<>();
        metadata.put("Author", new TypedValue(8, author));
        metadata.put("Name", new TypedValue(8, stem));
        metadata.put("Description", new TypedValue(8, "Converted from .nbt structure"));
        metadata.put("RegionCount", new TypedValue(3, 1));
        metadata.put("TotalBlocks", new TypedValue(4, totalNonAirBlocks));
        metadata.put("TotalVolume", new TypedValue(4, totalLong));
        metadata.put("TimeCreated", new TypedValue(4, now));
        metadata.put("TimeModified", new TypedValue(4, now));
        metadata.put("EnclosingSize", new TypedValue(10, enclosing));

        Map<String, TypedValue> position = new LinkedHashMap<>();
        position.put("x", new TypedValue(3, 0));
        position.put("y", new TypedValue(3, 0));
        position.put("z", new TypedValue(3, 0));

        Map<String, TypedValue> size = new LinkedHashMap<>();
        size.put("x", new TypedValue(3, sx));
        size.put("y", new TypedValue(3, sy));
        size.put("z", new TypedValue(3, sz));

        Map<String, TypedValue> mainRegion = new LinkedHashMap<>();
        mainRegion.put("Position", new TypedValue(10, position));
        mainRegion.put("Size", new TypedValue(10, size));
        mainRegion.put("BlockStatePalette", new TypedValue(9, new ListValue(10, new ArrayList<>(litematicPalette))));
        mainRegion.put("BlockStates", new TypedValue(12, blockStates));
        mainRegion.put("TileEntities", new TypedValue(9, new ListValue(tileEntities.isEmpty() ? 0 : 10, tileEntities)));
        mainRegion.put("Entities", new TypedValue(9, new ListValue(entities.isEmpty() ? 0 : 10, entities)));
        mainRegion.put("PendingBlockTicks", new TypedValue(9, new ListValue(0, List.of())));
        mainRegion.put("PendingFluidTicks", new TypedValue(9, new ListValue(0, List.of())));

        Map<String, TypedValue> regions = new LinkedHashMap<>();
        regions.put("Main", new TypedValue(10, mainRegion));

        Map<String, TypedValue> result = new LinkedHashMap<>();
        result.put("Version", new TypedValue(3, targetVersion));
        result.put("SubVersion", new TypedValue(3, 1));
        result.put("MinecraftDataVersion", new TypedValue(3, dataVersion));
        result.put("Metadata", new TypedValue(10, metadata));
        result.put("Regions", new TypedValue(10, regions));
        return new RootTag("", result);
    }

    @SuppressWarnings("unchecked")
    private static RootTag convertSpongeToLitematic(RootTag sourceRoot, Path sourcePath, int targetVersion) throws IOException {
        Map<String, TypedValue> schem = unwrapSponge(sourceRoot.values());
        if (schem == null) throw new IOException("Sponge .schem 结构数据无效");
        int sx = unsignedDimension(schem.get("Width"));
        int sy = unsignedDimension(schem.get("Height"));
        int sz = unsignedDimension(schem.get("Length"));
        if (sx <= 0 || sy <= 0 || sz <= 0) throw new IOException("Sponge .schem 尺寸无效");
        long totalLong = (long) sx * sy * sz;
        if (totalLong > Integer.MAX_VALUE) throw new IOException("Sponge .schem 体积超出 Litematic 转换上限");
        int total = (int) totalLong;

        Map<String, TypedValue> blocksSection = schem.get("Blocks") != null && schem.get("Blocks").value() instanceof Map<?, ?> m
                ? (Map<String, TypedValue>) m : schem;
        Map<String, TypedValue> paletteMap = blocksSection.get("Palette") != null && blocksSection.get("Palette").value() instanceof Map<?, ?> pm
                ? (Map<String, TypedValue>) pm : null;
        byte[] blockData = blocksSection.get("BlockData") != null && blocksSection.get("BlockData").value() instanceof byte[] b ? b
                : blocksSection.get("Data") != null && blocksSection.get("Data").value() instanceof byte[] d ? d : null;
        if (paletteMap == null || blockData == null) throw new IOException("Sponge .schem 缺少 Palette 或 BlockData");

        List<Map<String, TypedValue>> litematicPalette = new ArrayList<>();
        Map<String, TypedValue> airEntry = new LinkedHashMap<>();
        airEntry.put("Name", new TypedValue(8, "minecraft:air"));
        litematicPalette.add(airEntry);

        Map<Integer, Integer> srcIndexToLitematic = new HashMap<>();
        Map<String, Integer> dedupKeyToLitematic = new HashMap<>();
        dedupKeyToLitematic.put("minecraft:air|", 0);
        for (Map.Entry<String, TypedValue> entry : paletteMap.entrySet()) {
            if (!(entry.getValue().value() instanceof Number n)) continue;
            int srcIdx = n.intValue();
            Map<String, TypedValue> blockEntry = parseBlockStateString(entry.getKey());
            String name = (String) blockEntry.get("Name").value();
            if ("minecraft:air".equals(name) || "minecraft:cave_air".equals(name) || "minecraft:void_air".equals(name)
                    || "minecraft:structure_void".equals(name) || "air".equals(name) || "structure_void".equals(name)) {
                srcIndexToLitematic.put(srcIdx, 0);
                continue;
            }
            String key = name + "|" + String.valueOf(blockEntry.get("Properties"));
            Integer existing = dedupKeyToLitematic.get(key);
            if (existing == null) {
                existing = litematicPalette.size();
                litematicPalette.add(blockEntry);
                dedupKeyToLitematic.put(key, existing);
            }
            srcIndexToLitematic.put(srcIdx, existing);
        }

        int bits = Math.max(2, 32 - Integer.numberOfLeadingZeros(Math.max(1, litematicPalette.size() - 1)));
        int wordCount = (int) (((long) total * bits + 63L) >>> 6);
        long[] blockStates = new long[wordCount];
        long totalNonAirBlocks = 0;

        int bytePos = 0;
        for (int index = 0; index < total && bytePos < blockData.length; index++) {
            int rawIdx = 0;
            int shift = 0;
            while (bytePos < blockData.length) {
                int b = blockData[bytePos++] & 0xFF;
                rawIdx |= (b & 0x7F) << shift;
                if ((b & 0x80) == 0) break;
                shift += 7;
                if (shift > 35) throw new IOException("Sponge .schem VarInt 格式非法");
            }
            int palIdx = srcIndexToLitematic.getOrDefault(rawIdx, 0);
            if (palIdx == 0) continue;
            totalNonAirBlocks++;
            long bitIndex = (long) index * bits;
            int word = (int) (bitIndex >>> 6);
            int bitShift = (int) (bitIndex & 63);
            long mask = (1L << bits) - 1L;
            long v = ((long) palIdx) & mask;
            blockStates[word] |= v << bitShift;
            if (bitShift + bits > 64) blockStates[word + 1] |= v >>> (64 - bitShift);
        }

        List<Object> tileEntities = new ArrayList<>();
        TypedValue rawBes = blocksSection.get("BlockEntities");
        if (rawBes == null) rawBes = schem.get("TileEntities");
        if (rawBes != null && rawBes.value() instanceof ListValue blv) {
            for (Object item : blv.items()) {
                if (!(item instanceof Map<?, ?> rawMap)) continue;
                Map<String, TypedValue> entry = (Map<String, TypedValue>) rawMap;
                Map<String, TypedValue> data = entry.get("Data") != null && entry.get("Data").value() instanceof Map<?, ?> dm
                        ? deepCopyCompound((Map<String, TypedValue>) dm)
                        : deepCopyCompound(entry);
                String id = entry.get("Id") != null && entry.get("Id").value() instanceof String s ? s
                        : entry.get("id") != null && entry.get("id").value() instanceof String s ? s
                        : data.get("id") != null && data.get("id").value() instanceof String s ? s : null;
                if (id != null && !id.isBlank()) data.put("id", new TypedValue(8, id));
                data.remove("Id");
                data.remove("Pos");
                int[] pos = spongePos(entry.get("Pos"));
                if (pos != null) {
                    data.put("x", new TypedValue(3, pos[0]));
                    data.put("y", new TypedValue(3, pos[1]));
                    data.put("z", new TypedValue(3, pos[2]));
                }
                tileEntities.add(data);
            }
        }

        List<Object> entities = new ArrayList<>();
        if (schem.get("Entities") != null && schem.get("Entities").value() instanceof ListValue elv) {
            for (Object item : elv.items()) {
                if (!(item instanceof Map<?, ?> rawMap)) continue;
                Map<String, TypedValue> entry = (Map<String, TypedValue>) rawMap;
                Map<String, TypedValue> data = entry.get("Data") != null && entry.get("Data").value() instanceof Map<?, ?> dm
                        ? deepCopyCompound((Map<String, TypedValue>) dm)
                        : deepCopyCompound(entry);
                String id = entry.get("Id") != null && entry.get("Id").value() instanceof String s ? s
                        : entry.get("id") != null && entry.get("id").value() instanceof String s ? s
                        : data.get("id") != null && data.get("id").value() instanceof String s ? s : null;
                if (id != null && !id.isBlank()) data.put("id", new TypedValue(8, id));
                data.remove("Id");
                double[] pos = doubleList3(entry.get("Pos"));
                if (pos != null) {
                    data.put("Pos", new TypedValue(9, new ListValue(6, List.of(pos[0], pos[1], pos[2]))));
                }
                entities.add(data);
            }
        }

        int dataVersion = targetVersion == 6 ? V6_DATA_VERSION : V7_DATA_VERSION;
        TypedValue srcDv = schem.get("DataVersion");
        if (targetVersion == 7 && srcDv != null && srcDv.value() instanceof Number n && n.intValue() >= V7_DATA_VERSION) {
            dataVersion = n.intValue();
        }
        String author = "Minecraft";
        if (schem.get("Metadata") != null && schem.get("Metadata").value() instanceof Map<?, ?> metaMap) {
            TypedValue authorTv = ((Map<String, TypedValue>) metaMap).get("Author");
            if (authorTv != null && authorTv.value() instanceof String s && !s.isBlank()) author = s.trim();
        }
        String stem = ProjectionFormats.stripExtension(sourcePath.getFileName().toString());
        long now = System.currentTimeMillis();

        Map<String, TypedValue> enclosing = new LinkedHashMap<>();
        enclosing.put("x", new TypedValue(3, sx));
        enclosing.put("y", new TypedValue(3, sy));
        enclosing.put("z", new TypedValue(3, sz));

        Map<String, TypedValue> metadata = new LinkedHashMap<>();
        metadata.put("Author", new TypedValue(8, author));
        metadata.put("Name", new TypedValue(8, stem));
        metadata.put("Description", new TypedValue(8, "Converted from .schem"));
        metadata.put("RegionCount", new TypedValue(3, 1));
        metadata.put("TotalBlocks", new TypedValue(4, totalNonAirBlocks));
        metadata.put("TotalVolume", new TypedValue(4, totalLong));
        metadata.put("TimeCreated", new TypedValue(4, now));
        metadata.put("TimeModified", new TypedValue(4, now));
        metadata.put("EnclosingSize", new TypedValue(10, enclosing));

        Map<String, TypedValue> position = new LinkedHashMap<>();
        position.put("x", new TypedValue(3, 0));
        position.put("y", new TypedValue(3, 0));
        position.put("z", new TypedValue(3, 0));

        Map<String, TypedValue> size = new LinkedHashMap<>();
        size.put("x", new TypedValue(3, sx));
        size.put("y", new TypedValue(3, sy));
        size.put("z", new TypedValue(3, sz));

        Map<String, TypedValue> mainRegion = new LinkedHashMap<>();
        mainRegion.put("Position", new TypedValue(10, position));
        mainRegion.put("Size", new TypedValue(10, size));
        mainRegion.put("BlockStatePalette", new TypedValue(9, new ListValue(10, new ArrayList<>(litematicPalette))));
        mainRegion.put("BlockStates", new TypedValue(12, blockStates));
        mainRegion.put("TileEntities", new TypedValue(9, new ListValue(tileEntities.isEmpty() ? 0 : 10, tileEntities)));
        mainRegion.put("Entities", new TypedValue(9, new ListValue(entities.isEmpty() ? 0 : 10, entities)));
        mainRegion.put("PendingBlockTicks", new TypedValue(9, new ListValue(0, List.of())));
        mainRegion.put("PendingFluidTicks", new TypedValue(9, new ListValue(0, List.of())));

        Map<String, TypedValue> regions = new LinkedHashMap<>();
        regions.put("Main", new TypedValue(10, mainRegion));

        Map<String, TypedValue> result = new LinkedHashMap<>();
        result.put("Version", new TypedValue(3, targetVersion));
        result.put("SubVersion", new TypedValue(3, 1));
        result.put("MinecraftDataVersion", new TypedValue(3, dataVersion));
        result.put("Metadata", new TypedValue(10, metadata));
        result.put("Regions", new TypedValue(10, regions));
        return new RootTag("", result);
    }

    private static int unsignedDimension(TypedValue tv) {
        if (tv == null) return 0;
        if (tv.value() instanceof Short s) return Short.toUnsignedInt(s);
        if (tv.value() instanceof Number n) return Math.abs(n.intValue());
        return 0;
    }

    private static int[] spongePos(TypedValue tv) {
        if (tv == null) return null;
        if (tv.value() instanceof int[] arr && arr.length >= 3) return arr;
        return intList3(tv);
    }

    private static Map<String, TypedValue> parseBlockStateString(String raw) {
        Map<String, TypedValue> compound = new LinkedHashMap<>();
        int open = raw.indexOf('[');
        if (open < 0 || !raw.endsWith("]")) {
            compound.put("Name", new TypedValue(8, raw.trim()));
            return compound;
        }
        compound.put("Name", new TypedValue(8, raw.substring(0, open).trim()));
        String propBody = raw.substring(open + 1, raw.length() - 1).trim();
        if (!propBody.isEmpty()) {
            Map<String, TypedValue> props = new LinkedHashMap<>();
            for (String pair : propBody.split(",")) {
                int eq = pair.indexOf('=');
                if (eq > 0) props.put(pair.substring(0, eq).trim(), new TypedValue(8, pair.substring(eq + 1).trim()));
            }
            if (!props.isEmpty()) compound.put("Properties", new TypedValue(10, props));
        }
        return compound;
    }

    private static int[] intList3(TypedValue tv) {
        if (tv == null || !(tv.value() instanceof ListValue lv) || lv.items().size() < 3) return null;
        int[] out = new int[3];
        for (int i = 0; i < 3; i++) {
            if (!(lv.items().get(i) instanceof Number n)) return null;
            out[i] = n.intValue();
        }
        return out;
    }

    private static double[] doubleList3(TypedValue tv) {
        if (tv == null || !(tv.value() instanceof ListValue lv) || lv.items().size() < 3) return null;
        double[] out = new double[3];
        for (int i = 0; i < 3; i++) {
            if (!(lv.items().get(i) instanceof Number n)) return null;
            out[i] = n.doubleValue();
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, TypedValue> deepCopyCompound(Map<String, TypedValue> src) {
        Map<String, TypedValue> copy = new LinkedHashMap<>();
        for (Map.Entry<String, TypedValue> entry : src.entrySet()) {
            TypedValue tv = entry.getValue();
            copy.put(entry.getKey(), new TypedValue(tv.type(), deepCopyPayload(tv.type(), tv.value())));
        }
        return copy;
    }

    @SuppressWarnings("unchecked")
    private static Object deepCopyPayload(int type, Object value) {
        return switch (type) {
            case 7 -> ((byte[]) value).clone();
            case 9 -> {
                ListValue lv = (ListValue) value;
                List<Object> items = new ArrayList<>(lv.items().size());
                for (Object item : lv.items()) items.add(deepCopyPayload(lv.elementType(), item));
                yield new ListValue(lv.elementType(), items);
            }
            case 10 -> deepCopyCompound((Map<String, TypedValue>) value);
            case 11 -> ((int[]) value).clone();
            case 12 -> ((long[]) value).clone();
            default -> value;
        };
    }

    private static RootTag readRoot(Path path) throws IOException {
        try (BufferedInputStream buffered = new BufferedInputStream(Files.newInputStream(path))) {
            buffered.mark(2);
            int b0 = buffered.read(), b1 = buffered.read();
            buffered.reset();
            InputStream decoded = (b0 == 0x1f && b1 == 0x8b) ? new GZIPInputStream(buffered) : buffered;
            try (DataInputStream in = new DataInputStream(decoded)) {
                int type = in.readUnsignedByte();
                if (type != 10) throw new IOException("无效的 Litematic NBT：根节点不是 Compound");
                String rootName = readString(in);
                return new RootTag(rootName, readCompound(in));
            }
        }
    }

    private static void writeRoot(Path path, RootTag root) throws IOException {
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(new BufferedOutputStream(Files.newOutputStream(path))))) {
            out.writeByte(10);
            writeString(out, root.name());
            writeCompound(out, root.values());
        }
    }

    private static Map<String, TypedValue> readCompound(DataInputStream in) throws IOException {
        Map<String, TypedValue> map = new LinkedHashMap<>();
        while (true) {
            int type = in.readUnsignedByte();
            if (type == 0) return map;
            String name = readString(in);
            map.put(name, new TypedValue(type, readPayload(in, type)));
        }
    }

    private static Object readPayload(DataInputStream in, int type) throws IOException {
        return switch (type) {
            case 1 -> in.readByte();
            case 2 -> in.readShort();
            case 3 -> in.readInt();
            case 4 -> in.readLong();
            case 5 -> in.readFloat();
            case 6 -> in.readDouble();
            case 7 -> {
                byte[] b = new byte[in.readInt()];
                in.readFully(b);
                yield b;
            }
            case 8 -> readString(in);
            case 9 -> {
                int elemType = in.readUnsignedByte();
                int size = in.readInt();
                List<Object> items = new ArrayList<>(size);
                for (int i = 0; i < size; i++) items.add(readPayload(in, elemType));
                yield new ListValue(elemType, items);
            }
            case 10 -> readCompound(in);
            case 11 -> {
                int[] arr = new int[in.readInt()];
                for (int i = 0; i < arr.length; i++) arr[i] = in.readInt();
                yield arr;
            }
            case 12 -> {
                long[] arr = new long[in.readInt()];
                for (int i = 0; i < arr.length; i++) arr[i] = in.readLong();
                yield arr;
            }
            default -> throw new IOException("不支持的 NBT 标签类型：" + type);
        };
    }

    @SuppressWarnings("unchecked")
    private static void writeCompound(DataOutputStream out, Map<String, TypedValue> map) throws IOException {
        for (Map.Entry<String, TypedValue> entry : map.entrySet()) {
            TypedValue tv = entry.getValue();
            out.writeByte(tv.type());
            writeString(out, entry.getKey());
            writePayload(out, tv.type(), tv.value());
        }
        out.writeByte(0);
    }

    @SuppressWarnings("unchecked")
    private static void writePayload(DataOutputStream out, int type, Object value) throws IOException {
        switch (type) {
            case 1 -> out.writeByte(((Number) value).byteValue());
            case 2 -> out.writeShort(((Number) value).shortValue());
            case 3 -> out.writeInt(((Number) value).intValue());
            case 4 -> out.writeLong(((Number) value).longValue());
            case 5 -> out.writeFloat(((Number) value).floatValue());
            case 6 -> out.writeDouble(((Number) value).doubleValue());
            case 7 -> {
                byte[] b = (byte[]) value;
                out.writeInt(b.length);
                out.write(b);
            }
            case 8 -> writeString(out, (String) value);
            case 9 -> {
                ListValue lv = (ListValue) value;
                out.writeByte(lv.elementType());
                out.writeInt(lv.items().size());
                for (Object item : lv.items()) writePayload(out, lv.elementType(), item);
            }
            case 10 -> writeCompound(out, (Map<String, TypedValue>) value);
            case 11 -> {
                int[] arr = (int[]) value;
                out.writeInt(arr.length);
                for (int v : arr) out.writeInt(v);
            }
            case 12 -> {
                long[] arr = (long[]) value;
                out.writeInt(arr.length);
                for (long v : arr) out.writeLong(v);
            }
            default -> throw new IOException("不支持写入的 NBT 标签类型：" + type);
        }
    }

    private static String readString(DataInputStream in) throws IOException {
        byte[] bytes = new byte[in.readUnsignedShort()];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static void writeString(DataOutputStream out, String value) throws IOException {
        byte[] bytes = (value == null ? "" : value).getBytes(StandardCharsets.UTF_8);
        out.writeShort(bytes.length);
        out.write(bytes);
    }
}
