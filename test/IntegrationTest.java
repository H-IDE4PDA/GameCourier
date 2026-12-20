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

        final long[] last = new long[2];
        Downloader dl = new Downloader(cm, app, sel, "russian", root, new Downloader.Listener() {
            @Override public void onStatus(String s) { System.out.println("  status: " + s); }
            @Override public void onProgress(long done, long total, long bps, int dc, int tc) { last[0] = done; last[1] = total; }
        });
        dl.setThreads(4);
        dl.run();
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

        cm.disconnect();
        System.out.println(fails == 0 ? "INTEGRATION PASSED" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }

    static String sha1(byte[] d) throws Exception {
        StringBuilder b = new StringBuilder();
        for (byte x : MessageDigest.getInstance("SHA-1").digest(d)) b.append(String.format("%02x", x & 0xFF));
        return b.toString();
    }
}
