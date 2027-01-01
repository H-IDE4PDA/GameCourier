import com.h_ide4pda.gamecourier.core.*;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/** End-to-end run against fake_steam.py: login with Steam Guard, library, depot selection, download, appmanifest. */
public class IntegrationTest {
    static int fails = 0;
    static void check(String what, boolean ok) {
        if (!ok) fails++;
        System.out.println((ok ? "PASS " : "FAIL ") + what);
    }

    public static void main(String[] args) throws Exception {
        String expectedJson = new String(Files.readAllBytes(Paths.get(args[0])), StandardCharsets.UTF_8);
        File root = new File(args[1]);

        CMClient cm = new CMClient();
        cm.connectTo("127.0.0.1", 27999, false);
        SteamAuth auth = new SteamAuth(cm);
        final boolean[] guard = {false};
        final int[] rejected = {0};
        SteamAuth.Result r = auth.login("tester", "secret pässword", null, new SteamAuth.Listener() {
            @Override public void onGuardRequired(SteamAuth.GuardPrompt p) {
                guard[0] = p.appConfirmation && p.appCode;
                auth.submitCode("WRONG");
            }
            @Override public void onCodeRejected() {
                rejected[0]++;
                auth.submitCode("ABCDE");
            }
        });
        check("guard prompt app+code", guard[0]);
        check("wrong code rejected once", rejected[0] == 1);
        check("refresh token", "refresh.token.value".equals(r.refreshToken));
        check("guard data", "guard-data".equals(r.guardData));
        check("account name", "tester".equals(r.accountName));

        cm.logOn(r.accountName, r.refreshToken);
        check("steamid", cm.steamId() == 76561198000000001L);
        check("cell", cm.cellId() == 5);
        check("licenses", cm.licenses().size() == 2);

        Library lib = new Library(cm);
        List<Library.Game> games = lib.games((s, d, t) -> System.out.println("  progress " + s + " " + d + "/" + t));
        List<String> names = new ArrayList<>();
        for (Library.Game g : games) names.add(g.name + "#" + g.appId);
        System.out.println("games: " + names);
        check("games list", names.equals(Arrays.asList("Another Game#2000", "Test Game ™#1000")));

        Library.AppDetails app = lib.details(1000);
        check("installdir", "Test Game Dir".equals(app.installDir));
        check("buildid", app.buildId == 777);
        check("languages", app.languages.equals(Arrays.asList("english", "russian")));
        check("supported languages " + app.supportedLanguages, app.supportedLanguages.equals(Arrays.asList("english", "russian", "german")));
        List<Integer> gids = new ArrayList<>();
        for (Library.Depot d : Library.select(app, "german", true)) gids.add(d.depotId);
        check("german falls back to english depots " + gids, gids.equals(Arrays.asList(1001, 1002, 1005)));
        List<Library.Depot> sel = Library.select(app, "russian", true);
        List<Integer> ids = new ArrayList<>();
        for (Library.Depot d : sel) ids.add(d.depotId);
        check("selected depots " + ids, ids.equals(Arrays.asList(1001, 1003, 1005)));

        // what the "Preparing files" step leaves: the count reaches the end, files with data are not made in advance
        final File gameDir = new File(new File(new File(root, "steamapps"), "common"), "Test Game Dir");
        final int[] prep = {0, 0, 0, 0};   // done, total, calls, bytes on disk when the data starts
        final boolean[] started = {false};
        final long[] last = new long[2];
        Downloader dl = new Downloader(cm, app, sel, "russian", root, new Downloader.Listener() {
            @Override public void onStatus(String s) { System.out.println("  status: " + s); }
            @Override public void onProgress(long done, long total, long bps, int dc, int tc) {
                if (!started[0]) { started[0] = true; prep[3] = (int) treeBytes(gameDir); }
                last[0] = done; last[1] = total;
            }
            @Override public void onPrepare(int done, int total) {
                if (started[0] || done < prep[0] || done > total) prep[2] = -1000000;
                prep[0] = done; prep[1] = total; prep[2]++;
            }
        });
        check("game folder as expected", dl.gameDir().equals(gameDir));
        dl.setThreads(4);
        dl.run();
        check("files prepared " + prep[0] + "/" + prep[1] + ", " + prep[2] + " reports", prep[0] == prep[1] && prep[1] > 0 && prep[2] > 0);
        check("no full-size empty files before the data: " + prep[3], prep[3] == 0);
        check("progress complete " + last[0] + "/" + last[1], last[0] == last[1] && last[1] > 0);

        Object exp = Json.parse(expectedJson);
        @SuppressWarnings("unchecked")
        Map<String, Object> files = (Map<String, Object>) ((Map<String, Object>) exp).get("files");
        File game = dl.gameDir();
        for (Map.Entry<String, Object> e : files.entrySet()) {
            File f = new File(game, e.getKey());
            String sha = f.isFile() ? sha1(Files.readAllBytes(f.toPath())) : "missing";
            check("file " + e.getKey(), sha.equals(e.getValue()));
        }
        check("dir saves", new File(game, "saves").isDirectory());
        check("no english file", !new File(game, "loc/english.txt").exists());
        check("no linux file", !new File(game, "linux/only.so").exists());
        check("no unowned dlc", !new File(game, "dlc/pack2.dat").exists());
        check("state dir removed", !new File(root, ".gamecourier").exists());

        String acf = new String(Files.readAllBytes(dl.appManifestFile().toPath()), StandardCharsets.UTF_8);
        System.out.println(acf);
        KV kv = KV.parseText(acf.getBytes(StandardCharsets.UTF_8));
        check("acf appid", "1000".equals(kv.str("appid")));
        check("acf state", "4".equals(kv.str("StateFlags")));
        check("acf buildid", "777".equals(kv.str("buildid")));
        check("acf installdir", "Test Game Dir".equals(kv.str("installdir")));
        check("acf owner", "76561198000000001".equals(kv.str("LastOwner")));
        check("acf depots", kv.get("InstalledDepots").children.size() == 3);
        check("acf dlc depot", "1100".equals(kv.get("InstalledDepots").get("1005").str("dlcappid")));
        check("acf optional DLC listed", "1100".equals(kv.get("UserConfig").str("optionaldlc")) && "1100".equals(kv.get("MountedConfig").str("optionaldlc")));
        check("acf language", "russian".equals(kv.get("UserConfig").str("language")));
        check("acf manifest gid", "5000000000000001001".equals(kv.get("InstalledDepots").get("1001").str("manifest")));

        // resume: run again, nothing should be downloaded and files stay correct
        Downloader dl2 = new Downloader(cm, app, sel, "russian", root, new Downloader.Listener() {
            @Override public void onStatus(String s) { }
            @Override public void onProgress(long done, long total, long bps, int dc, int tc) { last[0] = done; last[1] = total; }
        });
        dl2.run();
        check("second run completes", last[0] == last[1]);

        // a game folder left by something else: a file missing, one longer, one shorter, one of the right length but wrong
        List<String> withData = new ArrayList<>();
        for (String n : files.keySet()) if (new File(game, n).length() > 0) withData.add(n);
        Collections.sort(withData);
        check("files to damage " + withData.size(), withData.size() >= 4);
        check("delete " + withData.get(0), new File(game, withData.get(0)).delete());
        try (java.io.RandomAccessFile f = new java.io.RandomAccessFile(new File(game, withData.get(1)), "rw")) { f.seek(f.length()); f.write(new byte[5000]); }
        try (java.io.RandomAccessFile f = new java.io.RandomAccessFile(new File(game, withData.get(2)), "rw")) { f.setLength(f.length() / 2); }
        try (java.io.RandomAccessFile f = new java.io.RandomAccessFile(new File(game, withData.get(3)), "rw")) { long n = f.length(); f.setLength(0); f.setLength(n); }
        // stop in the middle, lose a file that is already counted as downloaded, and go on
        final Downloader[] cut = new Downloader[1];
        cut[0] = new Downloader(cm, app, sel, "russian", root, new Downloader.Listener() {
            @Override public void onStatus(String s) { }
            @Override public void onProgress(long done, long total, long bps, int dc, int tc) { if (dc > 0) cut[0].stop(); }
        });
        cut[0].setThreads(1);
        cut[0].run();
        boolean wasCut = cut[0].isStopped();
        check("lose " + withData.get(0), !wasCut || !new File(game, withData.get(0)).exists() || new File(game, withData.get(0)).delete());
        Downloader dl3 = new Downloader(cm, app, sel, "russian", root, new Downloader.Listener() {
            @Override public void onStatus(String s) { }
            @Override public void onProgress(long done, long total, long bps, int dc, int tc) { }
        });
        dl3.run();
        int wrong = 0;
        for (Map.Entry<String, Object> e : files.entrySet()) {
            File f = new File(game, e.getKey());
            if (!f.isFile() || !sha1(Files.readAllBytes(f.toPath())).equals(e.getValue())) { wrong++; System.out.println("  wrong: " + e.getKey()); }
        }
        check("damaged folder repaired (stopped midway: " + wasCut + ")", wrong == 0);

        cm.disconnect();
        System.out.println(fails == 0 ? "INTEGRATION PASSED" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }

    static long treeBytes(File f) {
        if (f.isFile()) return f.length();
        long n = 0;
        File[] l = f.listFiles();
        if (l != null) for (File c : l) n += treeBytes(c);
        return n;
    }

    static String sha1(byte[] d) throws Exception {
        StringBuilder b = new StringBuilder();
        for (byte x : MessageDigest.getInstance("SHA-1").digest(d)) b.append(String.format("%02x", x & 0xFF));
        return b.toString();
    }
}
