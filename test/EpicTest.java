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
        Object expAll = Json.parse(new String(Files.readAllBytes(Paths.get(a[0])), StandardCharsets.UTF_8));
        Map<String, Object> exp = Json.obj(expAll, "expected");
        Map<String, Object> manifestSha = Json.obj(expAll, "manifests");
        Map<String, String> guids = new HashMap<>();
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
            final int[] prep = new int[2];
            final long[] before = {-1};
            final File dir = new File(root, g.folder);
            EpicDownloader d = new EpicDownloader(api, g, root, new Downloader.Listener() {
                public void onStatus(String s) { }
                public void onProgress(long done, long total, long bps, int dc, int tc) {
                    if (before[0] < 0) before[0] = IntegrationTest.treeBytes(dir);
                    last[0] = done; last[1] = total;
                }
                public void onPrepare(int done, int total) { prep[0] = done; prep[1] = total; }
            });
            d.setThreads(3);
            d.run();
            check(g.appName + " progress " + last[0] + "/" + last[1], last[0] == last[1] && last[1] > 0);
            check(g.appName + " files prepared " + prep[0] + "/" + prep[1], prep[0] == prep[1] && prep[1] > 0);
            // old JSON manifests give no SHA-1 to check the files with, so those files still get their full length first
            check(g.appName + " bytes on disk before the data: " + before[0], before[0] == (g.appName.equals("AppBeta") ? 1600000 : 0));
            Map<String, Object> files = Json.obj(exp, g.appName);
            for (Map.Entry<String, Object> e : files.entrySet()) {
                File f = new File(d.gameDir(), e.getKey());
                String sha = f.isFile() ? sha1(Files.readAllBytes(f.toPath())) : "missing";
                check(g.appName + " file " + e.getKey(), sha.equals(e.getValue()));
            }
            if (g.appName.equals("AppGamma")) check("encrypted launch exe", "Game/Bin/Secret.exe".equals(m.launchExe));
            guids.put(g.appName, checkLauncherData(g, m, d.gameDir(), (String) manifestSha.get(g.appName)));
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
        check("delete " + big.getName(), big.delete());
        new EpicDownloader(api, alpha, root, new Downloader.Listener() {
            public void onStatus(String s) { }
            public void onProgress(long done, long total, long bps, int dc, int tc) { }
        }).run();
        check("missing file downloaded again", sha1(Files.readAllBytes(big.toPath())).equals(Json.obj(exp, "AppAlpha").get("Game/Content/big.pak")));
        File alphaDir = new File(root, alpha.folder);
        check("second download keeps the launcher GUID", guids.get("AppAlpha").equals(onlyGuid(alphaDir)));
        if (a.length > 2) installerTests(root, alphaDir, new File(root, "Gamma"), guids.get("AppAlpha"), a[2]);
        System.out.println(fails == 0 ? "EPIC PASSED" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
    /** The launcher data that EglExport leaves in the GameCourier folder of the game. */
    static String checkLauncherData(EpicApi.Game g, EpicManifest m, File dir, String manifestSha) throws Exception {
        String app = g.appName;
        String guid = onlyGuid(dir);
        check(app + " launcher installation " + guid, guid != null && guid.matches("[0-9A-F]{32}"));
        if (guid == null) return null;
        File tools = new File(dir, "GameCourier");
        check(app + " no hidden folder on the phone", !new File(dir, ".egstore").exists());
        check(app + " raw manifest kept", manifestSha.equals(sha1(Files.readAllBytes(new File(tools, "egl.manifest").toPath()))));
        String mancpn = read(new File(tools, "egl.mancpn"));
        check(app + " mancpn", mancpn.equals("{\n    \"AppName\": \"" + app + "\",\n    \"CatalogItemId\": \"" + g.catalogItemId
                + "\",\n    \"CatalogNamespace\": \"" + g.namespace + "\",\n    \"FormatVersion\": 0\n}"));
        String text = read(new File(new File(dir, "GameCourier"), "egl.item"));
        check(app + " entry in Python json.dump layout", text.startsWith("{\n    \"AppCategories\": [\n        \"public\",\n        \"games\",\n")
                && text.contains("\n    \"ChunkDbs\": [],\n") && text.endsWith("\n    \"bRequiresAuth\": true\n}"));
        Map<String, Object> e = Json.obj(Json.parse("{\"x\":" + text + "}"), "x");
        List<String> keys = new ArrayList<>(e.keySet());
        List<String> sorted = new ArrayList<>(keys);
        Collections.sort(sorted);
        check(app + " 39 sorted fields", keys.size() == 39 && keys.equals(sorted));
        boolean gamma = app.equals("AppGamma");
        String folderAttr = app.equals("AppAlpha") ? "AlphaQuest" : gamma ? "Gamma" : "";
        check(app + " entry fields", app.equals(e.get("AppName")) && app.equals(e.get("MainGameAppName")) && guid.equals(e.get("InstallationGuid"))
                && g.title.equals(e.get("DisplayName")) && m.buildVersion.equals(e.get("AppVersionString")) && m.launchExe.equals(e.get("LaunchExecutable"))
                && ((Number) e.get("InstallSize")).longValue() == m.installSize() && folderAttr.equals(e.get("MandatoryAppFolderName"))
                && g.catalogItemId.equals(e.get("CatalogItemId")) && g.namespace.equals(e.get("CatalogNamespace")) && "Live".equals(e.get("BuildLabel"))
                && "@@INSTALL@@".equals(e.get("InstallLocation")) && "@@INSTALL@@/.egstore".equals(e.get("ManifestLocation"))
                && "@@INSTALL@@/.egstore/bps".equals(e.get("StagingLocation")) && ((List<?>) e.get("BaseURLs")).size() == 2
                && Boolean.FALSE.equals(e.get("bNeedsValidation")) && Boolean.TRUE.equals(e.get("bRequiresAuth")));
        check(app + " offline/ownership " + e.get("bCanRunOffline") + "/" + e.get("OwnershipToken"),
                Boolean.valueOf(!gamma).equals(e.get("bCanRunOffline")) && (gamma ? "true" : "false").equals(e.get("OwnershipToken")));
        check(app + " installer files", read(new File(new File(dir, "GameCourier"), "apply.cs")).equals(PatchTool.SOURCE)
                && new File(dir, PatchTool.epicBatName()).isFile()
                && read(new File(dir, PatchTool.epicBatName())).contains("--egl \"%~dp0.\" --lang " + I18n.lang()));
        return guid;
    }

    static String onlyGuid(File dir) throws Exception {
        File item = new File(new File(dir, "GameCourier"), "egl.item");
        return item.isFile() ? Json.str(Json.parse(read(item)), "InstallationGuid") : null;
    }

    /** The real C# installer (compiled with mcs, run with mono) in --egl mode against a fake launcher data folder. */
    static void installerTests(File root, File alphaDir, File gammaDir, String guid, String source) throws Exception {
        File exe = new File(root, "egl_test.exe");
        check("installer compiles", runOut((String) null, "mcs", "-langversion:5", "-warnaserror", "-r:System.dll", "-out:" + exe, source).rc == 0);
        File data = new File(root, "egl-data");
        data.mkdirs();
        String[] q = {"--yes", "--lang", "en"};

        Out o = egl(exe, alphaDir, new File(root, "no-launcher"), null, q);
        check("no launcher: refused", o.rc == 1 && o.text.contains("was not found"));
        File empty = new File(root, "plain folder");
        empty.mkdirs();
        o = egl(exe, empty, data, null, q);
        check("folder without GameCourier data: refused", o.rc == 1 && o.text.contains("GameCourier folder"));
        o = egl(exe, gammaDir, data, null, q);
        check("missing launch exe: refused", o.rc == 1 && o.text.contains("Game/Bin/Secret.exe") && items(data).isEmpty());

        Files.write(new File(data, "OTHERGAME.item").toPath(), "{\n\t\"AppName\": \"Other\",\n\t\"InstallLocation\": \"C:\\\\Other\"\n}".getBytes(StandardCharsets.UTF_8));
        o = egl(exe, alphaDir, data, null, q);
        check("registered", o.rc == 0 && o.text.contains("Alpha Quest") && new File(data, guid + ".item").isFile());
        File eg = new File(alphaDir, ".egstore");
        check(".egstore created for the launcher", Arrays.equals(Files.readAllBytes(new File(eg, guid + ".manifest").toPath()),
                Files.readAllBytes(new File(new File(alphaDir, "GameCourier"), "egl.manifest").toPath()))
                && read(new File(eg, guid + ".mancpn")).equals(read(new File(new File(alphaDir, "GameCourier"), "egl.mancpn"))));
        checkEntry(new File(data, guid + ".item"), alphaDir, alphaDir.getParentFile());

        // the same game copied to a folder with non-ASCII letters: the one entry moves there
        File moved = new File(new File(root, "Мои игры"), "AlphaQuest");
        copy(alphaDir, moved);
        o = egl(exe, moved, data, null, q);
        check("re-registered in a non-ASCII folder", o.rc == 0 && items(data).size() == 2);
        checkEntry(new File(data, guid + ".item"), moved, alphaDir.getParentFile());
        check("entry of another game untouched", new File(data, "OTHERGAME.item").isFile());

        // an entry of the same game from the launcher itself, in another folder
        String stale = "{\n\t\"AppName\": \"AppAlpha\",\n\t\"InstallLocation\": \"D:\\\\Epic\\\\AlphaQuest\"\n}";
        Files.write(new File(data, "0123456789ABCDEF0123456789ABCDEF.item").toPath(), stale.getBytes(StandardCharsets.UTF_8));
        o = egl(exe, alphaDir, data, "n\n", "--lang", "en");
        check("asks before replacing another folder's entry; no keeps it", o.rc == 1 && o.text.contains("D:\\Epic\\AlphaQuest")
                && o.text.contains("Cancelled") && items(data).size() == 3);
        checkEntry(new File(data, guid + ".item"), moved, null);
        o = egl(exe, alphaDir, data, "y\n\n", "--lang", "ru");
        check("yes replaces it (Russian messages)", o.rc == 0 && o.text.contains("Готово") && items(data).size() == 2
                && !new File(data, "0123456789ABCDEF0123456789ABCDEF.item").exists());
        checkEntry(new File(data, guid + ".item"), alphaDir, null);

        // the new launcher (2026): installed games are lines in installations.jsonl in its data folder
        File v2 = new File(root, "eglv2");
        v2.mkdirs();
        o = eglNew(exe, moved, v2, null, q);
        check("new launcher without a game list: refused", o.rc == 1 && o.text.contains("installations.jsonl"));
        Map<String, Object> tpl = Json.obj(Json.parse("{\"x\":" + read(new File(new File(alphaDir, "GameCourier"), "egl.item")) + "}"), "x");
        String header = "{\"version\":1,\"writtenAt\":\"2026-11-24T13:01:11Z\",\"entries\":2}\n";
        String gta = "{\"installationId\":\"567C2A155CCF3CA1D6AFB3AFF3962325\",\"complete\":true,\"dir\":\"D:\\\\EpicGames\\\\GTAVEnhanced\",\"platform\":\"Windows\","
                + "\"namespace\":\"b0cd075465c44f87be3b505ac04a2e46\",\"itemId\":\"122e5e90b7b8424d930be8bc1a7e05fb\",\"artifactId\":\"8769e24080ea413b8ebca3f1b8c50951\","
                + "\"version\":\"1.0.1158.16_v7\",\"tags\":[\"\"],\"sidecar\":{\"revision\":0},\"launchCommand\":\"\",\"launchExecutable\":\"PlayGTAV.exe\",\"writtenAt\":\"2026-11-21T19:00:36Z\"}\n";
        String gone = "{\"installationId\":\"4C755DD2C0C9643488EC8B9AEDE9EE41\",\"deleted\":true,\"writtenAt\":\"2026-11-18T14:59:28Z\"}\n";
        File list = new File(v2, "installations.jsonl");
        String before = header + gta + gone;
        Files.write(list.toPath(), before.getBytes(StandardCharsets.UTF_8));
        File oldData = new File(root, "egl-data-unused");
        oldData.mkdirs();
        o = eglBoth(exe, moved, v2, oldData, q);
        String after = read(list);
        check("new launcher: registered, the old launcher's folder untouched", o.rc == 0 && o.text.contains("installations.jsonl.backup") && items(oldData).isEmpty());
        check("new launcher: earlier lines kept, one line added", after.startsWith(before) && after.endsWith("\n")
                && after.substring(before.length()).split("\n").length == 1);
        Map<String, Object> e = Json.obj(Json.parse("{\"x\":" + after.substring(before.length()).trim() + "}"), "x");
        check("new launcher line laid out like the launcher's own", new ArrayList<>(e.keySet()).equals(Arrays.asList("installationId", "complete", "dir", "platform",
                "namespace", "itemId", "artifactId", "version", "tags", "sidecar", "launchCommand", "launchExecutable", "writtenAt")));
        check("new launcher line values", guid.equals(e.get("installationId")) && Boolean.TRUE.equals(e.get("complete"))
                && moved.getAbsolutePath().equals(e.get("dir")) && "Windows".equals(e.get("platform"))
                && tpl.get("CatalogNamespace").equals(e.get("namespace")) && tpl.get("CatalogItemId").equals(e.get("itemId"))
                && tpl.get("AppName").equals(e.get("artifactId")) && tpl.get("AppVersionString").equals(e.get("version"))
                && tpl.get("LaunchExecutable").equals(e.get("launchExecutable")) && "".equals(e.get("launchCommand"))
                && Arrays.asList("").equals(e.get("tags")) && ((Number) Json.obj(e, "sidecar").get("revision")).intValue() == 0
                && String.valueOf(e.get("writtenAt")).matches("\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\dZ"));
        check("non-ASCII folder written as is", after.contains("Мои игры"));
        check("manifest in .egstore, backup of the list", Arrays.equals(Files.readAllBytes(new File(new File(moved, ".egstore"), guid + ".manifest").toPath()),
                Files.readAllBytes(new File(new File(moved, "GameCourier"), "egl.manifest").toPath()))
                && read(new File(new File(moved, "GameCourier"), "installations.jsonl.backup")).equals(before));

        // again in the same folder: the same installation, no "deleted" line
        o = eglNew(exe, moved, v2, null, q);
        String again = read(list).substring(after.length());
        check("same folder again: one line, same installation", o.rc == 0 && again.split("\n").length == 1 && again.contains("\"installationId\":\"" + guid + "\"")
                && !again.contains("deleted"));

        // the copy in another folder: asked first; "no" changes nothing
        String beforeAsk = read(list);
        o = eglNew(exe, alphaDir, v2, "n\n", "--lang", "en");
        check("new launcher: asks before moving the game's entry; no keeps it", o.rc == 1 && o.text.contains("Мои игры") && o.text.contains("Cancelled")
                && read(list).equals(beforeAsk));
        o = eglNew(exe, alphaDir, v2, null, q);
        String moveLines = read(list).substring(beforeAsk.length());
        check("moved to the other folder: the same installation now points there", o.rc == 0 && moveLines.split("\n").length == 1
                && moveLines.contains("\"dir\":\"" + alphaDir.getAbsolutePath() + "\""));

        // the launcher's own entry for this folder (an installation it started): its id is kept
        String own = "{\"installationId\":\"AAAABBBBCCCCDDDDEEEEFFFF00001111\",\"complete\":false,\"dir\":\"" + gammaDir.getParentFile().getAbsolutePath() + "/Other\","
                + "\"platform\":\"Windows\",\"namespace\":\"x\",\"itemId\":\"y\",\"artifactId\":\"z\",\"tags\":[\"\"],\"pendingVersion\":\"1\",\"writtenAt\":\"2026-11-30T10:00:00Z\"}";
        String ownHere = "{\"installationId\":\"0123456789ABCDEF0123456789ABCDEF\",\"complete\":false,\"dir\":\"" + alphaDir.getAbsolutePath() + "\",\"platform\":\"Windows\","
                + "\"namespace\":\"" + tpl.get("CatalogNamespace") + "\",\"itemId\":\"" + tpl.get("CatalogItemId") + "\",\"artifactId\":\"" + tpl.get("AppName") + "\","
                + "\"tags\":[\"\"],\"pendingVersion\":\"" + tpl.get("AppVersionString") + "\",\"pendingTags\":[\"\"],\"sidecar\":{\"revision\":0},"
                + "\"launchCommand\":\"\",\"launchExecutable\":\"x.exe\",\"writtenAt\":\"2026-11-30T10:01:00Z\"}";
        Files.write(list.toPath(), (header + own + "\n" + ownHere).getBytes(StandardCharsets.UTF_8));   // no newline at the end
        o = eglNew(exe, alphaDir, v2, null, q);
        String[] lines = read(list).split("\n");
        check("the launcher's own installation in this folder is completed, other games untouched", o.rc == 0 && lines.length == 4 && lines[2].equals(ownHere)
                && lines[3].contains("\"installationId\":\"0123456789ABCDEF0123456789ABCDEF\",\"complete\":true")
                && !read(list).contains("\"deleted\"")
                && new File(new File(alphaDir, ".egstore"), "0123456789ABCDEF0123456789ABCDEF.manifest").isFile());
    }

    /** The installed entry is the template with the three locations filled in. */
    static void checkEntry(File item, File dir, File unused) throws Exception {
        String text = read(item);
        Map<String, Object> e = Json.obj(Json.parse("{\"x\":" + text + "}"), "x");
        Map<String, Object> t = Json.obj(Json.parse("{\"x\":" + read(new File(new File(dir, "GameCourier"), "egl.item")) + "}"), "x");
        String loc = dir.getAbsolutePath();
        boolean same = e.keySet().equals(t.keySet());
        for (String k : t.keySet()) {
            if (k.equals("InstallLocation") || k.equals("ManifestLocation") || k.equals("StagingLocation")) continue;
            if (!Objects.equals(String.valueOf(e.get(k)), String.valueOf(t.get(k)))) { same = false; System.out.println("  differs: " + k); }
        }
        check("entry for " + loc, same && loc.equals(e.get("InstallLocation")) && (loc + "/.egstore").equals(e.get("ManifestLocation"))
                && (loc + "/.egstore/bps").equals(e.get("StagingLocation")) && !text.contains("@@") && text.matches("[\\x20-\\x7e\\n]*"));
    }

    static List<String> items(File data) {
        List<String> r = new ArrayList<>();
        File[] fs = data.listFiles();
        if (fs != null) for (File f : fs) if (f.getName().endsWith(".item")) r.add(f.getName());
        return r;
    }

    static final class Out { int rc; String text; }

    static Out eglNew(File exe, File dir, File data, String input, String... extra) throws Exception {
        List<String> cmd = new ArrayList<>(Arrays.asList("mono", exe.getPath(), "--egl", dir.getPath() + "/.", "--egl-new-data", data.getPath()));
        cmd.addAll(Arrays.asList(extra));
        return runOut(input, cmd.toArray(new String[0]));
    }

    static Out eglBoth(File exe, File dir, File newData, File oldData, String... extra) throws Exception {
        List<String> cmd = new ArrayList<>(Arrays.asList("mono", exe.getPath(), "--egl", dir.getPath() + "/.", "--egl-new-data", newData.getPath(),
                "--egl-data", oldData.getPath()));
        cmd.addAll(Arrays.asList(extra));
        return runOut(null, cmd.toArray(new String[0]));
    }

    static Out egl(File exe, File dir, File data, String input, String... extra) throws Exception {
        List<String> cmd = new ArrayList<>(Arrays.asList("mono", exe.getPath(), "--egl", dir.getPath() + "/.", "--egl-data", data.getPath()));
        cmd.addAll(Arrays.asList(extra));
        return runOut(input, cmd.toArray(new String[0]));
    }

    static Out runOut(String input, String... cmd) throws Exception {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        if (input != null) p.getOutputStream().write(input.getBytes(StandardCharsets.UTF_8));
        p.getOutputStream().close();
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        try (java.io.InputStream in = p.getInputStream()) { byte[] buf = new byte[8192]; int n; while ((n = in.read(buf)) > 0) bo.write(buf, 0, n); }
        Out o = new Out();
        o.rc = p.waitFor();
        o.text = new String(bo.toByteArray(), StandardCharsets.UTF_8);
        System.out.println("  [rc " + o.rc + "] " + o.text.trim().replace("\n", "\n  "));
        return o;
    }

    static void copy(File from, File to) throws Exception {
        to.mkdirs();
        File[] fs = from.listFiles();
        if (fs != null) for (File f : fs) {
            File t = new File(to, f.getName());
            if (f.isDirectory()) copy(f, t); else Files.copy(f.toPath(), t.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    static String read(File f) throws Exception { return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8); }

    static String sha1(byte[] d) throws Exception {
        StringBuilder b = new StringBuilder();
        for (byte x : MessageDigest.getInstance("SHA-1").digest(d)) b.append(String.format("%02x", x & 0xFF));
        return b.toString();
    }
}
