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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Pure-Java Litematica NBT format converter between V6 and V7 without needing a running Minecraft client.
 */
final class LitematicVersionConverter {
    private static final int V6_DATA_VERSION = 3700; // Minecraft 1.20.4
    private static final int V7_DATA_VERSION = 3955; // Minecraft 1.21.1

    private record TypedValue(int type, Object value) {}
    private record ListValue(int elementType, List<Object> items) {}

    private LitematicVersionConverter() {}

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
        map.put("Version", new TypedValue(3, targetVersion));
        map.put("SubVersion", new TypedValue(3, 1));
        int dataVersion = targetVersion == 6 ? V6_DATA_VERSION : V7_DATA_VERSION;
        TypedValue existingDataVersion = map.get("MinecraftDataVersion");
        if (targetVersion == 7 && existingDataVersion != null && existingDataVersion.value() instanceof Number n && n.intValue() >= V7_DATA_VERSION) {
            dataVersion = n.intValue();
        }
        map.put("MinecraftDataVersion", new TypedValue(3, dataVersion));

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
