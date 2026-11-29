import com.h_ide4pda.gamecourier.core.*;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

public class EpicTest {
    static int fails = 0;
    static void check(String w, boolean ok) { if (!ok) fails++; System.out.println((ok ? "PASS " : "FAIL ") + w); }
    public static void main(String[] a) throws Exception {
        String base = "http://127.0.0.1:28090";
        EpicApi.OAUTH = base; EpicApi.LAUNCHER = base; EpicApi.CATALOG = base;
        Map<String, Object> exp = Json.obj(Json.parse(new String(Files.readAllBytes(Paths.get(a[0])), StandardCharsets.UTF_8)), "expected");
        File root = new File(a[1]);
        try { EpicApi.loginWithCode("WRONG"); check("wrong code rejected", false); }
        catch (EpicApi.EpicException e) { check("wrong code rejected: " + e.code, e.code.contains("authorization_code_not_found")); }
        EpicApi.Token t = EpicApi.loginWithCode("CODE123");
        check("token", "acc-1".equals(t.accessToken) && "ref-1".equals(t.refreshToken) && "Tester".equals(t.displayName));
        check("expiry parsed", t.expiresAtMs > System.currentTimeMillis() + 7 * 3600 * 1000L);
        EpicApi api = new EpicApi(t);
        t.expiresAtMs = 0;
        EpicApi.Token t2 = api.ensureFresh();
        check("refreshed token " + t2.accessToken, "acc-2".equals(t2.accessToken));
        List<EpicApi.Game> games = api.games((s, d, n) -> {});
        List<String> titles = new ArrayList<>();
        for (EpicApi.Game g : games) titles.add(g.title + "|" + g.folder);
        System.out.println("games: " + titles);
        check("games", titles.equals(Arrays.asList("Alpha Quest|AlphaQuest", "beta Legacy (JSON)|AppBeta", "Gamma Encrypted|Gamma")));
        for (EpicApi.Game g : games) {
            EpicManifest m = EpicDownloader.fetchManifest(api, g, null);
            System.out.println("== " + g.appName + " install " + m.installSize() + " download " + m.downloadSize() + " exe " + m.launchExe);
            final long[] last = new long[2];
            EpicDownloader d = new EpicDownloader(api, g, root, new Downloader.Listener() {
                public void onStatus(String s) { }
                public void onProgress(long done, long total, long bps, int dc, int tc) { last[0] = done; last[1] = total; }
            });
            d.setThreads(3);
            d.run();
            check(g.appName + " progress " + last[0] + "/" + last[1], last[0] == last[1] && last[1] > 0);
            Map<String, Object> files = Json.obj(exp, g.appName);
            for (Map.Entry<String, Object> e : files.entrySet()) {
                File f = new File(d.gameDir(), e.getKey());
                String sha = f.isFile() ? sha1(Files.readAllBytes(f.toPath())) : "missing";
                check(g.appName + " file " + e.getKey(), sha.equals(e.getValue()));
            }
            if (g.appName.equals("AppGamma")) check("encrypted launch exe", "Game/Bin/Secret.exe".equals(m.launchExe));
        }
        check("state cleaned", !new File(root, ".gamecourier").exists());
        // corrupt a file and re-run: verification must repair it
        EpicApi.Game alpha = games.get(0);
        File big = new File(new File(root, alpha.folder), "Game/Content/big.pak");
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(big, "rw")) { raf.seek(1000); raf.write(new byte[]{1, 2, 3, 4}); }
        EpicDownloader d2 = new EpicDownloader(api, alpha, root, new Downloader.Listener() {
            public void onStatus(String s) { }
            public void onProgress(long done, long total, long bps, int dc, int tc) { }
        });
        d2.run();
        check("repaired corrupted file", sha1(Files.readAllBytes(big.toPath())).equals(Json.obj(exp, "AppAlpha").get("Game/Content/big.pak")));
        System.out.println(fails == 0 ? "EPIC PASSED" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
    static String sha1(byte[] d) throws Exception {
        StringBuilder b = new StringBuilder();
        for (byte x : MessageDigest.getInstance("SHA-1").digest(d)) b.append(String.format("%02x", x & 0xFF));
        return b.toString();
    }
}
