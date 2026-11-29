import com.h_ide4pda.gamecourier.core.*;
import java.nio.file.*;

public class ManifestTests {
    static final String F = "/home/claude/ref/steamkit/SteamKit2/Tests/Files/";
    static int fails = 0;
    static void eq(String what, Object a, Object b) {
        boolean ok = String.valueOf(a).equals(String.valueOf(b));
        if (!ok) fails++;
        System.out.println((ok ? "PASS " : "FAIL ") + what + " = " + a + (ok ? "" : " (expected " + b + ")"));
    }
    public static void main(String[] args) throws Exception {
        byte[] key = ChunkTests.hex("44CE5C5297A415A1A6F69C856037A5A2FDD82CD474FA659EDFB4D59B2ABC55FC");
        for (String file : new String[]{"depot_440_1118032470228587934.manifest", "depot_440_1118032470228587934_decrypted.manifest"}) {
            DepotManifest m = DepotManifest.parse(Files.readAllBytes(Paths.get(F + file)));
            System.out.println("== " + file + " encrypted=" + m.filenamesEncrypted);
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
        System.out.println(fails == 0 ? "ALL MANIFEST TESTS PASSED" : fails + " FAILED");
    }
}
