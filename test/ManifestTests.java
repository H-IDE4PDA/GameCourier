import com.h_ide4pda.gamecourier.core.*;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

public class ManifestTests {
    static final String F = "/home/claude/ref/steamkit/SteamKit2/Tests/Files/";
    static int fails = 0;
    static void eq(String what, Object a, Object b) {
        boolean ok = String.valueOf(a).equals(String.valueOf(b));
        if (!ok) fails++;
        System.out.println((ok ? "PASS " : "FAIL ") + what + " = " + a + (ok ? "" : " (expected " + b + ")"));
    }
    static void check(String what, boolean ok) { if (!ok) fails++; System.out.println((ok ? "PASS " : "FAIL ") + what); }

    public static void main(String[] args) throws Exception {
        byte[] key = ChunkTests.hex("44CE5C5297A415A1A6F69C856037A5A2FDD82CD474FA659EDFB4D59B2ABC55FC");
        for (String file : new String[]{"depot_440_1118032470228587934.manifest", "depot_440_1118032470228587934_decrypted.manifest"}) {
            byte[] raw = Files.readAllBytes(Paths.get(F + file));
            DepotManifest m = DepotManifest.parse(raw);
            System.out.println("== " + file + " encrypted=" + m.filenamesEncrypted);
            check("in-place parse equals the message-tree parse", describe(m).equals(describe(reference(raw))));
            if (m.filenamesEncrypted) eq("crc_encrypted", m.encryptedCrc, 1606273976L);
            m.decryptFilenames(key);
            eq("depot", m.depotId, 440);
            eq("gid", m.gid, 1118032470228587934L);
            eq("original", m.totalOriginalSize, 825745);
            eq("compressed", m.totalCompressedSize, 43168);
            eq("files", m.files.size(), 7);
            eq("created", java.time.Instant.ofEpochSecond(m.creationTime), "2013-04-17T20:39:24Z");
            for (DepotManifest.FileEntry f : m.files)
                System.out.println("   " + f.name + " size=" + f.size + " flags=" + f.flags + " chunks=" + f.chunks.size());
        }

        // fields a real manifest rarely has: unknown fields of every wire type, a repeated scalar (the last one wins),
        // a link target, a crc with the high bit set, sha_filename, an empty file
        Proto.Writer pay = new Proto.Writer();
        Proto.Writer f1 = new Proto.Writer().string(1, "Game/Бинарь.exe").varint(2, 5).varint(2, 3_000_000_000L).varint(3, 0)
                .bytes(4, new byte[20]).bytes(5, sha(1)).varint(99, 7).fixed64(98, -1L).fixed32(97, 5).bytes(96, new byte[]{1, 2});
        f1.message(6, new Proto.Writer().bytes(1, sha(2)).fixed32(2, 0xF0000001).varint(3, 0).varint(4, 1 << 20).varint(5, 1000).varint(77, 1));
        f1.message(6, new Proto.Writer().bytes(1, sha(3)).fixed32(2, 12345).varint(3, 1 << 20).varint(4, 77).varint(5, 77));
        pay.message(1, f1);
        pay.message(1, new Proto.Writer().string(1, "link").varint(3, 512).string(7, "Game/target"));
        pay.message(1, new Proto.Writer().string(1, "empty.txt").varint(2, 0));
        pay.message(1, new Proto.Writer().string(1, "dir").varint(3, 64));
        pay.varint(2, 1).fixed64(3, 9);
        byte[] odd = manifest(pay.toByteArray(), 731, 42);
        DepotManifest om = DepotManifest.parse(odd);
        check("odd manifest parsed like the message-tree parse", describe(om).equals(describe(reference(odd))));
        check("odd manifest values", om.files.size() == 4 && om.files.get(0).size == 3_000_000_000L && om.files.get(0).chunks.size() == 2
                && om.files.get(0).chunks.get(0).crc == 0xF0000001L && om.files.get(1).linkTarget.equals("Game/target")
                && om.files.get(0).name.equals("Game/Бинарь.exe") && om.files.get(3).isDirectory());
        boolean threw = false;
        try { DepotManifest.parse(Arrays.copyOf(odd, odd.length - 30)); } catch (java.io.IOException e) { threw = true; }
        check("a cut manifest is an IOException", threw);

        // zip: the manifest read at the size the entry states, and without one
        check("unzip with the size stated", Arrays.equals(DepotManifest.unzip(zip(odd, true)), odd));
        check("unzip without the size stated", Arrays.equals(DepotManifest.unzip(zip(odd, false)), odd));

        System.out.println(fails == 0 ? "ALL MANIFEST TESTS PASSED" : fails + " FAILED");
        if (fails != 0) System.exit(1);
    }

    static byte[] sha(int n) { byte[] b = new byte[20]; Arrays.fill(b, (byte) n); b[19] = (byte) (n >> 8); return b; }

    /** A v5 manifest: payload, metadata, an empty signature, end. */
    static byte[] manifest(byte[] payload, int depot, long gid) {
        byte[] meta = new Proto.Writer().varint(1, depot).varint(2, gid).varint(3, 1700000000).varint(5, 1).varint(6, 1).toByteArray();
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        le(o, 0x71F617D0); le(o, payload.length); o.write(payload, 0, payload.length);
        le(o, 0x1F4812BE); le(o, meta.length); o.write(meta, 0, meta.length);
        le(o, 0x1B81B817); le(o, 0);
        le(o, 0x32C415AB);
        return o.toByteArray();
    }

    static int le32(byte[] d, int p) { return (d[p] & 0xFF) | (d[p + 1] & 0xFF) << 8 | (d[p + 2] & 0xFF) << 16 | (d[p + 3] & 0xFF) << 24; }

    static void le(ByteArrayOutputStream o, int v) { for (int i = 0; i < 4; i++) o.write(v >>> (8 * i)); }

    static byte[] zip(byte[] data, boolean sizeInHeader) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(bo)) {
            java.util.zip.ZipEntry e = new java.util.zip.ZipEntry("z");
            if (sizeInHeader) {
                e.setMethod(java.util.zip.ZipEntry.STORED);
                e.setSize(data.length);
                java.util.zip.CRC32 c = new java.util.zip.CRC32();
                c.update(data);
                e.setCrc(c.getValue());
            }
            z.putNextEntry(e);
            z.write(data);
            z.closeEntry();
        }
        return bo.toByteArray();
    }

    /** Everything parsed, as text, to compare two parses. */
    static String describe(DepotManifest m) {
        StringBuilder b = new StringBuilder();
        b.append(m.depotId).append(' ').append(m.gid).append(' ').append(m.creationTime).append(' ').append(m.filenamesEncrypted).append(' ')
                .append(m.totalOriginalSize).append(' ').append(m.totalCompressedSize).append(' ').append(m.encryptedCrc).append('\n');
        for (DepotManifest.FileEntry f : m.files) {
            b.append(f.name).append('|').append(f.size).append('|').append(f.flags).append('|').append(Arrays.toString(f.shaContent))
                    .append('|').append(f.linkTarget).append('\n');
            for (DepotManifest.Chunk c : f.chunks)
                b.append("  ").append(Arrays.toString(c.sha)).append(' ').append(c.crc).append(' ').append(c.offset).append(' ')
                        .append(c.originalSize).append(' ').append(c.compressedSize).append('\n');
        }
        return b.toString();
    }

    /** The parse of GameCourier up to 0.7.3 (a Proto.Msg tree), kept here as the reference. */
    static DepotManifest reference(byte[] d) throws Exception {
        DepotManifest m = new DepotManifest();
        int p = 0;
        Proto.Msg payload = null, metadata = null;
        while (true) {
            int magic = le32(d, p);
            p += 4;
            if (magic == 0x32C415AB) break;
            int len = le32(d, p);
            p += 4;
            if (magic == 0x71F617D0) payload = Proto.Msg.parse(d, p, len);
            else if (magic == 0x1F4812BE) metadata = Proto.Msg.parse(d, p, len);
            p += len;
        }
        m.depotId = (int) metadata.getLong(1, 0);
        m.gid = metadata.getLong(2, 0);
        m.creationTime = metadata.getLong(3, 0);
        m.filenamesEncrypted = metadata.getBool(4);
        m.totalOriginalSize = metadata.getLong(5, 0);
        m.totalCompressedSize = metadata.getLong(6, 0);
        m.encryptedCrc = metadata.getLong(8, 0);
        for (Proto.Msg fm : payload.getMsgs(1)) {
            DepotManifest.FileEntry f = new DepotManifest.FileEntry();
            f.name = fm.getString(1);
            f.size = fm.getLong(2, 0);
            f.flags = (int) fm.getLong(3, 0);
            f.shaContent = fm.getBytes(5);
            f.linkTarget = fm.getString(7);
            for (Proto.Msg c : fm.getMsgs(6)) {
                DepotManifest.Chunk ch = new DepotManifest.Chunk();
                ch.sha = c.getBytes(1);
                ch.crc = c.getLong(2, 0);
                ch.offset = c.getLong(3, 0);
                ch.originalSize = (int) c.getLong(4, 0);
                ch.compressedSize = (int) c.getLong(5, 0);
                f.chunks.add(ch);
            }
            m.files.add(f);
        }
        if (!m.filenamesEncrypted) for (DepotManifest.FileEntry f : m.files) {
            String r = f.name.replace('\\', '/');
            while (r.startsWith("/")) r = r.substring(1);
            f.name = r;
        }
        return m;
    }
}
