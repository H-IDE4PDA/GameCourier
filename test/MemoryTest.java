import com.h_ide4pda.gamecourier.core.*;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

/**
 * Updates of large games must plan in the heap Android gives an app (256 MB on a vivo X300, largeHeap or not).
 * Two shapes: "files", a manifest with 300 000 small files (61 MB); "big", Battlefield 6: 200 files of several
 * gigabytes, 300 000 chunks, every file changed, so the plan itself lists 300 000 chunks.
 * "gen <dir> <shape>" writes the manifests; "run <dir>" plans the update the way Downloader does (into a file;
 * run it with -Xmx); "same <dir>": that plan is the plan made from full manifests in memory.
 */
public class MemoryTest {
    public static void main(String[] a) throws Exception {
        File dir = new File(a[1]);
        if (a[0].equals("gen")) {
            dir.mkdirs();
            String shape = a[2];
            Files.write(new File(dir, "shape").toPath(), shape.getBytes(StandardCharsets.UTF_8));
            Files.write(new File(dir, "old.bin").toPath(), manifest(shape, false));
            Files.write(new File(dir, "new.bin").toPath(), manifest(shape, true));
            System.out.println(shape + " manifests: " + new File(dir, "old.bin").length() / 1048576 + " MB and " + new File(dir, "new.bin").length() / 1048576 + " MB");
            return;
        }
        String shape = new String(Files.readAllBytes(new File(dir, "shape").toPath()), StandardCharsets.UTF_8);
        String vdf = "\"9000\" { \"common\" { \"name\" \"Big Game\" } \"config\" { \"installdir\" \"Big\" }"
                + " \"depots\" { \"9001\" { \"config\" { \"oslist\" \"windows\" } \"manifests\" { \"public\" { \"gid\" \"2\" \"size\" \"1\" } } }"
                + " \"branches\" { \"public\" { \"buildid\" \"20\" } } } }";
        Library.AppDetails app = Library.parseDetails(9000, KV.parseText(vdf.getBytes(StandardCharsets.UTF_8)),
                new HashSet<>(Arrays.asList(9000)), new HashSet<>(Arrays.asList(9001)));
        String acf = "\"AppState\" { \"appid\" \"9000\" \"installdir\" \"Big\" \"buildid\" \"10\" \"InstalledDepots\" { \"9001\" { \"manifest\" \"1\" } } }";
        SteamPatch.Installed in = SteamPatch.parseAcf(acf.getBytes(StandardCharsets.UTF_8));
        List<Library.Depot> targets = SteamPatch.targets(app, in);
        File oldF = new File(dir, "old.bin"), newF = new File(dir, "new.bin"), planF = new File(dir, "patch.txt");
        if (a[0].equals("same")) {
            SteamPatch.Plan lean = leanPlan(in, app, targets, oldF, newF, planF);
            String full = fullPlan(in, app, targets, oldF, newF).text;
            boolean same = full.equals(new String(Files.readAllBytes(planF.toPath()), StandardCharsets.UTF_8))
                    && lean.sha1.equals(Downloader_sha1(full));
            System.out.println((same ? "PASS" : "FAIL") + " " + shape + ": the plan written by passes is the plan from full manifests");
            if (!same) System.exit(1);
            return;
        }
        SteamPatch.Plan p = leanPlan(in, app, targets, oldF, newF, planF);
        int files = shape.equals("big") ? BIG_FILES : FILES / 50;
        int needed = shape.equals("big") ? BIG_FILES * BIG_CHUNKS / 10 : FILES / 50;
        boolean ok = p.changedFiles == files && p.needed.size() == needed;
        System.out.println((ok ? "PLANNED " : "WRONG PLAN ") + shape + ": " + p.changedFiles + " files, " + p.needed.size() + " chunks to download, "
                + p.reusedChunks + " reused, plan " + planF.length() / 1048576 + " MB, " + used());
        if (!ok) System.exit(1);
    }

    static String Downloader_sha1(String s) throws Exception {
        StringBuilder b = new StringBuilder();
        for (byte x : java.security.MessageDigest.getInstance("SHA-1").digest(s.getBytes(StandardCharsets.UTF_8))) b.append(String.format("%02x", x));
        return b.toString();
    }

    /** Every manifest read in full and the plan made in memory: what 0.7.3 did (with the new parser). */
    static SteamPatch.Plan fullPlan(SteamPatch.Installed in, Library.AppDetails app, List<Library.Depot> targets, File oldF, File newF) throws Exception {
        Map<Integer, DepotManifest> o = new LinkedHashMap<>(), n = new LinkedHashMap<>();
        o.put(9001, DepotManifest.parse(Files.readAllBytes(oldF.toPath())));
        n.put(9001, DepotManifest.parse(Files.readAllBytes(newF.toPath())));
        return SteamPatch.plan(in, app, targets, o, n);
    }

    /** The three passes of Downloader.runPatch, from cache files mapped into memory, the plan written to a file. */
    static SteamPatch.Plan leanPlan(SteamPatch.Installed in, Library.AppDetails app, List<Library.Depot> targets, File oldF, File newF, File out) throws Exception {
        Map<Integer, DepotManifest> o = new LinkedHashMap<>(), n = new LinkedHashMap<>();
        o.put(9001, DepotManifest.parse(map(oldF), null, SteamPatch.OLD_INDEX));
        Map<String, DepotManifest.FileEntry> idx = SteamPatch.oldFileIndex(o);
        n.put(9001, DepotManifest.parse(map(newF), null, SteamPatch.changedOnly(idx)));
        Set<SteamPatch.ShaKey> wanted = SteamPatch.wantedChunks(idx, n, targets);
        idx = null;
        o.clear();
        o.put(9001, DepotManifest.parse(map(oldF), null, SteamPatch.reusable(wanted)));
        wanted = null;
        return SteamPatch.plan(in, app, targets, o, n, out);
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

    static final int FILES = 300_000, CHUNKS = 3, BIG_FILES = 200, BIG_CHUNKS = 1500;

    /**
     * "files": every 50th file has a new last chunk. "big": every file changes, every 10th chunk of it is new and the
     * rest stays where it was, as when a game rewrites its large archives.
     */
    static byte[] manifest(String shape, boolean updated) {
        boolean big = shape.equals("big");
        int files = big ? BIG_FILES : FILES, chunks = big ? BIG_CHUNKS : CHUNKS;
        Proto.Writer pay = new Proto.Writer();
        Random rnd = new Random(1);
        for (int i = 0; i < files; i++) {
            String name = big ? String.format("Data/Win32/installation/commonbase/cas_%03d.cas", i)
                    : String.format("Data/Win64/cas_%03d/package_%06d.cas", i % 997, i);
            byte[] content = sha(rnd);
            if (updated && (big || i % 50 == 0)) content[0] ^= 0x55;
            Proto.Writer f = new Proto.Writer().string(1, name).varint(2, chunks * 1048576L).varint(3, 0).bytes(4, sha(rnd)).bytes(5, content);
            for (int c = 0; c < chunks; c++) {
                byte[] s = sha(rnd);
                if (updated && (big ? c % 10 == 0 : i % 50 == 0 && c == chunks - 1)) s[0] ^= 0x55;
                f.message(6, new Proto.Writer().bytes(1, s).fixed32(2, rnd.nextInt()).varint(3, c * 1048576L).varint(4, 1048576).varint(5, 600000));
            }
            pay.message(1, f);
        }
        return ManifestTests.manifest(pay.toByteArray(), 9001, updated ? 2 : 1);
    }

    static byte[] sha(Random r) { byte[] b = new byte[20]; r.nextBytes(b); return b; }
}
