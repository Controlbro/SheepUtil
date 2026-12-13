package com.sheeputil.invsee;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Minimal, lossless reader/writer for Minecraft's binary NBT format (used for offline player files).
 * Compounds are LinkedHashMaps, lists are {@link NbtList}, numbers keep their exact Java type.
 */
public final class Nbt {

    public static final class NbtList {
        public byte elementType;
        public final List<Object> items = new ArrayList<>();

        public NbtList(byte elementType) {
            this.elementType = elementType;
        }
    }

    private Nbt() {
    }

    public static Map<String, Object> readCompressed(InputStream raw) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(raw)))) {
            byte type = in.readByte();
            if (type != 10) throw new IOException("Root tag is not a compound (type " + type + ")");
            in.readUTF();
            return readCompound(in, 0);
        }
    }

    public static Map<String, Object> readCompressed(byte[] bytes) throws IOException {
        return readCompressed(new ByteArrayInputStream(bytes));
    }

    public static void writeCompressed(Map<String, Object> root, OutputStream raw) throws IOException {
        GZIPOutputStream gz = new GZIPOutputStream(raw);
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(gz));
        out.writeByte(10);
        out.writeUTF("");
        writeCompound(out, root);
        out.flush();
        gz.finish();
        out.flush();
    }

    public static byte[] writeCompressed(Map<String, Object> root) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        writeCompressed(root, bos);
        return bos.toByteArray();
    }

    private static Map<String, Object> readCompound(DataInputStream in, int depth) throws IOException {
        if (depth > 512) throw new IOException("NBT too deep");
        Map<String, Object> map = new LinkedHashMap<>();
        while (true) {
            byte type = in.readByte();
            if (type == 0) return map;
            String name = in.readUTF();
            map.put(name, readPayload(in, type, depth + 1));
        }
    }

    private static Object readPayload(DataInputStream in, byte type, int depth) throws IOException {
        switch (type) {
            case 1: return in.readByte();
            case 2: return in.readShort();
            case 3: return in.readInt();
            case 4: return in.readLong();
            case 5: return in.readFloat();
            case 6: return in.readDouble();
            case 7: {
                byte[] b = new byte[checkLen(in.readInt())];
                in.readFully(b);
                return b;
            }
            case 8: return in.readUTF();
            case 9: {
                byte et = in.readByte();
                int len = checkLen(in.readInt());
                NbtList list = new NbtList(et);
                for (int i = 0; i < len; i++) list.items.add(readPayload(in, et, depth + 1));
                return list;
            }
            case 10: return readCompound(in, depth);
            case 11: {
                int[] a = new int[checkLen(in.readInt())];
                for (int i = 0; i < a.length; i++) a[i] = in.readInt();
                return a;
            }
            case 12: {
                long[] a = new long[checkLen(in.readInt())];
                for (int i = 0; i < a.length; i++) a[i] = in.readLong();
                return a;
            }
            default: throw new IOException("Unknown NBT tag type " + type);
        }
    }

    private static int checkLen(int len) throws IOException {
        if (len < 0 || len > 64 * 1024 * 1024) throw new IOException("Bad NBT length " + len);
        return len;
    }

    @SuppressWarnings("unchecked")
    private static void writeCompound(DataOutputStream out, Map<String, Object> map) throws IOException {
        for (Map.Entry<String, Object> e : map.entrySet()) {
            byte type = typeOf(e.getValue());
            out.writeByte(type);
            out.writeUTF(e.getKey());
            writePayload(out, e.getValue());
        }
        out.writeByte(0);
    }

    @SuppressWarnings("unchecked")
    private static void writePayload(DataOutputStream out, Object v) throws IOException {
        if (v instanceof Byte b) out.writeByte(b);
        else if (v instanceof Short s) out.writeShort(s);
        else if (v instanceof Integer i) out.writeInt(i);
        else if (v instanceof Long l) out.writeLong(l);
        else if (v instanceof Float f) out.writeFloat(f);
        else if (v instanceof Double d) out.writeDouble(d);
        else if (v instanceof byte[] b) {
            out.writeInt(b.length);
            out.write(b);
        } else if (v instanceof String s) out.writeUTF(s);
        else if (v instanceof NbtList list) {
            byte et = list.items.isEmpty() ? (list.elementType == 0 ? 0 : list.elementType) : typeOf(list.items.getFirst());
            out.writeByte(et);
            out.writeInt(list.items.size());
            for (Object o : list.items) writePayload(out, o);
        } else if (v instanceof Map<?, ?> m) writeCompound(out, (Map<String, Object>) m);
        else if (v instanceof int[] a) {
            out.writeInt(a.length);
            for (int i : a) out.writeInt(i);
        } else if (v instanceof long[] a) {
            out.writeInt(a.length);
            for (long l : a) out.writeLong(l);
        } else throw new IOException("Cannot write NBT value of type " + (v == null ? "null" : v.getClass()));
    }

    private static byte typeOf(Object v) throws IOException {
        if (v instanceof Byte) return 1;
        if (v instanceof Short) return 2;
        if (v instanceof Integer) return 3;
        if (v instanceof Long) return 4;
        if (v instanceof Float) return 5;
        if (v instanceof Double) return 6;
        if (v instanceof byte[]) return 7;
        if (v instanceof String) return 8;
        if (v instanceof NbtList) return 9;
        if (v instanceof Map) return 10;
        if (v instanceof int[]) return 11;
        if (v instanceof long[]) return 12;
        throw new IOException("Unknown NBT value type " + (v == null ? "null" : v.getClass()));
    }
}
