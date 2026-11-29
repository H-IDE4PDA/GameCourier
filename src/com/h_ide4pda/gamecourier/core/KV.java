package com.h_ide4pda.gamecourier.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Valve KeyValues tree with text (VDF) and binary readers. */
public final class KV {
    public final String name;
    public String value;
    public final List<KV> children = new ArrayList<>();

    public static final KV INVALID = new KV("<invalid>", null);

    public KV(String name, String value) { this.name = name; this.value = value; }

    public boolean valid() { return this != INVALID; }

    /** Case-insensitive child lookup; returns INVALID when absent so lookups can be chained. */
    public KV get(String key) {
        for (KV c : children) if (c.name.equalsIgnoreCase(key)) return c;
        return INVALID;
    }

    public String str(String key) { KV c = get(key); return c.valid() ? c.value : null; }

    public long num(String key, long def) {
        String s = str(key);
        if (s == null) return def;
        try { return Long.parseLong(s.trim()); } catch (NumberFormatException e) { return def; }
    }

    public boolean bool(String key) {
        String s = str(key);
        return s != null && (s.equals("1") || s.equalsIgnoreCase("true"));
    }

    public List<KV> list() { return Collections.unmodifiableList(children); }

    // ------------------------------------------------------------------ text

    public static KV parseText(byte[] data) throws IOException {
        int len = data.length;
        while (len > 0 && data[len - 1] == 0) len--;
        String s = new String(data, 0, len, StandardCharsets.UTF_8);
        if (s.startsWith("﻿")) s = s.substring(1);
        TextParser p = new TextParser(s);
        String rootName = p.next();
        if (rootName == null) throw new IOException("KeyValues: empty text");
        String brace = p.next();
        if (!"{".equals(brace) || p.lastWasQuoted) throw new IOException("KeyValues: expected '{' after root key");
        KV root = new KV(rootName, null);
        p.readChildren(root);
        return root;
    }

    private static final class TextParser {
        final String s;
        int p;
        boolean lastWasQuoted;
        TextParser(String s) { this.s = s; }

        String next() throws IOException {
            while (true) {
                while (p < s.length() && Character.isWhitespace(s.charAt(p))) p++;
                if (p >= s.length()) return null;
                if (s.startsWith("//", p)) {
                    while (p < s.length() && s.charAt(p) != '\n') p++;
                    continue;
                }
                break;
            }
            char c = s.charAt(p);
            lastWasQuoted = false;
            if (c == '{' || c == '}') { p++; return String.valueOf(c); }
            if (c == '"') {
                lastWasQuoted = true;
                p++;
                StringBuilder b = new StringBuilder();
                while (p < s.length()) {
                    char ch = s.charAt(p++);
                    if (ch == '"') return b.toString();
                    if (ch == '\\' && p < s.length()) {
                        char e = s.charAt(p++);
                        switch (e) {
                            case 'n': b.append('\n'); break;
                            case 't': b.append('\t'); break;
                            case '\\': b.append('\\'); break;
                            case '"': b.append('"'); break;
                            default: b.append('\\').append(e);
                        }
                    } else b.append(ch);
                }
                throw new IOException("KeyValues: unterminated string");
            }
            if (c == '[') { // conditional like [$WIN32]
                int e = s.indexOf(']', p);
                if (e < 0) throw new IOException("KeyValues: unterminated conditional");
                String r = s.substring(p, e + 1);
                p = e + 1;
                return r;
            }
            int st = p;
            while (p < s.length() && !Character.isWhitespace(s.charAt(p)) && s.charAt(p) != '{' && s.charAt(p) != '}' && s.charAt(p) != '"') p++;
            return s.substring(st, p);
        }

        void readChildren(KV parent) throws IOException {
            while (true) {
                String key = next();
                if (key == null) throw new IOException("KeyValues: unexpected end of text");
                if (key.equals("}") && !lastWasQuoted) return;
                if (key.startsWith("[") && !lastWasQuoted) continue;
                String v = next();
                if (v == null) throw new IOException("KeyValues: unexpected end after key " + key);
                if (v.startsWith("[") && !lastWasQuoted) v = next();
                if (v == null) throw new IOException("KeyValues: unexpected end after key " + key);
                if (v.equals("{") && !lastWasQuoted) {
                    KV child = new KV(key, null);
                    readChildren(child);
                    parent.children.add(child);
                } else {
                    parent.children.add(new KV(key, v));
                }
            }
        }
    }

    // ---------------------------------------------------------------- binary

    /** Reads binary KeyValues starting at offset (PICS package buffers start after a 4-byte format field). */
    public static KV parseBinary(byte[] d, int offset) throws IOException {
        int[] pos = {offset};
        KV root = new KV("root", null);
        readBinary(d, pos, root);
        if (root.children.size() == 1 && root.children.get(0).value == null) return root.children.get(0);
        return root;
    }

    private static void readBinary(byte[] d, int[] pos, KV parent) throws IOException {
        while (true) {
            if (pos[0] >= d.length) return;
            int type = d[pos[0]++] & 0xFF;
            if (type == 8 || type == 11) return;
            String name = readZ(d, pos);
            switch (type) {
                case 0: {
                    KV c = new KV(name, null);
                    readBinary(d, pos, c);
                    parent.children.add(c);
                    break;
                }
                case 1: parent.children.add(new KV(name, readZ(d, pos))); break;
                case 2: case 4: case 6:
                    parent.children.add(new KV(name, Integer.toString((int) le(d, pos, 4)))); break;
                case 3:
                    parent.children.add(new KV(name, Float.toString(Float.intBitsToFloat((int) le(d, pos, 4))))); break;
                case 7:
                    parent.children.add(new KV(name, Long.toUnsignedString(le(d, pos, 8)))); break;
                case 10:
                    parent.children.add(new KV(name, Long.toString(le(d, pos, 8)))); break;
                default:
                    throw new IOException("KeyValues: unsupported binary type " + type);
            }
        }
    }

    private static long le(byte[] d, int[] pos, int n) throws IOException {
        if (pos[0] + n > d.length) throw new IOException("KeyValues: truncated");
        long v = 0;
        for (int i = 0; i < n; i++) v |= (long) (d[pos[0] + i] & 0xFF) << (8 * i);
        pos[0] += n;
        return v;
    }

    private static String readZ(byte[] d, int[] pos) throws IOException {
        int st = pos[0];
        while (pos[0] < d.length && d[pos[0]] != 0) pos[0]++;
        if (pos[0] >= d.length) throw new IOException("KeyValues: unterminated string");
        String s = new String(d, st, pos[0] - st, StandardCharsets.UTF_8);
        pos[0]++;
        return s;
    }

    // ------------------------------------------------------------- writing

    /** Writes this tree as text VDF (used for appmanifest_*.acf). */
    public String toText() {
        StringBuilder b = new StringBuilder();
        write(b, 0);
        return b.toString();
    }

    private void write(StringBuilder b, int indent) {
        tabs(b, indent);
        b.append('"').append(esc(name)).append("\"\n");
        tabs(b, indent);
        b.append("{\n");
        for (KV c : children) {
            if (c.value == null) c.write(b, indent + 1);
            else {
                tabs(b, indent + 1);
                b.append('"').append(esc(c.name)).append("\"\t\t\"").append(esc(c.value)).append("\"\n");
            }
        }
        tabs(b, indent);
        b.append("}\n");
    }

    private static void tabs(StringBuilder b, int n) { for (int i = 0; i < n; i++) b.append('\t'); }

    private static String esc(String s) { return s.replace("\\", "\\\\").replace("\"", "\\\""); }

    public KV add(String key, String val) { children.add(new KV(key, val)); return this; }

    public KV addSection(String key) { KV c = new KV(key, null); children.add(c); return c; }
}
