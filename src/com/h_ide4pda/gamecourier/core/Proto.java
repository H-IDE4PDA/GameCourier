package com.h_ide4pda.gamecourier.core;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Minimal protobuf encoder/decoder: enough for the Steam messages this app uses. */
public final class Proto {
    private Proto() {}

    /** Builds a protobuf message field by field. */
    public static final class Writer {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        private void rawVarint(long v) {
            while ((v & ~0x7FL) != 0) {
                out.write((int) ((v & 0x7F) | 0x80));
                v >>>= 7;
            }
            out.write((int) v);
        }

        private void tag(int field, int wire) { rawVarint(((long) field << 3) | wire); }

        public Writer varint(int field, long v) { tag(field, 0); rawVarint(v); return this; }
        /** int32 fields encode negative numbers as 10-byte varints. */
        public Writer int32(int field, int v) { return varint(field, (long) v); }
        public Writer uint32(int field, long v) { return varint(field, v & 0xFFFFFFFFL); }
        public Writer bool(int field, boolean v) { return varint(field, v ? 1 : 0); }

        public Writer fixed32(int field, int v) {
            tag(field, 5);
            for (int i = 0; i < 4; i++) out.write((v >>> (8 * i)) & 0xFF);
            return this;
        }

        public Writer fixed64(int field, long v) {
            tag(field, 1);
            for (int i = 0; i < 8; i++) out.write((int) ((v >>> (8 * i)) & 0xFF));
            return this;
        }

        public Writer bytes(int field, byte[] b) {
            tag(field, 2);
            rawVarint(b.length);
            out.write(b, 0, b.length);
            return this;
        }

        public Writer string(int field, String s) {
            if (s == null) return this;
            return bytes(field, s.getBytes(StandardCharsets.UTF_8));
        }

        public Writer message(int field, Writer w) { return bytes(field, w.toByteArray()); }

        public byte[] toByteArray() { return out.toByteArray(); }
    }

    /** A decoded message: field number to the list of raw values (Long for numbers, byte[] for length-delimited). */
    public static final class Msg {
        private final Map<Integer, List<Object>> fields = new LinkedHashMap<>();

        public static Msg parse(byte[] data) { return parse(data, 0, data.length); }

        public static Msg parse(byte[] d, int off, int len) {
            Msg m = new Msg();
            int p = off, end = off + len;
            while (p < end) {
                long key = 0; int shift = 0;
                while (true) {
                    if (p >= end) throw new IllegalArgumentException("protobuf: truncated key");
                    int b = d[p++] & 0xFF;
                    key |= (long) (b & 0x7F) << shift;
                    if ((b & 0x80) == 0) break;
                    shift += 7;
                    if (shift > 63) throw new IllegalArgumentException("protobuf: bad varint");
                }
                int field = (int) (key >>> 3), wire = (int) (key & 7);
                Object val;
                switch (wire) {
                    case 0: {
                        long v = 0; shift = 0;
                        while (true) {
                            if (p >= end) throw new IllegalArgumentException("protobuf: truncated varint");
                            int b = d[p++] & 0xFF;
                            v |= (long) (b & 0x7F) << shift;
                            if ((b & 0x80) == 0) break;
                            shift += 7;
                            if (shift > 63) throw new IllegalArgumentException("protobuf: bad varint");
                        }
                        val = v;
                        break;
                    }
                    case 1: {
                        if (p + 8 > end) throw new IllegalArgumentException("protobuf: truncated fixed64");
                        long v = 0;
                        for (int i = 0; i < 8; i++) v |= (long) (d[p + i] & 0xFF) << (8 * i);
                        p += 8;
                        val = v;
                        break;
                    }
                    case 2: {
                        long l = 0; shift = 0;
                        while (true) {
                            if (p >= end) throw new IllegalArgumentException("protobuf: truncated length");
                            int b = d[p++] & 0xFF;
                            l |= (long) (b & 0x7F) << shift;
                            if ((b & 0x80) == 0) break;
                            shift += 7;
                        }
                        if (l < 0 || p + l > end) throw new IllegalArgumentException("protobuf: bad length " + l);
                        byte[] b = new byte[(int) l];
                        System.arraycopy(d, p, b, 0, (int) l);
                        p += (int) l;
                        val = b;
                        break;
                    }
                    case 5: {
                        if (p + 4 > end) throw new IllegalArgumentException("protobuf: truncated fixed32");
                        long v = (d[p] & 0xFFL) | ((d[p + 1] & 0xFFL) << 8) | ((d[p + 2] & 0xFFL) << 16) | ((d[p + 3] & 0xFFL) << 24);
                        p += 4;
                        val = v;
                        break;
                    }
                    default:
                        throw new IllegalArgumentException("protobuf: unsupported wire type " + wire);
                }
                List<Object> list = m.fields.get(field);
                if (list == null) { list = new ArrayList<>(1); m.fields.put(field, list); }
                list.add(val);
            }
            return m;
        }

        public boolean has(int f) { return fields.containsKey(f); }

        private Object first(int f) {
            List<Object> l = fields.get(f);
            return (l == null || l.isEmpty()) ? null : l.get(l.size() - 1);
        }

        public long getLong(int f, long def) {
            Object o = first(f);
            return o instanceof Long ? (Long) o : def;
        }

        /** int32 fields: negative values come back as 64-bit varints, so truncate. */
        public int getInt(int f, int def) {
            Object o = first(f);
            return o instanceof Long ? (int) (long) (Long) o : def;
        }

        public boolean getBool(int f) { return getLong(f, 0) != 0; }

        public float getFloat(int f, float def) {
            Object o = first(f);
            return o instanceof Long ? Float.intBitsToFloat((int) (long) (Long) o) : def;
        }

        public byte[] getBytes(int f) {
            Object o = first(f);
            return o instanceof byte[] ? (byte[]) o : null;
        }

        public String getString(int f) {
            byte[] b = getBytes(f);
            return b == null ? null : new String(b, StandardCharsets.UTF_8);
        }

        public Msg getMsg(int f) {
            byte[] b = getBytes(f);
            return b == null ? null : parse(b);
        }

        public List<Msg> getMsgs(int f) {
            List<Object> l = fields.get(f);
            if (l == null) return Collections.emptyList();
            List<Msg> r = new ArrayList<>(l.size());
            for (Object o : l) if (o instanceof byte[]) r.add(parse((byte[]) o));
            return r;
        }

        /** Repeated numeric field; handles both packed and unpacked encodings. */
        public List<Long> getLongs(int f) {
            List<Object> l = fields.get(f);
            if (l == null) return Collections.emptyList();
            List<Long> r = new ArrayList<>();
            for (Object o : l) {
                if (o instanceof Long) r.add((Long) o);
                else {
                    byte[] b = (byte[]) o;
                    int p = 0;
                    while (p < b.length) {
                        long v = 0; int shift = 0;
                        while (true) {
                            int x = b[p++] & 0xFF;
                            v |= (long) (x & 0x7F) << shift;
                            if ((x & 0x80) == 0) break;
                            shift += 7;
                        }
                        r.add(v);
                    }
                }
            }
            return r;
        }

        public List<String> getStrings(int f) {
            List<Object> l = fields.get(f);
            if (l == null) return Collections.emptyList();
            List<String> r = new ArrayList<>();
            for (Object o : l) if (o instanceof byte[]) r.add(new String((byte[]) o, StandardCharsets.UTF_8));
            return r;
        }
    }
}
