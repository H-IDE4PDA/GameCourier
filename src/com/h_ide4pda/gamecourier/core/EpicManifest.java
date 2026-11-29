package com.h_ide4pda.gamecourier.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Epic Games build manifest (binary or JSON), ported from Legendary (GPL-3.0, github.com/legendary-gl/legendary). */
public final class EpicManifest {
    private static final int HEADER_MAGIC = 0x44BEC00C;

    public static final class ChunkInfo {
        public int[] guid = new int[4];
        public long hash;
        public byte[] sha;
        public int group;
        public long windowSize;
        public long fileSize;
        public int[] secretGuid;
        public byte[] encryptionTag;
        String key;

        /** Same key format for chunk infos and file parts. */
        public String key() {
            if (key == null) key = guidHex(guid);
            return key;
        }

        /** Path relative to the CDN base URL, as Legendary's ChunkInfo.path. */
        public String path(int manifestVersion) {
            if (manifestVersion >= 22) {
                boolean plain = secretGuid == null || (secretGuid[0] == 0 && secretGuid[1] == 0 && secretGuid[2] == 0 && secretGuid[3] == 0);
                String secret = plain ? "plain" : b64(le32s(secretGuid));
                String hashB64 = b64(le64(hash));
                return chunkDir(manifestVersion) + "/" + secret + "/" + String.format(Locale.US, "%02d", group) + "/" + hashB64 + "_" + b64(le32s(guid)) + ".chunk";
            }
            return chunkDir(manifestVersion) + "/" + String.format(Locale.US, "%02d", group) + "/"
                    + String.format(Locale.US, "%016X", hash) + "_" + guidHex(guid) + ".chunk";
        }
    }

    public static final class Part {
        public int[] guid = new int[4];
        public long offset, size, fileOffset;
        String key;
        public String key() { if (key == null) key = guidHex(guid); return key; }
    }

    public static final class FileEntry {
        public String name = "";
        public String symlinkTarget = "";
        public byte[] sha;
        public int flags;
        public final List<String> installTags = new ArrayList<>();
        public final List<Part> parts = new ArrayList<>();
        public long size;
    }

    public int version;            // header version
    public int featureLevel;       // used for the chunk layout and paths
    public boolean encrypted;
    public int[] secretGuid;
    public byte[] encryptionTag;
    public String appName = "", buildVersion = "", launchExe = "", launchCommand = "";
    public final List<ChunkInfo> chunks = new ArrayList<>();
    public final Map<String, ChunkInfo> chunkByKey = new HashMap<>();
    public final List<FileEntry> files = new ArrayList<>();
    public final Map<String, String> customFields = new LinkedHashMap<>();
    private byte[] encIv, encCiphertext;
    private boolean encCompressed;

    // ------------------------------------------------------------------ parse

    public static EpicManifest parse(byte[] data) throws IOException {
        if (data.length > 0 && data[0] == '{') return parseJson(new String(data, StandardCharsets.UTF_8));
        return parseBinary(data);
    }

    private static EpicManifest parseBinary(byte[] data) throws IOException {
        Reader h = new Reader(data, 0);
        if (h.u32() != (HEADER_MAGIC & 0xFFFFFFFFL)) throw new IOException("Epic manifest: no header magic");
        EpicManifest m = new EpicManifest();
        int headerSize = (int) h.u32();
        long sizeUncompressed = h.u32();
        h.u32(); // size compressed
        byte[] sha = h.bytes(20);
        int storedAs = h.u8();
        m.version = (int) h.u32();
        if (m.version >= 22) {
            m.secretGuid = h.guid();
            m.encryptionTag = h.bytes(16);
        }
        byte[] body = new byte[data.length - headerSize];
        System.arraycopy(data, headerSize, body, 0, body.length);
        if ((storedAs & 1) != 0) {
            body = inflate(body, (int) sizeUncompressed);
            if (!java.util.Arrays.equals(sha1(body), sha)) throw new IOException("Epic manifest: hash does not match");
        }
        m.encrypted = (storedAs & 2) != 0;
        Reader r = new Reader(body, 0);

        // meta
        int metaStart = r.p;
        long metaSize = r.u32();
        int dataVersion = r.u8();
        m.featureLevel = (int) r.u32();
        r.u8(); // is_file_data
        r.u32(); // app id
        m.appName = r.fstring();
        m.buildVersion = r.fstring();
        m.launchExe = r.fstring();
        m.launchCommand = r.fstring();
        long prereqs = r.u32();
        for (long i = 0; i < prereqs; i++) r.fstring();
        r.fstring(); r.fstring(); r.fstring(); // prereq name/path/args
        r.p = metaStart + (int) metaSize;

        // chunk data list
        int cdlStart = r.p;
        long cdlSize = r.u32();
        r.u8(); // version
        int count = (int) r.u32();
        for (int i = 0; i < count; i++) m.chunks.add(new ChunkInfo());
        for (ChunkInfo c : m.chunks) c.guid = r.guid();
        for (ChunkInfo c : m.chunks) c.hash = r.u64();
        for (ChunkInfo c : m.chunks) c.sha = r.bytes(20);
        for (ChunkInfo c : m.chunks) c.group = r.u8();
        for (ChunkInfo c : m.chunks) c.windowSize = r.u32();
        for (ChunkInfo c : m.chunks) c.fileSize = r.u64();
        if (m.featureLevel >= 22) {
            for (ChunkInfo c : m.chunks) c.secretGuid = r.guid();
            for (ChunkInfo c : m.chunks) r.u32(); // window size compressed
            for (ChunkInfo c : m.chunks) c.encryptionTag = r.bytes(16);
        }
        r.p = cdlStart + (int) cdlSize;

        // file manifest list
        int fmlStart = r.p;
        long fmlSize = r.u32();
        int fmlVersion = r.u8();
        int fc = (int) r.u32();
        for (int i = 0; i < fc; i++) m.files.add(new FileEntry());
        for (FileEntry f : m.files) f.name = r.fstring();
        for (FileEntry f : m.files) f.symlinkTarget = r.fstring();
        for (FileEntry f : m.files) f.sha = r.bytes(20);
        for (FileEntry f : m.files) f.flags = r.u8();
        for (FileEntry f : m.files) {
            long n = r.u32();
            for (long i = 0; i < n; i++) f.installTags.add(r.fstring());
        }
        for (FileEntry f : m.files) {
            long n = r.u32();
            long off = 0;
            for (long i = 0; i < n; i++) {
                int start = r.p;
                long sz = r.u32();
                Part p = new Part();
                p.guid = r.guid();
                p.offset = r.u32();
                p.size = r.u32();
                p.fileOffset = off;
                off += p.size;
                f.parts.add(p);
                if (sz > 0) r.p = start + (int) sz;
            }
            f.size = off;
        }
        if (fmlVersion >= 1) {
            for (FileEntry f : m.files) if (r.u32() != 0) r.bytes(16);
            for (FileEntry f : m.files) r.fstring(); // mime type
        }
        if (fmlVersion >= 2) for (FileEntry f : m.files) r.bytes(32);
        r.p = fmlStart + (int) fmlSize;

        // custom fields
        if (r.p + 9 <= body.length) {
            int cfStart = r.p;
            long cfSize = r.u32();
            r.u8();
            int cc = (int) r.u32();
            List<String> keys = new ArrayList<>();
            for (int i = 0; i < cc; i++) keys.add(r.fstring());
            for (int i = 0; i < cc; i++) m.customFields.put(keys.get(i), r.fstring());
            r.p = cfStart + (int) cfSize;
        }

        // encrypted data (feature level 24+)
        if (m.encrypted && m.featureLevel >= 24) {
            int edStart = r.p;
            long edSize = r.u32();
            r.u8(); // version
            r.u32(); // cipher size
            int hStart = r.p;
            long hSize = r.u32();
            r.u32(); // header version
            int edStored = r.u8();
            r.u32(); r.u32(); // sizes
            int ivLen = (int) r.u32();
            m.encIv = r.bytes(ivLen);
            r.p = hStart + (int) hSize;
            int ctLen = (int) r.u32();
            m.encCiphertext = r.bytes(ctLen);
            m.encCompressed = (edStored & 1) != 0;
            r.p = edStart + (int) edSize;
        }
        m.index();
        return m;
    }

    /** Decrypts names and launch data of encrypted manifests with the secrets from the manifest API. */
    public void decrypt(Map<String, String> secrets) throws IOException {
        if (!encrypted) return;
        if (encCiphertext == null) throw new IOException("Encrypted Epic manifest without encrypted data");
        String key = secrets.get(guidHex(secretGuid));
        if (key == null) throw new IOException("No key for the encrypted Epic manifest");
        byte[] plain = gcmDecrypt(hexBytes(key), encIv, encCiphertext, encryptionTag);
        if (encCompressed) plain = inflate(plain, -1);
        Reader r = new Reader(plain, 0);
        launchExe = r.fstring();
        launchCommand = r.fstring();
        long n = r.u32();
        for (long i = 0; i < n; i++) r.fstring();
        for (int i = 0; i < 5; i++) r.fstring(); // prereq name/path/args, uninstall path/args
        for (FileEntry f : files) {
            f.name = r.fstring();
            f.symlinkTarget = r.fstring();
        }
        encrypted = false;
    }

    private void index() {
        chunkByKey.clear();
        for (ChunkInfo c : chunks) chunkByKey.put(c.key(), c);
    }

    // ------------------------------------------------------------------- JSON

    private static EpicManifest parseJson(String text) throws IOException {
        Object root;
        try { root = Json.parse(text); } catch (RuntimeException e) { throw new IOException("Epic JSON manifest unreadable: " + e.getMessage()); }
        @SuppressWarnings("unchecked") Map<String, Object> j = (Map<String, Object>) root;
        EpicManifest m = new EpicManifest();
        m.version = (int) blob(str(j.get("ManifestFileVersion"), "013000000000"));
        m.featureLevel = m.version;
        m.appName = str(j.get("AppNameString"), "");
        m.buildVersion = str(j.get("BuildVersionString"), "");
        m.launchExe = str(j.get("LaunchExeString"), "");
        m.launchCommand = str(j.get("LaunchCommand"), "");
        Map<String, Object> cfl = map(j.get("ChunkFilesizeList")), chl = map(j.get("ChunkHashList")),
                csl = map(j.get("ChunkShaList")), dgl = map(j.get("DataGroupList"));
        for (String g : cfl.keySet()) {
            ChunkInfo c = new ChunkInfo();
            c.guid = guidFromJson(g);
            c.fileSize = blob(str(cfl.get(g), "0"));
            c.hash = blob(str(chl.get(g), "0"));
            c.sha = csl.containsKey(g) ? hexBytes(str(csl.get(g), "")) : null;
            c.group = (int) blob(str(dgl.get(g), "0"));
            c.windowSize = 1024 * 1024;
            m.chunks.add(c);
        }
        Object fl = j.get("FileManifestList");
        if (fl instanceof List) {
            for (Object o : (List<?>) fl) {
                Map<String, Object> fj = map(o);
                FileEntry f = new FileEntry();
                f.name = str(fj.get("Filename"), "");
                Object tags = fj.get("InstallTags");
                if (tags instanceof List) for (Object t : (List<?>) tags) f.installTags.add(String.valueOf(t));
                long off = 0;
                Object parts = fj.get("FileChunkParts");
                if (parts instanceof List) {
                    for (Object po : (List<?>) parts) {
                        Map<String, Object> pj = map(po);
                        Part p = new Part();
                        p.guid = guidFromJson(str(pj.get("Guid"), ""));
                        p.offset = blob(str(pj.get("Offset"), "0"));
                        p.size = blob(str(pj.get("Size"), "0"));
                        p.fileOffset = off;
                        off += p.size;
                        f.parts.add(p);
                    }
                }
                f.size = off;
                m.files.add(f);
            }
        }
        m.index();
        return m;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object o) { return o instanceof Map ? (Map<String, Object>) o : new LinkedHashMap<String, Object>(); }

    private static String str(Object o, String def) { return o == null ? def : String.valueOf(o); }

    /** JSON manifests store numbers as concatenated %03d bytes, little endian. */
    static long blob(String s) {
        long num = 0;
        int shift = 0;
        for (int i = 0; i + 3 <= s.length(); i += 3) {
            num += Long.parseLong(s.substring(i, i + 3)) << shift;
            shift += 8;
        }
        return num;
    }

    private static int[] guidFromJson(String hex) throws IOException {
        byte[] b = hexBytes(hex);
        if (b.length != 16) throw new IOException("Bad GUID in Epic manifest: " + hex);
        int[] g = new int[4];
        for (int i = 0; i < 4; i++) g[i] = ((b[4 * i] & 0xFF) << 24) | ((b[4 * i + 1] & 0xFF) << 16) | ((b[4 * i + 2] & 0xFF) << 8) | (b[4 * i + 3] & 0xFF);
        return g;
    }

    // ---------------------------------------------------------------- helpers

    public long installSize() {
        long s = 0;
        for (FileEntry f : files) s += f.size;
        return s;
    }

    public long downloadSize() {
        long s = 0;
        java.util.Set<String> used = new java.util.HashSet<>();
        for (FileEntry f : files) for (Part p : f.parts) used.add(p.key());
        for (String k : used) { ChunkInfo c = chunkByKey.get(k); if (c != null) s += c.fileSize; }
        return s;
    }

    static String chunkDir(int v) {
        if (v >= 22) return "ChunksV5";
        if (v >= 15) return "ChunksV4";
        if (v >= 6) return "ChunksV3";
        if (v >= 3) return "ChunksV2";
        return "Chunks";
    }

    static String guidHex(int[] g) {
        return String.format(Locale.US, "%08X%08X%08X%08X", g[0], g[1], g[2], g[3]);
    }

    static byte[] le32s(int[] v) {
        byte[] b = new byte[v.length * 4];
        for (int i = 0; i < v.length; i++) for (int k = 0; k < 4; k++) b[4 * i + k] = (byte) (v[i] >>> (8 * k));
        return b;
    }

    static byte[] le64(long v) {
        byte[] b = new byte[8];
        for (int k = 0; k < 8; k++) b[k] = (byte) (v >>> (8 * k));
        return b;
    }

    static String b64(byte[] b) {
        String s = Base64.getUrlEncoder().encodeToString(b);
        int e = s.length();
        while (e > 0 && s.charAt(e - 1) == '=') e--;
        return s.substring(0, e);
    }

    static byte[] hexBytes(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }

    static byte[] sha1(byte[] d) {
        try { return MessageDigest.getInstance("SHA-1").digest(d); } catch (Exception e) { throw new RuntimeException(e); }
    }

    static byte[] inflate(byte[] in, int expected) throws IOException {
        Inflater inf = new Inflater();
        inf.setInput(in);
        ByteArrayOutputStream o = new ByteArrayOutputStream(expected > 0 ? expected : in.length * 3);
        byte[] buf = new byte[65536];
        try {
            while (!inf.finished()) {
                int n = inf.inflate(buf);
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) throw new IOException("zlib data truncated");
                o.write(buf, 0, n);
            }
        } catch (DataFormatException e) {
            throw new IOException("zlib: " + e.getMessage());
        } finally {
            inf.end();
        }
        return o.toByteArray();
    }

    static byte[] gcmDecrypt(byte[] key, byte[] iv, byte[] ciphertext, byte[] tag) throws IOException {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            c.update(ciphertext);
            return c.doFinal(tag);
        } catch (Exception e) {
            throw new IOException("AES-GCM decryption failed: " + e.getMessage(), e);
        }
    }

    /** Little-endian reader with Unreal's FString format. */
    static final class Reader {
        final byte[] d;
        int p;
        Reader(byte[] d, int p) { this.d = d; this.p = p; }
        void need(int n) throws IOException { if (p + n > d.length || p < 0) throw new IOException("Epic data truncated at " + p); }
        int u8() throws IOException { need(1); return d[p++] & 0xFF; }
        long u32() throws IOException { need(4); long v = (d[p] & 0xFFL) | ((d[p + 1] & 0xFFL) << 8) | ((d[p + 2] & 0xFFL) << 16) | ((d[p + 3] & 0xFFL) << 24); p += 4; return v; }
        int i32() throws IOException { return (int) u32(); }
        long u64() throws IOException { need(8); long v = 0; for (int i = 0; i < 8; i++) v |= (d[p + i] & 0xFFL) << (8 * i); p += 8; return v; }
        byte[] bytes(int n) throws IOException { need(n); byte[] b = new byte[n]; System.arraycopy(d, p, b, 0, n); p += n; return b; }
        int[] guid() throws IOException { return new int[]{i32(), i32(), i32(), i32()}; }
        String fstring() throws IOException {
            int len = i32();
            if (len < 0) {
                int bytes = -len * 2;
                need(bytes);
                String s = new String(d, p, bytes - 2, StandardCharsets.UTF_16LE);
                p += bytes;
                return s;
            } else if (len > 0) {
                need(len);
                String s = new String(d, p, len - 1, StandardCharsets.UTF_8);
                p += len;
                return s;
            }
            return "";
        }
    }
}
