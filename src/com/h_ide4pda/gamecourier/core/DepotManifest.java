package com.h_ide4pda.gamecourier.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Depot manifest (format v5: protobuf payload, metadata and signature sections). */
public final class DepotManifest {
    public static final int FLAG_DIRECTORY = 64;
    public static final int FLAG_SYMLINK = 512;

    private static final int PAYLOAD_MAGIC = 0x71F617D0;
    private static final int METADATA_MAGIC = 0x1F4812BE;
    private static final int SIGNATURE_MAGIC = 0x1B81B817;
    private static final int END_MAGIC = 0x32C415AB;
    private static final int V4_MAGIC = 0x16349781;

    public static final class Chunk {
        public byte[] sha;
        public long crc;
        public long offset;
        public int originalSize;
        public int compressedSize;
    }

    public static final class FileEntry {
        public String name;
        public long size;
        public int flags;
        public byte[] shaContent;
        public String linkTarget;
        public final List<Chunk> chunks = new ArrayList<>();
        public boolean isDirectory() { return (flags & FLAG_DIRECTORY) != 0; }
        public boolean isSymlink() { return (flags & FLAG_SYMLINK) != 0 || (linkTarget != null && !linkTarget.isEmpty()); }
    }

    public int depotId;
    public long gid;
    public long creationTime;
    public boolean filenamesEncrypted;
    public long totalOriginalSize;
    public long totalCompressedSize;
    public long encryptedCrc;
    public final List<FileEntry> files = new ArrayList<>();

    /**
     * The CDN sends the manifest inside a zip archive. When the entry states its size, the manifest is read into one
     * array of exactly that size: a growing buffer would need up to three times the memory (Battlefield 6, about 75 MB).
     */
    public static byte[] unzip(byte[] zip) throws IOException {
        try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry e = z.getNextEntry();
            if (e == null) throw new IOException("Manifest zip is empty");
            long size = e.getSize();
            if (size >= 0 && size < Integer.MAX_VALUE - 16) {
                byte[] out = new byte[(int) size];
                int p = 0, n;
                while (p < out.length && (n = z.read(out, p, out.length - p)) > 0) p += n;
                if (p == out.length && z.read() < 0) return out;
                throw new IOException("Manifest zip entry is not " + size + " bytes long");
            }
            ByteArrayOutputStream o = new ByteArrayOutputStream(Math.max(65536, zip.length * 4));
            byte[] b = new byte[65536];
            int n;
            while ((n = z.read(b)) > 0) o.write(b, 0, n);
            return o.toByteArray();
        }
    }

    /** Which chunk lists to keep while parsing: an update needs only the chunks of the files that change. */
    public interface ChunkFilter {
        /** Asked once a file is read in full (names already decrypted): true keeps all its chunks. */
        boolean keepAll(FileEntry f);
        /** Otherwise asked for each chunk. */
        boolean keep(FileEntry f, Chunk c);
    }

    public static DepotManifest parse(byte[] d) throws IOException { return parse(d, null, null); }

    /**
     * key: decrypt the file names as they are read (a filter compares names); filter: null keeps every chunk.
     * With a key the result is the same as parse(d) followed by decryptFilenames(key).
     */
    public static DepotManifest parse(byte[] d, byte[] key, ChunkFilter filter) throws IOException {
        return parse(java.nio.ByteBuffer.wrap(d), key, filter);
    }

    /**
     * The manifest from a buffer: a memory-mapped cache file keeps a large manifest (tens of megabytes) out of the
     * app's heap while it is read.
     */
    public static DepotManifest parse(java.nio.ByteBuffer buf, byte[] key, ChunkFilter filter) throws IOException {
        DepotManifest m = new DepotManifest();
        java.nio.ByteBuffer d = buf.duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int size = d.limit();
        int p = 0;
        Proto.Msg metadata = null;
        int payloadOff = -1, payloadLen = 0;
        boolean signature = false;
        while (true) {
            if (p + 4 > size) throw new IOException("Manifest truncated");
            int magic = d.getInt(p);
            p += 4;
            if (magic == END_MAGIC) break;
            if (magic == V4_MAGIC) throw new IOException("Old manifest format (v4) is not supported");
            if (p + 4 > size) throw new IOException("Manifest truncated");
            int len = d.getInt(p);
            p += 4;
            if (len < 0 || len > size - p) throw new IOException("Manifest section out of range");
            if (magic == PAYLOAD_MAGIC) { payloadOff = p; payloadLen = len; }
            else if (magic == METADATA_MAGIC) {
                byte[] meta = new byte[len];
                java.nio.ByteBuffer md = d.duplicate();
                md.position(p);
                md.get(meta);
                metadata = Proto.Msg.parse(meta);
            }
            else if (magic == SIGNATURE_MAGIC) signature = true;
            else throw new IOException(String.format("Unknown manifest section %08X", magic));
            p += len;
        }
        if (payloadOff < 0 || metadata == null || !signature) throw new IOException("Manifest is missing sections");
        m.depotId = (int) metadata.getLong(1, 0);
        m.gid = metadata.getLong(2, 0);
        m.creationTime = metadata.getLong(3, 0);
        m.filenamesEncrypted = metadata.getBool(4);
        m.totalOriginalSize = metadata.getLong(5, 0);
        m.totalCompressedSize = metadata.getLong(6, 0);
        m.encryptedCrc = metadata.getLong(8, 0);
        // The payload is read in place, straight into FileEntry and Chunk: a generic message tree of a large manifest
        // (Battlefield 6) takes several times its size and ran out of memory when an update needs two of them.
        try {
            Reader r = new Reader(d, payloadOff, payloadLen);
            while (r.more()) {
                int field = r.key();
                if (field == (1 << 3 | 2)) {
                    int len = r.length();
                    final FileEntry f = readFile(d, r.p, len);
                    r.p += len;
                    if (!m.filenamesEncrypted) f.name = normalize(f.name);
                    else if (key != null) {
                        f.name = normalize(decryptName(f.name, key));
                        if (f.linkTarget != null && !f.linkTarget.isEmpty()) f.linkTarget = normalize(decryptName(f.linkTarget, key));
                    }
                    if (filter != null && !f.chunks.isEmpty() && !filter.keepAll(f)) f.chunks.removeIf(c -> !filter.keep(f, c));
                    ((ArrayList<Chunk>) f.chunks).trimToSize();
                    m.files.add(f);
                } else r.skip(field);
            }
        } catch (IllegalArgumentException e) {
            throw new IOException("Manifest payload: " + e.getMessage(), e);
        }
        if (m.filenamesEncrypted && key != null) m.filenamesEncrypted = false;
        return m;
    }

    /** ContentManifestPayload.FileMapping: 1 filename, 2 size, 3 flags, 5 sha_content, 6 chunks, 7 linktarget. */
    private static FileEntry readFile(java.nio.ByteBuffer d, int off, int len) {
        FileEntry f = new FileEntry();
        Reader r = new Reader(d, off, len);
        while (r.more()) {
            int key = r.key();
            switch (key) {
                case 1 << 3 | 2: f.name = r.string(); break;
                case 2 << 3: f.size = r.varint(); break;
                case 3 << 3: f.flags = (int) r.varint(); break;
                case 5 << 3 | 2: f.shaContent = r.bytes(); break;
                case 6 << 3 | 2: {
                    int l = r.length();
                    f.chunks.add(readChunk(d, r.p, l));
                    r.p += l;
                    break;
                }
                case 7 << 3 | 2: f.linkTarget = r.string(); break;
                default: r.skip(key);
            }
        }
        return f;
    }

    /** FileMapping.ChunkData: 1 sha, 2 crc (fixed32), 3 offset, 4 cb_original, 5 cb_compressed. */
    private static Chunk readChunk(java.nio.ByteBuffer d, int off, int len) {
        Chunk c = new Chunk();
        Reader r = new Reader(d, off, len);
        while (r.more()) {
            int key = r.key();
            switch (key) {
                case 1 << 3 | 2: c.sha = r.bytes(); break;
                case 2 << 3 | 5: c.crc = r.fixed32(); break;
                case 2 << 3: c.crc = r.varint(); break;
                case 3 << 3: c.offset = r.varint(); break;
                case 4 << 3: c.originalSize = (int) r.varint(); break;
                case 5 << 3: c.compressedSize = (int) r.varint(); break;
                default: r.skip(key);
            }
        }
        return c;
    }

    /** Protobuf fields read where they lie; the same rules as Proto.Msg (the last value of a field wins). */
    private static final class Reader {
        final java.nio.ByteBuffer d;
        int p;
        final int end;

        Reader(java.nio.ByteBuffer d, int off, int len) {
            if (off < 0 || len < 0 || len > d.limit() - off) throw new IllegalArgumentException("protobuf: bad range");
            this.d = d;
            p = off;
            end = off + len;
        }

        boolean more() { return p < end; }

        int key() {
            long k = varint();
            if ((k >>> 3) == 0 || (k >>> 3) > Integer.MAX_VALUE >> 3) throw new IllegalArgumentException("protobuf: bad key");
            return (int) k;
        }

        long varint() {
            long v = 0;
            int shift = 0;
            while (true) {
                if (p >= end) throw new IllegalArgumentException("protobuf: truncated varint");
                int b = d.get(p++) & 0xFF;
                v |= (long) (b & 0x7F) << shift;
                if ((b & 0x80) == 0) return v;
                shift += 7;
                if (shift > 63) throw new IllegalArgumentException("protobuf: bad varint");
            }
        }

        int length() {
            long l = varint();
            if (l < 0 || l > end - p) throw new IllegalArgumentException("protobuf: bad length " + l);
            return (int) l;
        }

        byte[] bytes() {
            int l = length();
            byte[] b = new byte[l];
            for (int i = 0; i < l; i++) b[i] = d.get(p + i);
            p += l;
            return b;
        }

        String string() {
            byte[] b = bytes();
            return new String(b, java.nio.charset.StandardCharsets.UTF_8);
        }

        long fixed32() {
            if (p + 4 > end) throw new IllegalArgumentException("protobuf: truncated fixed32");
            long v = d.getInt(p) & 0xFFFFFFFFL;
            p += 4;
            return v;
        }

        void skip(int key) {
            switch (key & 7) {
                case 0: varint(); break;
                case 1: if (p + 8 > end) throw new IllegalArgumentException("protobuf: truncated fixed64"); p += 8; break;
                case 2: { int l = length(); p += l; break; }   // not "p += length()": that adds to p as it was before the length
                case 5: if (p + 4 > end) throw new IllegalArgumentException("protobuf: truncated fixed32"); p += 4; break;
                default: throw new IllegalArgumentException("protobuf: unsupported wire type " + (key & 7));
            }
        }
    }

    public void decryptFilenames(byte[] key) throws IOException {
        if (!filenamesEncrypted) return;
        for (FileEntry f : files) {
            f.name = normalize(decryptName(f.name, key));
            if (f.linkTarget != null && !f.linkTarget.isEmpty()) f.linkTarget = normalize(decryptName(f.linkTarget, key));
        }
        filenamesEncrypted = false;
    }

    private static String decryptName(String b64, byte[] key) throws IOException {
        byte[] enc = Base64.getMimeDecoder().decode(b64);
        byte[] dec = ChunkCodec.decrypt(enc, 0, enc.length, key);
        int n = dec.length;
        if (n > 0 && dec[n - 1] == 0) n--;
        return new String(dec, 0, n, StandardCharsets.UTF_8);
    }

    private static String normalize(String s) {
        if (s == null) return null;
        String r = s.replace('\\', '/');
        while (r.startsWith("/")) r = r.substring(1);
        return r;
    }
}
