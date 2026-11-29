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

    /** The CDN sends the manifest inside a zip archive. */
    public static byte[] unzip(byte[] zip) throws IOException {
        try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry e = z.getNextEntry();
            if (e == null) throw new IOException("Manifest zip is empty");
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[65536];
            int n;
            while ((n = z.read(b)) > 0) o.write(b, 0, n);
            return o.toByteArray();
        }
    }

    public static DepotManifest parse(byte[] d) throws IOException {
        DepotManifest m = new DepotManifest();
        int p = 0;
        Proto.Msg payload = null, metadata = null;
        boolean signature = false;
        while (true) {
            if (p + 4 > d.length) throw new IOException("Manifest truncated");
            int magic = ChunkCodec.le32(d, p);
            p += 4;
            if (magic == END_MAGIC) break;
            if (magic == V4_MAGIC) throw new IOException("Old manifest format (v4) is not supported");
            if (p + 4 > d.length) throw new IOException("Manifest truncated");
            int len = ChunkCodec.le32(d, p);
            p += 4;
            if (len < 0 || p + len > d.length) throw new IOException("Manifest section out of range");
            if (magic == PAYLOAD_MAGIC) payload = Proto.Msg.parse(d, p, len);
            else if (magic == METADATA_MAGIC) metadata = Proto.Msg.parse(d, p, len);
            else if (magic == SIGNATURE_MAGIC) signature = true;
            else throw new IOException(String.format("Unknown manifest section %08X", magic));
            p += len;
        }
        if (payload == null || metadata == null || !signature) throw new IOException("Manifest is missing sections");
        m.depotId = (int) metadata.getLong(1, 0);
        m.gid = metadata.getLong(2, 0);
        m.creationTime = metadata.getLong(3, 0);
        m.filenamesEncrypted = metadata.getBool(4);
        m.totalOriginalSize = metadata.getLong(5, 0);
        m.totalCompressedSize = metadata.getLong(6, 0);
        m.encryptedCrc = metadata.getLong(8, 0);
        for (Proto.Msg fm : payload.getMsgs(1)) {
            FileEntry f = new FileEntry();
            f.name = fm.getString(1);
            f.size = fm.getLong(2, 0);
            f.flags = (int) fm.getLong(3, 0);
            f.shaContent = fm.getBytes(5);
            f.linkTarget = fm.getString(7);
            for (Proto.Msg c : fm.getMsgs(6)) {
                Chunk ch = new Chunk();
                ch.sha = c.getBytes(1);
                ch.crc = c.getLong(2, 0);
                ch.offset = c.getLong(3, 0);
                ch.originalSize = (int) c.getLong(4, 0);
                ch.compressedSize = (int) c.getLong(5, 0);
                f.chunks.add(ch);
            }
            m.files.add(f);
        }
        if (!m.filenamesEncrypted) for (FileEntry f : m.files) f.name = normalize(f.name);
        return m;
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
