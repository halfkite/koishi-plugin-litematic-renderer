package dev.qqbot.gpuagent;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/**
 * 流式扫描 Litematic 文件的 Entities 与可视 TileEntities，用于自动判定是否需要调用原版 Minecraft 客户端渲染。
 * 跳过庞大的 BlockStates / TileTicks 配列且不构造完整 NBT 树，耗时通常仅 1-3 ms。
 */
final class LitematicEntityProbe {
    private static final int TAG_END = 0;
    private static final int TAG_BYTE = 1;
    private static final int TAG_SHORT = 2;
    private static final int TAG_INT = 3;
    private static final int TAG_LONG = 4;
    private static final int TAG_FLOAT = 5;
    private static final int TAG_DOUBLE = 6;
    private static final int TAG_BYTE_ARRAY = 7;
    private static final int TAG_STRING = 8;
    private static final int TAG_LIST = 9;
    private static final int TAG_COMPOUND = 10;
    private static final int TAG_INT_ARRAY = 11;
    private static final int TAG_LONG_ARRAY = 12;

    private static final Set<String> VISUAL_BLOCK_ENTITY_SUFFIXES = Set.of(
            "banner",
            "sign",
            "hanging_sign",
            "skull",
            "head",
            "bed",
            "decorated_pot",
            "conduit",
            "enchanting_table",
            "campfire",
            "soul_campfire",
            "lectern",
            "bell",
            "spawner",
            "mob_spawner",
            "trial_spawner",
            "vault",
            "end_portal",
            "end_gateway",
            "chest",
            "trapped_chest",
            "ender_chest",
            "shulker_box",
            "piston",
            "brushable_block",
            "suspicious_sand",
            "suspicious_gravel",
            "shelf"
    );

    record Result(int entityCount, int visualBlockEntityCount) {
        boolean needsClientEngine() {
            return entityCount > 0 || visualBlockEntityCount > 0;
        }
    }

    private LitematicEntityProbe() {}

    static Result inspect(byte[] schematic) {
        if (schematic == null || schematic.length < 3) return new Result(0, 0);
        try (InputStream opened = open(schematic); DataInputStream in = new DataInputStream(opened)) {
            int rootType = in.readUnsignedByte();
            if (rootType != TAG_COMPOUND) return new Result(0, 0);
            in.readUTF();
            Counter counter = new Counter();
            readRootCompound(in, counter);
            return new Result(counter.entities, counter.visualBlockEntities);
        } catch (IOException | RuntimeException error) {
            return new Result(0, 0);
        }
    }

    private static InputStream open(byte[] data) throws IOException {
        if (data.length >= 2 && (data[0] & 0xFF) == 0x1F && (data[1] & 0xFF) == 0x8B) {
            return new BufferedInputStream(new GZIPInputStream(new ByteArrayInputStream(data)));
        }
        return new BufferedInputStream(new ByteArrayInputStream(data));
    }

    private static void readRootCompound(DataInputStream in, Counter counter) throws IOException {
        while (true) {
            int type = in.readUnsignedByte();
            if (type == TAG_END) return;
            String name = in.readUTF();
            if ("Regions".equals(name) && type == TAG_COMPOUND) {
                readRegionsCompound(in, counter);
            } else {
                skipPayload(in, type);
            }
        }
    }

    private static void readRegionsCompound(DataInputStream in, Counter counter) throws IOException {
        while (true) {
            int type = in.readUnsignedByte();
            if (type == TAG_END) return;
            in.readUTF();
            if (type == TAG_COMPOUND) {
                readSingleRegion(in, counter);
            } else {
                skipPayload(in, type);
            }
        }
    }

    private static void readSingleRegion(DataInputStream in, Counter counter) throws IOException {
        while (true) {
            int type = in.readUnsignedByte();
            if (type == TAG_END) return;
            String name = in.readUTF();
            if ("Entities".equals(name) && type == TAG_LIST) {
                int elemType = in.readUnsignedByte();
                int length = Math.max(0, in.readInt());
                if (elemType != TAG_END) counter.entities += length;
                for (int i = 0; i < length; i++) skipPayload(in, elemType);
            } else if ("TileEntities".equals(name) && type == TAG_LIST) {
                int elemType = in.readUnsignedByte();
                int length = Math.max(0, in.readInt());
                for (int i = 0; i < length; i++) {
                    if (elemType == TAG_COMPOUND) {
                        String id = readTileEntityIdAndSkip(in);
                        if (isVisualBlockEntity(id)) counter.visualBlockEntities++;
                    } else {
                        skipPayload(in, elemType);
                    }
                }
            } else {
                skipPayload(in, type);
            }
        }
    }

    private static String readTileEntityIdAndSkip(DataInputStream in) throws IOException {
        String id = "";
        while (true) {
            int type = in.readUnsignedByte();
            if (type == TAG_END) return id;
            String name = in.readUTF();
            if (("id".equals(name) || "Id".equals(name)) && type == TAG_STRING) {
                id = in.readUTF();
            } else {
                skipPayload(in, type);
            }
        }
    }

    static boolean isVisualBlockEntity(String rawId) {
        if (rawId == null || rawId.isBlank()) return false;
        String id = rawId.trim().toLowerCase(Locale.ROOT);
        int colon = id.indexOf(':');
        String path = colon >= 0 ? id.substring(colon + 1) : id;
        if (VISUAL_BLOCK_ENTITY_SUFFIXES.contains(path)) return true;
        for (String suffix : VISUAL_BLOCK_ENTITY_SUFFIXES) {
            if (path.endsWith("_" + suffix)) return true;
        }
        return false;
    }

    private static void skipPayload(DataInputStream in, int type) throws IOException {
        switch (type) {
            case TAG_END -> {}
            case TAG_BYTE -> in.readByte();
            case TAG_SHORT -> in.readShort();
            case TAG_INT, TAG_FLOAT -> in.readInt();
            case TAG_LONG, TAG_DOUBLE -> in.readLong();
            case TAG_BYTE_ARRAY -> skipBytesExact(in, Math.max(0, in.readInt()));
            case TAG_STRING -> in.readUTF();
            case TAG_LIST -> {
                int elemType = in.readUnsignedByte();
                int count = Math.max(0, in.readInt());
                for (int i = 0; i < count; i++) skipPayload(in, elemType);
            }
            case TAG_COMPOUND -> {
                while (true) {
                    int child = in.readUnsignedByte();
                    if (child == TAG_END) return;
                    in.readUTF();
                    skipPayload(in, child);
                }
            }
            case TAG_INT_ARRAY -> skipBytesExact(in, Math.max(0L, (long) in.readInt()) * 4L);
            case TAG_LONG_ARRAY -> skipBytesExact(in, Math.max(0L, (long) in.readInt()) * 8L);
            default -> throw new IOException("Unsupported NBT tag type: " + type);
        }
    }

    private static void skipBytesExact(DataInputStream in, long count) throws IOException {
        long remaining = count;
        while (remaining > 0) {
            long skipped = in.skip(remaining);
            if (skipped > 0) {
                remaining -= skipped;
            } else {
                if (in.read() < 0) throw new EOFException();
                remaining--;
            }
        }
    }

    private static final class Counter {
        int entities;
        int visualBlockEntities;
    }
}
