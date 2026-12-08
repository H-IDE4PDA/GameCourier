import com.h_ide4pda.gamecourier.core.*;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

/**
 * An update for a game with a manifest the size of Battlefield 6's (about 75 MB): parsing the old and the new
 * manifest and planning the update must fit in the heap Android gives an app. "gen <dir>" writes the manifests,
 * "run <dir>" plans the update the way Downloader does (run it with -Xmx), "full <dir>" with full manifests and
 * "tree <dir>" only parses them the way 0.7.3 did, both for comparison. "same <dir>": both plans are the same text.
 */
public class MemoryTest {
    static final int FILES = 300_000, CHUNKS = 3;

    public static void main(String[] a) throws Exception {
        File dir = new File(a[1]);
        if (a[0].equals("gen")) {
            dir.mkdirs();
            Files.write(new File(dir, "old.bin").toPath(), manifest(false));
            Files.write(new File(dir, "new.bin").toPath(), manifest(true));
            System.out.println("manifests: " + new File(dir, "old.bin").length() / 1048576 + " MB and " + new File(dir, "new.bin").length() / 1048576 + " MB");
            return;
        }
        if (a[0].equals("same")) {
            String vdf = "\"9000\" { \"common\" { \"name\" \"Big Game\" } \"config\" { \"installdir\" \"Big\" }"
                    + " \"depots\" { \"9001\" { \"config\" { \"oslist\" \"windows\" } \"manifests\" { \"public\" { \"gid\" \"2\" \"size\" \"1\" } } }"
                    + " \"branches\" { \"public\" { \"buildid\" \"20\" } } } }";
            Library.AppDetails app = Library.parseDetails(9000, KV.parseText(vdf.getBytes(StandardCharsets.UTF_8)),
                    new HashSet<>(Arrays.asList(9000)), new HashSet<>(Arrays.asList(9001)));
            SteamPatch.Installed in = SteamPatch.parseAcf(("\"AppState\" { \"appid\" \"9000\" \"installdir\" \"Big\" \"buildid\" \"10\""
                    + " \"InstalledDepots\" { \"9001\" { \"manifest\" \"1\" } } }").getBytes(StandardCharsets.UTF_8));
            List<Library.Depot> targets = SteamPatch.targets(app, in);
            File oldF = new File(dir, "old.bin"), newF = new File(dir, "new.bin");
            boolean same = fullPlan(in, app, targets, oldF, newF).text.equals(leanPlan(in, app, targets, oldF, newF).text);
            System.out.println((same ? "PASS" : "FAIL") + " the lean plan is the full plan");
            if (!same) System.exit(1);
            return;
        }
        if (a[0].equals("tree")) {
            DepotManifest o = ManifestTests.reference(Files.readAllBytes(new File(dir, "old.bin").toPath()));
            DepotManifest n = ManifestTests.reference(Files.readAllBytes(new File(dir, "new.bin").toPath()));
            System.out.println("TREE PARSED " + o.files.size() + "+" + n.files.size() + " files, " + used());
            return;
        }
        String vdf = "\"9000\" { \"common\" { \"name\" \"Big Game\" } \"config\" { \"installdir\" \"Big\" }"
                + " \"depots\" { \"9001\" { \"config\" { \"oslist\" \"windows\" } \"manifests\" { \"public\" { \"gid\" \"2\" \"size\" \"1\" } } }"
                + " \"branches\" { \"public\" { \"buildid\" \"20\" } } } }";
        Library.AppDetails app = Library.parseDetails(9000, KV.parseText(vdf.getBytes(StandardCharsets.UTF_8)),
                new HashSet<>(Arrays.asList(9000)), new HashSet<>(Arrays.asList(9001)));
        String acf = "\"AppState\" { \"appid\" \"9000\" \"installdir\" \"Big\" \"buildid\" \"10\" \"InstalledDepots\" { \"9001\" { \"manifest\" \"1\" } } }";
        SteamPatch.Installed in = SteamPatch.parseAcf(acf.getBytes(StandardCharsets.UTF_8));
        List<Library.Depot> targets = SteamPatch.targets(app, in);
        File oldF = new File(dir, "old.bin"), newF = new File(dir, "new.bin");
        SteamPatch.Plan p = a[0].equals("full") ? fullPlan(in, app, targets, oldF, newF) : leanPlan(in, app, targets, oldF, newF);
        boolean ok = p.changedFiles == FILES / 50 && p.needed.size() == FILES / 50;
        System.out.println((ok ? "PLANNED " : "WRONG PLAN ") + p.changedFiles + " files, " + p.needed.size() + " chunks to download, " + used());
        if (!ok) System.exit(1);
    }

    /** Every manifest read in full: what 0.7.3 kept in memory (with its new parser). */
    static SteamPatch.Plan fullPlan(SteamPatch.Installed in, Library.AppDetails app, List<Library.Depot> targets, File oldF, File newF) throws Exception {
        Map<Integer, DepotManifest> o = new LinkedHashMap<>(), n = new LinkedHashMap<>();
        o.put(9001, DepotManifest.parse(Files.readAllBytes(oldF.toPath())));
        n.put(9001, DepotManifest.parse(Files.readAllBytes(newF.toPath())));
        return SteamPatch.plan(in, app, targets, o, n);
    }

    /** The three passes of Downloader.runPatch, from cache files mapped into memory. */
    static SteamPatch.Plan leanPlan(SteamPatch.Installed in, Library.AppDetails app, List<Library.Depot> targets, File oldF, File newF) throws Exception {
        Map<Integer, DepotManifest> o = new LinkedHashMap<>(), n = new LinkedHashMap<>();
        o.put(9001, DepotManifest.parse(map(oldF), null, SteamPatch.OLD_INDEX));
        Map<String, DepotManifest.FileEntry> idx = SteamPatch.oldFileIndex(o);
        n.put(9001, DepotManifest.parse(map(newF), null, SteamPatch.changedOnly(idx)));
        Set<SteamPatch.ShaKey> wanted = SteamPatch.wantedChunks(idx, n, targets);
        idx = null;
        o.clear();
        o.put(9001, DepotManifest.parse(map(oldF), null, SteamPatch.reusable(wanted)));
        wanted = null;
        return SteamPatch.plan(in, app, targets, o, n);
    }

    /** The cache file mapped into memory, as Downloader.manifest reads it. */
    static java.nio.ByteBuffer map(File f) throws Exception {
        try (java.io.RandomAccessFile r = new java.io.RandomAccessFile(f, "r")) {
            return r.getChannel().map(java.nio.channels.FileChannel.MapMode.READ_ONLY, 0, r.length());
        }
    }

    static String used() {
        Runtime r = Runtime.getRuntime();
        System.gc();
        return "heap in use " + (r.totalMemory() - r.freeMemory()) / 1048576 + " MB of " + r.maxMemory() / 1048576 + " MB";
    }

    /** One depot; in the new build every 50th file has a new last chunk. */
    static byte[] manifest(boolean updated) {
        Proto.Writer pay = new Proto.Writer();
        Random rnd = new Random(1);
        for (int i = 0; i < FILES; i++) {
            Proto.Writer f = new Proto.Writer().string(1, String.format("Data/Win64/cas_%03d/package_%06d.cas", i % 997, i))
                    .varint(2, CHUNKS * 1048576L).varint(3, 0).bytes(4, sha(rnd)).bytes(5, sha(rnd));
            for (int c = 0; c < CHUNKS; c++) {
                byte[] s = sha(rnd);
                if (updated && i % 50 == 0 && c == CHUNKS - 1) s[0] ^= 0x55;
                f.message(6, new Proto.Writer().bytes(1, s).fixed32(2, rnd.nextInt()).varint(3, c * 1048576L).varint(4, 1048576).varint(5, 600000));
            }
            if (updated && i % 50 == 0) f.bytes(5, sha(new Random(i)));
            pay.message(1, f);
        }
        return ManifestTests.manifest(pay.toByteArray(), 9001, updated ? 2 : 1);
    }

    static byte[] sha(Random r) { byte[] b = new byte[20]; r.nextBytes(b); return b; }
}
