import com.h_ide4pda.gamecourier.core.*;

import java.io.File;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/**
 * Against fake_steam.py: full download with an interrupted session whose files are deleted (final verification
 * must catch it), then an update from build 777 to 778 built from the "laptop" appmanifest and installed with the
 * real C# installer (compiled with mcs, run with mono), plus the failure cases of the installer.
 */
public class PatchTest {
    static int fails = 0;
    static void check(String what, boolean ok) {
        if (!ok) fails++;
        System.out.println((ok ? "PASS " : "FAIL ") + what);
    }

    static final String CDN = "http://127.0.0.1:28080";

    public static void main(String[] args) throws Exception {
        I18n.setLanguage("ru");
        @SuppressWarnings("unchecked")
        Map<String, Object> exp = (Map<String, Object>) Json.parse(new String(Files.readAllBytes(Paths.get(args[0])), StandardCharsets.UTF_8));
        File work = new File(args[1]);
        File toolSource = new File(args[2]);
        deleteTree(work);
        work.mkdirs();
        control("version/1");
        control("delay/0");

        CMClient cm = new CMClient();
        cm.connectTo("127.0.0.1", 27999, false);
        cm.logOn("tester", "refresh.token.value");
        Library lib = new Library(cm);

        // ---------------------------------------------------------------- 1. full download, interrupted
        Library.AppDetails app1 = lib.details(1000);
        List<Library.Depot> sel = Library.select(app1, "russian", true);
        File laptop = new File(work, "laptop");
        control("delay/250");
        final Downloader[] holder = new Downloader[1];
        Downloader.Listener stopHalfway = new Downloader.Listener() {
            @Override public void onStatus(String s) { }
            @Override public void onProgress(long done, long total, long bps, int dc, int tc) {
                if (total > 0 && dc * 3 >= tc && dc > 0 && holder[0] != null) holder[0].stop();
            }
        };
        holder[0] = new Downloader(cm, app1, sel, "russian", laptop, stopHalfway);
        holder[0].setThreads(1);
        holder[0].run();
        check("first session stopped", holder[0].isStopped());
        File game = new File(laptop, "steamapps/common/Test Game Dir");
        int deleted = 0;
        for (File f : listFiles(game)) if (f.isFile() && f.length() > 0) { f.delete(); deleted++; }
        check("deleted " + deleted + " files between sessions", deleted > 0);
        control("delay/0");
        Downloader full = new Downloader(cm, app1, sel, "russian", laptop, quiet());
        full.setThreads(4);
        full.run();
        check("verification re-downloaded deleted files", Log.dump().contains("Re-downloading the chunks"));
        @SuppressWarnings("unchecked") Map<String, Object> v1 = (Map<String, Object>) exp.get("files");
        check("v1 files correct after resume", filesMatch(game, v1));

        // laptop-side details that must survive the update
        File acfFile = new File(laptop, "steamapps/appmanifest_1000.acf");
        String acfText = new String(Files.readAllBytes(acfFile.toPath()), StandardCharsets.UTF_8)
                .replace("\"LastPlayed\"\t\t\"0\"", "\"LastPlayed\"\t\t\"12345\"")
                .replace("\"AutoUpdateBehavior\"\t\t\"0\"", "\"AutoUpdateBehavior\"\t\t\"2\"")
                .replace("\"LauncherPath\"\t\t\"\"", "\"LauncherPath\"\t\t\"C:\\\\Program Files (x86)\\\\Steam\\\\steam.exe\"");
        Files.write(acfFile.toPath(), acfText.getBytes(StandardCharsets.UTF_8));
        File staticFile = new File(game, "data/static.dat");
        staticFile.setLastModified(1_000_000_000_000L);
        new File(game, "readonly.dat").setWritable(false);

        // ---------------------------------------------------------------- 2. build the update
        control("version/2");
        Library.AppDetails app2 = lib.details(1000);
        check("new build visible", app2.buildId == 778);
        SteamPatch.Installed in = SteamPatch.parseAcf(Files.readAllBytes(acfFile.toPath()));
        check("acf parsed: build " + in.buildId + ", depots " + in.depots.keySet() + ", lang " + in.language,
                in.buildId == 777 && in.depots.keySet().equals(new LinkedHashSet<>(Arrays.asList(1001, 1003, 1005))) && in.language.equals("russian"));
        List<Library.Depot> targets = SteamPatch.targets(app2, in);
        List<Integer> tids = new ArrayList<>();
        for (Library.Depot d : targets) tids.add(d.depotId);
        check("targets " + tids, tids.equals(Arrays.asList(1001, 1003, 1005, 1008)));
        check("not up to date", !SteamPatch.upToDate(app2, in, targets));
        check("changed depots 3", SteamPatch.changedDepots(in, targets) == 3);

        File patches = new File(work, "updates");
        control("delay/150");
        holder[0] = new Downloader(cm, app2, targets, in.language, patches, stopHalfway);
        holder[0].setThreads(1);
        holder[0].setPatchFrom(in);
        holder[0].run();
        check("patch session stopped", holder[0].isStopped());
        control("delay/0");
        Downloader pd = new Downloader(cm, app2, targets, in.language, patches, quiet());
        pd.setPatchFrom(in);
        pd.run();
        String lastLine = "";
        for (String line : Log.dump().split("\n")) if (line.contains("Patch chunks to download: ")) lastLine = line;
        File patchDir = pd.patchDir();
        SteamPatch.Plan plan = pd.lastPlan();
        check("patch dir name " + patchDir.getName(), patchDir.getName().equals("Test Game ™"));
        check("alreadyDownloaded sees it", SteamPatch.alreadyDownloaded(patchDir, 1000, 777, 778) && !SteamPatch.alreadyDownloaded(patchDir, 1000, 776, 778));

        // the same update again: nothing is downloaded
        Downloader again = new Downloader(cm, app2, targets, in.language, patches, quiet());
        again.setPatchFrom(in);
        again.run();
        check("second patch run reuses the finished update", Log.dump().contains("This update is already downloaded"));
        check("second patch run gives the plan", again.lastPlan() != null && again.lastPlan().changedFiles == 8);

        // a stale update of another plan in the folder is replaced
        File stale = new File(patchDir, "patch.txt");
        byte[] good = Files.readAllBytes(stale.toPath());
        Files.write(stale.toPath(), (new String(good, StandardCharsets.UTF_8).replace("BUILD\t777\t778", "BUILD\t700\t778")).getBytes(StandardCharsets.UTF_8));
        try (RandomAccessFile r = new RandomAccessFile(new File(patchDir, "data.bin"), "rw")) { r.seek(0); r.write(0x77); }
        Downloader fresh = new Downloader(cm, app2, targets, in.language, patches, quiet());
        fresh.setPatchFrom(in);
        fresh.run();
        check("stale update replaced", Arrays.equals(Files.readAllBytes(stale.toPath()), good) && Log.dump().lastIndexOf("Patch chunks to download: " + plan.needed.size() + " of " + plan.needed.size()) > Log.dump().lastIndexOf("This update is already downloaded"));
        check("plan: changed files " + plan.changedFiles, plan.changedFiles == 8);
        check("plan: deleted files " + plan.deletedFiles, plan.deletedFiles == 2);
        check("plan: reused chunks " + plan.reusedChunks, plan.reusedChunks >= 5);
        check("plan: download smaller than changed files (" + plan.dataSize + " < " + plan.changedBytes + ")", plan.dataSize < plan.changedBytes);
        java.util.regex.Matcher mm = java.util.regex.Pattern.compile("download: (\\d+) of (\\d+)").matcher(lastLine);
        check("patch resumed with fewer chunks left: " + lastLine.trim(), mm.find() && Integer.parseInt(mm.group(1)) < Integer.parseInt(mm.group(2)));
        for (String n : new String[]{"patch.txt", "data.bin", "apply.cs", "Установить обновление.bat", "КАК УСТАНОВИТЬ.txt"})
            check("patch has " + n, new File(patchDir, n).isFile());
        check("state removed", !new File(patchDir, ".state").exists());
        check("apply.cs is the tested source", Arrays.equals(Files.readAllBytes(new File(patchDir, "apply.cs").toPath()), Files.readAllBytes(toolSource.toPath())));
        String bat = new String(Files.readAllBytes(new File(patchDir, PatchTool.batName()).toPath()), StandardCharsets.US_ASCII);
        check("bat has CRLF line ends", bat.contains("\r\n") && !bat.replace("\r\n", "").contains("\n"));
        check("bat passes the phone language", bat.contains("--lang ru"));
        System.out.println(new String(Files.readAllBytes(new File(patchDir, "patch.txt").toPath()), StandardCharsets.UTF_8));

        File exe = new File(work, "gamecourier_patch.exe");
        int rc = run("mcs", "-langversion:5", "-warnaserror", "-r:System.dll", "-out:" + exe, new File(patchDir, "apply.cs").getPath());
        check("installer compiles as C# 5", rc == 0);

        @SuppressWarnings("unchecked") Map<String, Object> v2 = (Map<String, Object>) exp.get("files_v2");
        @SuppressWarnings("unchecked") List<Object> gone = (List<Object>) exp.get("deleted_v2");

        // ---------------------------------------------------------------- 3. failure cases
        File bad = new File(work, "laptop-bad");
        copyTree(laptop, bad);
        File badGame = new File(bad, "steamapps/common/Test Game Dir");
        try (RandomAccessFile r = new RandomAccessFile(new File(badGame, "data/big.dat"), "rw")) { r.seek(256 * 1024 + 10); r.write(0x55); }
        Map<String, String> before = hashTree(bad);
        Output o = apply(exe, patchDir, new File(bad, "steamapps"));
        check("differing local file -> failure (rc " + o.rc + ")", o.rc == 1 && o.text.contains("отличается от сборки 777"));
        check("differing local file -> nothing changed", hashTree(bad).equals(before));

        File patchCopy = new File(work, "patch-truncated");
        copyTree(patchDir, patchCopy);
        try (RandomAccessFile r = new RandomAccessFile(new File(patchCopy, "data.bin"), "rw")) { r.setLength(r.length() - 1); }
        File l2 = new File(work, "laptop-2");
        copyTree(laptop, l2);
        Map<String, String> before2 = hashTree(l2);
        o = apply(exe, patchCopy, new File(l2, "steamapps"));
        check("truncated data.bin -> failure", o.rc == 1 && o.text.contains("data.bin неполный"));
        check("truncated data.bin -> nothing changed", hashTree(l2).equals(before2));

        File patchFlip = new File(work, "patch-flipped");
        copyTree(patchDir, patchFlip);
        if (plan.dataSize > 0) {
            try (RandomAccessFile r = new RandomAccessFile(new File(patchFlip, "data.bin"), "rw")) { r.seek(plan.dataSize / 2); int b = r.read(); r.seek(plan.dataSize / 2); r.write(b ^ 1); }
            o = apply(exe, patchFlip, new File(l2, "steamapps"));
            check("damaged data.bin -> failure", o.rc == 1 && o.text.contains("скопировалась с ошибками"));
            check("damaged data.bin -> nothing changed, no temp files", hashTree(l2).equals(before2));
        }

        // interrupted between build and swap, then finished by a second run
        File patchInt = new File(work, "patch-interrupted");
        copyTree(patchDir, patchInt);
        o = runOut("mono", exe.getPath(), patchInt.getPath(), "--steamapps", new File(l2, "steamapps").getPath(), "--yes", "--test-stop-after-build", "--lang", "ru");
        check("stopped after build (rc " + o.rc + ")", o.rc == 3 && new File(patchInt, ".sdlstate").isFile());
        o = apply(exe, patchInt, new File(l2, "steamapps"));
        check("resumed install succeeds", o.rc == 0 && o.text.contains("Продолжаю прерванную установку"));
        check("resumed install: files are v2", filesMatch(new File(l2, "steamapps/common/Test Game Dir"), v2));

        // ---------------------------------------------------------------- 4. the real install
        long staticBefore = staticFile.lastModified();
        o = apply(exe, patchDir, new File(laptop, "steamapps"));
        System.out.println(o.text);
        check("install succeeds", o.rc == 0);
        check("all v2 files correct", filesMatch(game, v2));
        for (Object g : gone) check("deleted " + g, !new File(game, (String) g).exists());
        check("new directory", new File(game, "newdir").isDirectory());
        check("unchanged file untouched", staticFile.lastModified() == staticBefore);
        check("no temp files left", noTemp(game));
        check("state file removed", !new File(patchDir, ".sdlstate").exists());
        check("acf backup", new File(patchDir, "appmanifest_1000_777.acf.backup").isFile());

        KV acf = KV.parseText(Files.readAllBytes(acfFile.toPath()));
        @SuppressWarnings("unchecked") Map<String, Object> g2 = (Map<String, Object>) exp.get("gids_v2");
        @SuppressWarnings("unchecked") Map<String, Object> s2 = (Map<String, Object>) exp.get("sizes_v2");
        check("acf buildid 778", "778".equals(acf.str("buildid")));
        check("acf StateFlags 4", "4".equals(acf.str("StateFlags")));
        for (String d : new String[]{"1001", "1003", "1005", "1008"}) {
            KV e = acf.get("InstalledDepots").get(d);
            check("acf depot " + d + " manifest", String.valueOf(g2.get(d)).equals(e.str("manifest")));
            check("acf depot " + d + " size", String.valueOf(s2.get(d)).equals(e.str("size")));
        }
        check("acf dlc kept", "1100".equals(acf.get("InstalledDepots").get("1005").str("dlcappid")));
        check("acf LastPlayed kept", "12345".equals(acf.str("LastPlayed")));
        check("acf AutoUpdateBehavior kept", "2".equals(acf.str("AutoUpdateBehavior")));
        check("acf escaped path kept", "C:\\Program Files (x86)\\Steam\\steam.exe".equals(acf.str("LauncherPath")));
        check("acf language kept", "russian".equals(acf.get("UserConfig").str("language")));
        long sum = 0;
        for (KV e : acf.get("InstalledDepots").children) sum += e.num("size", 0);
        check("acf SizeOnDisk", String.valueOf(sum).equals(acf.str("SizeOnDisk")));

        o = apply(exe, patchDir, new File(laptop, "steamapps"));
        check("second run: already up to date", o.rc == 0 && o.text.contains("уже обновлена"));

        SteamPatch.Installed after = SteamPatch.parseAcf(Files.readAllBytes(acfFile.toPath()));
        check("app now sees laptop as up to date", SteamPatch.upToDate(app2, after, SteamPatch.targets(app2, after)));

        // a patch for another version is refused
        File other = new File(work, "laptop-other");
        copyTree(bad, other);
        String t = new String(Files.readAllBytes(new File(other, "steamapps/appmanifest_1000.acf").toPath()), StandardCharsets.UTF_8).replace("\"buildid\"\t\t\"777\"", "\"buildid\"\t\t\"700\"");
        Files.write(new File(other, "steamapps/appmanifest_1000.acf").toPath(), t.getBytes(StandardCharsets.UTF_8));
        o = apply(exe, patchDir, new File(other, "steamapps"));
        check("other version refused", o.rc == 1 && o.text.contains("другой версии"));
        for (String[] l : new String[][]{{"en", "another version"}, {"uk", "іншої версії"}, {"pl", "innej wersji"}}) {
            o = runOut("mono", exe.getPath(), patchDir.getPath(), "--steamapps", new File(other, "steamapps").getPath(), "--yes", "--lang", l[0]);
            check("installer speaks " + l[0], o.rc == 1 && o.text.contains(l[1]));
        }

        // the phone's language changes: an update downloaded again keeps one set of help files, in the new language
        I18n.setLanguage("en");
        Downloader relang = new Downloader(cm, app2, targets, in.language, patches, quiet());
        relang.setPatchFrom(in);
        relang.run();
        check("help files follow the language", new File(patchDir, "Install update.bat").isFile() && new File(patchDir, "HOW TO INSTALL.txt").isFile()
                && !new File(patchDir, "Установить обновление.bat").exists() && !new File(patchDir, "КАК УСТАНОВИТЬ.txt").exists());
        I18n.setLanguage("ru");

        // ---------------------------------------------------------------- 6. a language Steam installs no depots for
        // The computer has the English depot, but its appmanifest says "german" (GameCourier before 0.7.3): this game has
        // depots for English and Russian only, so Steam would install neither and delete the English files. An update
        // with no files fixes the language.
        File wrongLaptop = new File(work, "laptop-language");
        copyTree(laptop, wrongLaptop);
        File wrongAcf = new File(wrongLaptop, "steamapps/appmanifest_1000.acf");
        KV w = KV.parseText(Files.readAllBytes(wrongAcf.toPath()));
        w.get("InstalledDepots").children.removeIf(k -> k.name.equals("1003"));
        w.get("InstalledDepots").addSection("1002").add("manifest", String.valueOf(g2.get("1002"))).add("size", String.valueOf(s2.get("1002")));
        for (String sec : new String[]{"UserConfig", "MountedConfig"}) if (w.get(sec).valid()) w.get(sec).get("language").value = "german";
        Files.write(wrongAcf.toPath(), w.toText().getBytes(StandardCharsets.UTF_8));
        SteamPatch.Installed wl = SteamPatch.parseAcf(Files.readAllBytes(wrongAcf.toPath()));
        List<Library.Depot> wt = SteamPatch.targets(app2, wl);
        check("wrong language: up to date, language to fix", SteamPatch.upToDate(app2, wl, wt) && "english".equals(SteamPatch.languageFix(app2, wl)));
        Downloader fix = new Downloader(cm, app2, wt, wl.language, new File(work, "updates-language"), quiet());
        fix.setPatchFrom(wl);
        fix.run();
        File fixDir = fix.patchDir();
        String fixPlan = new String(Files.readAllBytes(new File(fixDir, "patch.txt").toPath()), StandardCharsets.UTF_8);
        check("language fix: a plan with no files", fixPlan.contains("\nLANG\tgerman\tenglish\n") && fixPlan.contains("\nDATA\t0\n")
                && fix.lastPlan().changedFiles == 0 && new File(fixDir, "data.bin").isFile() && new File(fixDir, "data.bin").length() == 0
                && "english".equals(fix.lastPlan().languageTo));
        Output lo = apply(exe, fixDir, new File(wrongLaptop, "steamapps"));
        KV fixed = KV.parseText(Files.readAllBytes(wrongAcf.toPath()));
        check("installer fixed the language", lo.rc == 0 && lo.text.contains("german → english")
                && "english".equals(fixed.get("UserConfig").str("language")) && "english".equals(fixed.get("MountedConfig").str("language"))
                && new File(fixDir, "appmanifest_1000_778.acf.backup").isFile() && "778".equals(fixed.str("buildid")));
        lo = apply(exe, fixDir, new File(wrongLaptop, "steamapps"));
        check("second run: nothing more to do", lo.rc == 0 && lo.text.contains("уже обновлена") && !lo.text.contains("german →"));
        SteamPatch.Installed fl = SteamPatch.parseAcf(Files.readAllBytes(wrongAcf.toPath()));
        check("the phone sees nothing to fix now", SteamPatch.languageFix(app2, fl) == null && SteamPatch.upToDate(app2, fl, SteamPatch.targets(app2, fl)));

        // ---------------------------------------------------------------- 7. DLC: switched off on download, added later
        // The game with every DLC: nothing is switched off.
        KV withAll = KV.parseText(Files.readAllBytes(acfFile.toPath()));
        check("download with the DLC: no DisabledDLC", withAll.get("UserConfig").str("DisabledDLC") == null && withAll.get("MountedConfig").str("DisabledDLC") == null);
        // Build 778 without the owned DLC 1100: the appmanifest switches it off as Steam does when its box is unticked,
        // so Steam does not download it on its own. DLC 1200 is not on the account and is not listed.
        List<Library.Depot> noDlc = Library.select(app2, "russian", Collections.<Integer>emptySet());
        File noDlcLaptop = new File(work, "laptop-nodlc");
        Downloader nd = new Downloader(cm, app2, noDlc, "russian", noDlcLaptop, quiet());
        nd.run();
        File ndAcf = new File(noDlcLaptop, "steamapps/appmanifest_1000.acf");
        KV na = KV.parseText(Files.readAllBytes(ndAcf.toPath()));
        check("download without the DLC: DisabledDLC 1100 in both sections", "1100".equals(na.get("UserConfig").str("DisabledDLC"))
                && "1100".equals(na.get("MountedConfig").str("DisabledDLC")) && !na.get("InstalledDepots").get("1005").valid());
        // another DLC switched off on the computer stays switched off after the install
        for (String sec : new String[]{"UserConfig", "MountedConfig"}) na.get(sec).get("DisabledDLC").value = "999,1100";
        Files.write(ndAcf.toPath(), na.toText().getBytes(StandardCharsets.UTF_8));
        SteamPatch.Installed ni = SteamPatch.parseAcf(Files.readAllBytes(ndAcf.toPath()));
        check("DisabledDLC parsed " + ni.disabledDlc, ni.disabledDlc.equals(new LinkedHashSet<>(Arrays.asList(999, 1100))));
        List<Library.Dlc> miss = SteamPatch.missingDlc(app2, ni);
        check("missing owned DLC: 1100 only", miss.size() == 1 && miss.get(0).appId == 1100);
        List<Library.Depot> plain = SteamPatch.targets(app2, ni);
        check("without a DLC to add: up to date", SteamPatch.upToDate(app2, ni, plain));
        List<Library.Depot> withDlc = SteamPatch.targets(app2, ni, Collections.singleton(1100));
        List<Integer> wids = new ArrayList<>();
        for (Library.Depot d : withDlc) wids.add(d.depotId);
        check("with DLC 1100: its depot joins " + wids, wids.contains(1005) && wids.size() == plain.size() + 1 && !SteamPatch.upToDate(app2, ni, withDlc));
        Downloader ad = new Downloader(cm, app2, withDlc, ni.language, new File(work, "updates-dlc"), quiet());
        ad.setPatchFrom(ni);
        ad.run();
        File adDir = ad.patchDir();
        String adPlan = new String(Files.readAllBytes(new File(adDir, "patch.txt").toPath()), StandardCharsets.UTF_8);
        check("DLC plan: same build, depot 1005 of DLC 1100 is new", adPlan.contains("\nBUILD\t778\t778\n")
                && adPlan.contains("\nDEPOT\t1005\t0\t" + g2.get("1005") + "\t") && adPlan.matches("(?s).*\nDEPOT\t1005\t[^\n]*\t1100\t1\n.*"));
        check("DLC plan: only the DLC's file, nothing deleted", ad.lastPlan().changedFiles == 1 && ad.lastPlan().deletedFiles == 0);
        check("alreadyDownloaded tells the DLC update apart", SteamPatch.alreadyDownloaded(adDir, 1000, 778, 778, withDlc)
                && !SteamPatch.alreadyDownloaded(adDir, 1000, 778, 778, plain) && SteamPatch.alreadyDownloaded(adDir, 1000, 778, 778));
        Output dlcOut = apply(exe, adDir, new File(noDlcLaptop, "steamapps"));
        System.out.println(dlcOut.text);
        check("DLC install succeeds and says so", dlcOut.rc == 0 && dlcOut.text.contains("DLC включены в Steam: 1100"));
        check("game with the DLC has every v2 file", filesMatch(new File(noDlcLaptop, "steamapps/common/Test Game Dir"), v2));
        KV da = KV.parseText(Files.readAllBytes(ndAcf.toPath()));
        check("acf: DLC depot with dlcappid", "1100".equals(da.get("InstalledDepots").get("1005").str("dlcappid"))
                && String.valueOf(g2.get("1005")).equals(da.get("InstalledDepots").get("1005").str("manifest")));
        check("acf: DLC 1100 switched on, 999 still off", "999".equals(da.get("UserConfig").str("DisabledDLC")) && "999".equals(da.get("MountedConfig").str("DisabledDLC")));
        check("acf: the optional DLC listed in optionaldlc", "1100".equals(da.get("UserConfig").str("optionaldlc")) && "1100".equals(da.get("MountedConfig").str("optionaldlc"))
                && adPlan.matches("(?s).*\nDEPOT\t1005\t[^\n]*\t1100\t1\n.*"));
        SteamPatch.Installed di = SteamPatch.parseAcf(Files.readAllBytes(ndAcf.toPath()));
        check("the phone sees the DLC installed", SteamPatch.missingDlc(app2, di).isEmpty() && SteamPatch.upToDate(app2, di, SteamPatch.targets(app2, di)));
        Output dlcAgain = apply(exe, adDir, new File(noDlcLaptop, "steamapps"));
        check("second DLC run: nothing more to do", dlcAgain.rc == 0 && dlcAgain.text.contains("уже обновлена"));
        // an optional DLC installed but missing from optionaldlc (an install by an earlier app): the next run adds it
        KV lost = KV.parseText(Files.readAllBytes(ndAcf.toPath()));
        for (String sec : new String[]{"UserConfig", "MountedConfig"}) lost.get(sec).children.removeIf(k -> k.name.equals("optionaldlc"));
        Files.write(ndAcf.toPath(), lost.toText().getBytes(StandardCharsets.UTF_8));
        Output fixOpt = apply(exe, adDir, new File(noDlcLaptop, "steamapps"));
        KV fo = KV.parseText(Files.readAllBytes(ndAcf.toPath()));
        check("already installed, optionaldlc missing: added", fixOpt.rc == 0 && fixOpt.text.contains("DLC включены в Steam: 1100")
                && "1100".equals(fo.get("UserConfig").str("optionaldlc")) && "1100".equals(fo.get("MountedConfig").str("optionaldlc")));
        // a regular DLC (not optional) gets no optionaldlc entry
        File regDir = new File(work, "updates-dlc-regular");
        copyTree(adDir, regDir);
        String regPlan = adPlan.replaceAll("(?m)^(DEPOT\t1005\t[^\n]*\t1100)\t1$", "$1\t0");
        Files.write(new File(regDir, "patch.txt").toPath(), regPlan.getBytes(StandardCharsets.UTF_8));
        File regLaptop = new File(work, "laptop-nodlc-regular");
        new Downloader(cm, app2, noDlc, "russian", regLaptop, quiet()).run();
        Output ro = apply(exe, regDir, new File(regLaptop, "steamapps"));
        KV rk = KV.parseText(Files.readAllBytes(new File(regLaptop, "steamapps/appmanifest_1000.acf").toPath()));
        check("regular DLC: switched on without optionaldlc", ro.rc == 0 && !regPlan.equals(adPlan) && rk.get("UserConfig").str("optionaldlc") == null
                && rk.get("UserConfig").str("DisabledDLC") == null && "1100".equals(rk.get("InstalledDepots").get("1005").str("dlcappid")));

        // ---------------------------------------------------------------- 7b. update + DLC, installed where the game is newer already
        // The update is made from a computer at build 777 without the DLC, with the DLC ticked. On a computer that
        // already has build 778 (updated elsewhere) only the DLC's depot is installed; at 777 the whole update is.
        KV old777 = KV.parseText(Files.readAllBytes(new File(patchDir, "appmanifest_1000_777.acf.backup").toPath()));
        old777.get("InstalledDepots").children.removeIf(k -> k.name.equals("1005"));
        for (String sec : new String[]{"UserConfig", "MountedConfig"}) if (old777.get(sec).valid()) old777.get(sec).add("DisabledDLC", "1100");
        SteamPatch.Installed in777 = SteamPatch.parseAcf(old777.toText().getBytes(StandardCharsets.UTF_8));
        List<Library.Depot> t777 = SteamPatch.targets(app2, in777, Collections.singleton(1100));
        Downloader both = new Downloader(cm, app2, t777, in777.language, new File(work, "updates-777-dlc"), quiet());
        both.setPatchFrom(in777);
        both.run();
        File bothDir = both.patchDir();
        String bothPlan = new String(Files.readAllBytes(new File(bothDir, "patch.txt").toPath()), StandardCharsets.UTF_8);
        check("plan files carry their depot", bothPlan.matches("(?s).*\nFILE\t[^\n]*pack1\\.dat\t\\d+\t[0-9a-f-]+\t1005\n.*")
                && bothPlan.matches("(?s).*\nFILE\t[^\n]*game\\.exe\t\\d+\t[0-9a-f-]+\t1001\n.*"));
        // the same update downloaded by an app whose plan had no depots: the data stays, the plan gets them
        File bothData = new File(bothDir, "data.bin");
        String dataSha = sha1(Files.readAllBytes(bothData.toPath()));
        long dataTime = bothData.lastModified();
        Files.write(new File(bothDir, "patch.txt").toPath(), bothPlan.replaceAll("(?m)^(FILE\t[^\t\n]*\t[^\t\n]*\t[^\t\n]*)\t\\d+$", "$1")
                .replaceAll("(?m)^(DEPOT(\t[^\t\n]*){5})\t[01]$", "$1").getBytes(StandardCharsets.UTF_8));
        check("old-format plan written", !new String(Files.readAllBytes(new File(bothDir, "patch.txt").toPath()), StandardCharsets.UTF_8).contains("\t1005\n"));
        Downloader again2 = new Downloader(cm, app2, t777, in777.language, new File(work, "updates-777-dlc"), quiet());
        again2.setPatchFrom(in777);
        again2.run();
        check("old-format plan: nothing downloaded again, plan replaced", Log.dump().contains("its plan now names the depot of each file")
                && sha1(Files.readAllBytes(bothData.toPath())).equals(dataSha) && bothData.lastModified() == dataTime
                && new String(Files.readAllBytes(new File(bothDir, "patch.txt").toPath()), StandardCharsets.UTF_8).equals(bothPlan));
        // the plan of the previous build had the depot of each file, but no optional-DLC flag: kept as well
        Files.write(new File(bothDir, "patch.txt").toPath(), bothPlan.replaceAll("(?m)^(DEPOT(\t[^\t\n]*){5})\t[01]$", "$1").getBytes(StandardCharsets.UTF_8));
        Downloader again3 = new Downloader(cm, app2, t777, in777.language, new File(work, "updates-777-dlc"), quiet());
        again3.setPatchFrom(in777);
        again3.run();
        check("plan without optional flags: nothing downloaded again, plan replaced", sha1(Files.readAllBytes(bothData.toPath())).equals(dataSha)
                && bothData.lastModified() == dataTime && new String(Files.readAllBytes(new File(bothDir, "patch.txt").toPath()), StandardCharsets.UTF_8).equals(bothPlan));
        // a computer at 778 without the DLC
        File newer = new File(work, "laptop-778-nodlc");
        new Downloader(cm, app2, noDlc, "russian", newer, quiet()).run();
        Map<String, String> newerBefore = hashTree(new File(newer, "steamapps/common/Test Game Dir"));
        Output po = apply(exe, bothDir, new File(newer, "steamapps"));
        System.out.println(po.text);
        check("newer computer: only the DLC is installed", po.rc == 0 && po.text.contains("уже обновлена до сборки 778") && po.text.contains("депо 1005")
                && po.text.contains("DLC включены в Steam: 1100"));
        Map<String, String> newerAfter = hashTree(new File(newer, "steamapps/common/Test Game Dir"));
        newerAfter.remove("dlc/pack1.dat".replace('/', File.separatorChar));
        check("newer computer: the game's own files untouched, the DLC file right", newerAfter.equals(newerBefore)
                && filesMatch(new File(newer, "steamapps/common/Test Game Dir"), v2));
        KV na2 = KV.parseText(Files.readAllBytes(new File(newer, "steamapps/appmanifest_1000.acf").toPath()));
        check("newer computer: acf has the DLC, switched on, build 778", "1100".equals(na2.get("InstalledDepots").get("1005").str("dlcappid"))
                && na2.get("UserConfig").str("DisabledDLC") == null && "1100".equals(na2.get("UserConfig").str("optionaldlc")) && "778".equals(na2.str("buildid")));
        // a computer at 777 without the DLC: the whole update and the DLC
        File older = new File(work, "laptop-777-nodlc");
        new Downloader(cm, app1, Library.select(app1, "russian", Collections.<Integer>emptySet()), "russian", older, quiet()).run();
        Output oo = apply(exe, bothDir, new File(older, "steamapps"));
        KV oa = KV.parseText(Files.readAllBytes(new File(older, "steamapps/appmanifest_1000.acf").toPath()));
        check("older computer: update and DLC", oo.rc == 0 && !oo.text.contains("уже обновлена до сборки")
                && filesMatch(new File(older, "steamapps/common/Test Game Dir"), v2) && "778".equals(oa.str("buildid"))
                && "1100".equals(oa.get("InstalledDepots").get("1005").str("dlcappid")) && oa.get("MountedConfig").str("DisabledDLC") == null);
        // a computer at 778 that has another version of a depot of the game: refused, nothing changed
        File odd = new File(work, "laptop-778-odd");
        copyTree(newer, odd);
        File oddAcf = new File(odd, "steamapps/appmanifest_1000.acf");
        KV ok = KV.parseText(Files.readAllBytes(oddAcf.toPath()));
        ok.get("InstalledDepots").children.removeIf(k -> k.name.equals("1005"));
        ok.get("InstalledDepots").get("1003").get("manifest").value = "123";
        Files.write(oddAcf.toPath(), ok.toText().getBytes(StandardCharsets.UTF_8));
        Map<String, String> oddBefore = hashTree(odd);
        Output xo = apply(exe, bothDir, new File(odd, "steamapps"));
        check("778 with another depot version: refused, nothing changed", xo.rc == 1 && hashTree(odd).equals(oddBefore));

        // ---------------------------------------------------------------- 8. Workshop items
        @SuppressWarnings("unchecked") Map<String, Object> wsFiles = (Map<String, Object>) exp.get("ws_files");
        @SuppressWarnings("unchecked") Map<String, Object> wsGids = (Map<String, Object>) exp.get("ws_gids");
        @SuppressWarnings("unchecked") Map<String, Object> wsSizes = (Map<String, Object>) exp.get("ws_sizes");
        check("workshop: the game has one, no workshopdepot", app2.hasWorkshop && app2.workshopDepot == 0);
        check("workshop links", Workshop.parseId("https://steamcommunity.com/sharedfiles/filedetails/?id=3070212801&searchtext=") == 3070212801L
                && Workshop.parseId("steamcommunity.com/workshop/filedetails/?l=russian&id=123456") == 123456L
                && Workshop.parseId(" 987654 ") == 987654L && Workshop.parseId("no number") == 0 && Workshop.parseId("https://store.steampowered.com/app/730/") == 0);
        List<Workshop.Item> subs = Workshop.subscriptions(cm, 1000);
        List<Long> subIds = new ArrayList<>();
        for (Workshop.Item it : subs) subIds.add(it.id);
        check("subscriptions over two pages " + subIds, subIds.equals(Arrays.asList(9001L, 9002L, 9003L)));
        Workshop.Item map = subs.get(0), skin = subs.get(1), legacy = subs.get(2);
        check("item details: manifest, size, time, title", map.downloadable() && String.valueOf(wsGids.get("9001")).equals(Long.toUnsignedString(map.manifest))
                && map.fileSize == ((Number) wsSizes.get("9001")).longValue() && map.timeUpdated == 1700001000L && "Test Map".equals(map.title) && map.appId == 1000);
        check("an old item kept as one web file", legacy.legacy() && legacy.downloadable() && legacy.manifest == 0
                && legacy.ugcHandle == 575691590883977885L && "575691590883977885_legacy.bin".equals(legacy.legacyFileName()));
        List<Workshop.Item> det = Workshop.details(cm, Arrays.asList(9004L, 12345L));
        check("details: another game's item and an unknown one", det.size() == 2 && det.get(0).appId == 2000 && det.get(1).result != 1);
        check("a game without workshop_visible has none", !lib.details(2000).hasWorkshop);

        // the folder on the phone: an item no longer wanted and a file an item no longer has are cleaned up
        File wsDir = new File(work, "updates-ws/Test Game ™ (мастерская)");
        new File(wsDir, "5555").mkdirs();
        Files.write(new File(wsDir, "5555/old.bin").toPath(), new byte[10]);
        new File(wsDir, "9001").mkdirs();
        Files.write(new File(wsDir, "9001/not in the item.txt").toPath(), new byte[10]);
        Downloader wd = new Downloader(cm, app2, new ArrayList<Library.Depot>(), "russian", new File(work, "updates-ws"), quiet());
        new File(wsDir, "9003").mkdirs();
        Files.write(new File(wsDir, "9003/left from before.txt").toPath(), new byte[3]);
        wd.setWorkshop(Arrays.asList(map, skin, legacy), wsDir);
        wd.run();
        // the fake content server only gives the item manifests without a request code, as Steam does not issue one for them here
        boolean wsOk = true;
        for (Map.Entry<String, Object> e : wsFiles.entrySet()) {
            @SuppressWarnings("unchecked") Map<String, Object> files = (Map<String, Object>) e.getValue();
            wsOk &= filesMatch(new File(wsDir, e.getKey()), files);
        }
        check("workshop items downloaded and verified", wsOk);
        check("stale item and stale files removed", !new File(wsDir, "5555").exists() && !new File(wsDir, "9001/not in the item.txt").exists()
                && !new File(wsDir, "9003/left from before.txt").exists());
        check("workshop size " + wd.workshopBytes(), wd.workshopBytes() == ((Number) wsSizes.get("9001")).longValue() + ((Number) wsSizes.get("9002")).longValue() + legacy.fileSize);
        String wsList = new String(Files.readAllBytes(new File(wsDir, "workshop.txt").toPath()), StandardCharsets.UTF_8);
        System.out.println(wsList);
        check("workshop.txt: app, account, items, end", wsList.startsWith("GAMECOURIER-WORKSHOP\t1\nAPP\t1000\t")
                && wsList.contains("\nACCOUNT\t" + (cm.steamId() & 0xFFFFFFFFL) + "\n")
                && wsList.contains("\nITEM\t9002\t" + wsGids.get("9002") + "\t1700002000\t" + wsSizes.get("9002") + "\tSkin Pack v2\n")
                && wsList.contains("\nITEM\t9003\t-1\t1600000000\t" + legacy.fileSize + "\tOld Single File\t575691590883977885\nF\t9003\t" + legacy.fileSize + "\t")
                && wsList.endsWith("END\n"));
        check("workshop.txt item ids for this game only", Workshop.downloadedIds(wsList.getBytes(StandardCharsets.UTF_8), 1000).equals(Arrays.asList(9001L, 9002L, 9003L))
                && Workshop.downloadedIds(wsList.getBytes(StandardCharsets.UTF_8), 730).isEmpty());
        check("workshop folder has the installer", new File(wsDir, "Установить предметы мастерской.bat").isFile()
                && Arrays.equals(Files.readAllBytes(new File(wsDir, "apply.cs").toPath()), Files.readAllBytes(toolSource.toPath())));

        // the computer: an older version of 9002 and another item 8000 installed already
        File wsLaptop = new File(work, "laptop-ws");
        copyTree(laptop, wsLaptop);
        File wsContent = new File(wsLaptop, "steamapps/workshop/content/1000");
        new File(wsContent, "9002").mkdirs();
        Files.write(new File(wsContent, "9002/old version.txt").toPath(), "old".getBytes(StandardCharsets.UTF_8));
        new File(wsContent, "8000").mkdirs();
        Files.write(new File(wsContent, "8000/keep.txt").toPath(), "keep".getBytes(StandardCharsets.UTF_8));
        File wsAcf = new File(wsLaptop, "steamapps/workshop/appworkshop_1000.acf");
        String oldAcf = "\"AppWorkshop\"\n{\n\t\"appid\"\t\t\"1000\"\n\t\"SizeOnDisk\"\t\t\"7\"\n\t\"NeedsUpdate\"\t\t\"0\"\n\t\"NeedsDownload\"\t\t\"0\"\n"
                + "\t\"TimeLastUpdated\"\t\t\"1600000000\"\n\t\"TimeLastAppRan\"\t\t\"1600000500\"\n"
                + "\t\"WorkshopItemsInstalled\"\n\t{\n\t\t\"9002\"\n\t\t{\n\t\t\t\"size\"\t\t\"3\"\n\t\t\t\"timeupdated\"\t\t\"1600000000\"\n\t\t\t\"manifest\"\t\t\"111\"\n\t\t}\n"
                + "\t\t\"8000\"\n\t\t{\n\t\t\t\"size\"\t\t\"4\"\n\t\t\t\"timeupdated\"\t\t\"1500000000\"\n\t\t\t\"manifest\"\t\t\"222\"\n\t\t}\n\t}\n"
                + "\t\"WorkshopItemDetails\"\n\t{\n\t\t\"8000\"\n\t\t{\n\t\t\t\"manifest\"\t\t\"222\"\n\t\t\t\"timeupdated\"\t\t\"1500000000\"\n\t\t\t\"timetouched\"\t\t\"1600000100\"\n\t\t\t\"subscribedby\"\t\t\"1\"\n\t\t}\n\t}\n}\n";
        Files.write(wsAcf.toPath(), oldAcf.getBytes(StandardCharsets.UTF_8));
        Workshop.Installed pcWs = Workshop.parseAcf(Files.readAllBytes(wsAcf.toPath()));
        check("phone reads the computer's appworkshop file", pcWs.appId == 1000 && pcWs.manifests.get(9002L) == 111L && pcWs.manifests.size() == 2);

        // a file damaged on the way, then one missing: nothing changes on the computer
        Map<String, String> wsBefore = hashTree(wsLaptop);
        File wsBad = new File(work, "ws-damaged");
        copyTree(wsDir, wsBad);
        try (RandomAccessFile r = new RandomAccessFile(new File(wsBad, "9001/maps/test_map.vpk"), "rw")) { r.seek(1000); int x = r.read(); r.seek(1000); r.write(x ^ 1); }
        Output wb = apply(exe, wsBad, new File(wsLaptop, "steamapps"));
        check("damaged item file -> failure, nothing changed", wb.rc == 1 && wb.text.contains("скопировался с ошибками") && hashTree(wsLaptop).equals(wsBefore));
        new File(wsBad, "9001/maps/test_map.vpk").delete();
        wb = apply(exe, wsBad, new File(wsLaptop, "steamapps"));
        check("missing item file -> failure, nothing changed", wb.rc == 1 && wb.text.contains("скопировалась не целиком") && hashTree(wsLaptop).equals(wsBefore));

        Output wo = apply(exe, wsDir, new File(wsLaptop, "steamapps"));
        System.out.println(wo.text);
        check("workshop install succeeds", wo.rc == 0 && wo.text.contains("Установлено предметов мастерской: 3"));
        boolean placed = true;
        for (Map.Entry<String, Object> e : wsFiles.entrySet()) {
            @SuppressWarnings("unchecked") Map<String, Object> files = (Map<String, Object>) e.getValue();
            placed &= filesMatch(new File(wsContent, e.getKey()), files);
        }
        check("items in workshop/content/1000", placed && new File(wsContent, "9001/maps").isDirectory());
        check("old version of 9002 replaced, item 8000 kept, no temp folders", !new File(wsContent, "9002/old version.txt").exists()
                && new File(wsContent, "8000/keep.txt").isFile() && !new File(wsContent, "9002.sdlnew").exists() && !new File(wsContent, "9002.sdlold").exists());
        KV wa = KV.parseText(Files.readAllBytes(wsAcf.toPath()));
        KV i1 = wa.get("WorkshopItemsInstalled").get("9001"), d1 = wa.get("WorkshopItemDetails").get("9001");
        check("acf: 9001 installed", String.valueOf(wsGids.get("9001")).equals(i1.str("manifest")) && "1700001000".equals(i1.str("timeupdated"))
                && String.valueOf(wsSizes.get("9001")).equals(i1.str("size")));
        check("acf: 9001 details", String.valueOf(wsGids.get("9001")).equals(d1.str("manifest")) && "1700001000".equals(d1.str("timeupdated"))
                && d1.str("timetouched") != null && String.valueOf(cm.steamId() & 0xFFFFFFFFL).equals(d1.str("subscribedby"))
                && String.valueOf(wsGids.get("9001")).equals(d1.str("latest_manifest")) && "1700001000".equals(d1.str("latest_timeupdated")));
        check("acf: 9002 updated, 8000 untouched", String.valueOf(wsGids.get("9002")).equals(wa.get("WorkshopItemsInstalled").get("9002").str("manifest"))
                && "222".equals(wa.get("WorkshopItemsInstalled").get("8000").str("manifest")) && "1".equals(wa.get("WorkshopItemDetails").get("8000").str("subscribedby")));
        KV i3 = wa.get("WorkshopItemsInstalled").get("9003"), d3 = wa.get("WorkshopItemDetails").get("9003");
        check("acf: old item as Steam writes one", "-1".equals(i3.str("manifest")) && "575691590883977885".equals(i3.str("ugchandle"))
                && String.valueOf(legacy.fileSize).equals(i3.str("size")) && "-1".equals(d3.str("manifest")) && "575691590883977885".equals(d3.str("ugchandle"))
                && "-1".equals(d3.str("latest_manifest")) && "1600000000".equals(d3.str("latest_timeupdated"))
                && d3.children.get(1).name.equals("ugchandle") && i3.children.get(3).name.equals("ugchandle"));
        long wsSum = ((Number) wsSizes.get("9001")).longValue() + ((Number) wsSizes.get("9002")).longValue() + legacy.fileSize + 4;
        check("acf: size on disk " + wa.str("SizeOnDisk"), String.valueOf(wsSum).equals(wa.str("SizeOnDisk")) && "1600000500".equals(wa.str("TimeLastAppRan")));
        check("acf backup kept in the folder", new File(wsDir, "appworkshop_1000.acf.backup").isFile()
                && new String(Files.readAllBytes(new File(wsDir, "appworkshop_1000.acf.backup").toPath()), StandardCharsets.UTF_8).equals(oldAcf));
        Workshop.Installed wsAfter = Workshop.parseAcf(Files.readAllBytes(wsAcf.toPath()));
        check("phone then sees the items up to date", wsAfter.upToDate(map) && wsAfter.upToDate(skin) && wsAfter.upToDate(legacy)
                && pcWs.upToDate(map) == null && !pcWs.upToDate(skin));
        // a computer with no appworkshop file yet gets one
        File wsFresh = new File(work, "laptop-ws-fresh");
        copyTree(laptop, wsFresh);
        Output wf = apply(exe, wsDir, new File(wsFresh, "steamapps"));
        KV fa = KV.parseText(Files.readAllBytes(new File(wsFresh, "steamapps/workshop/appworkshop_1000.acf").toPath()));
        check("no appworkshop file: one is created", wf.rc == 0 && wf.text.contains("создан") && "1000".equals(fa.str("appid"))
                && fa.get("WorkshopItemsInstalled").children.size() == 3 && "0".equals(fa.str("NeedsDownload"))
                && fa.children.get(5).name.equals("TimeLastFullCheck") && fa.children.get(7).name.equals("LastBuildID"));

        cm.disconnect();
        System.out.println(fails == 0 ? "PATCH TEST PASSED" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }

    static Downloader.Listener quiet() {
        return new Downloader.Listener() {
            @Override public void onStatus(String s) { }
            @Override public void onProgress(long done, long total, long bps, int dc, int tc) { }
        };
    }

    static void control(String what) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(CDN + "/control/" + what).openConnection();
        if (c.getResponseCode() != 200) throw new IllegalStateException("control " + what);
        c.getInputStream().close();
    }

    static final class Output { int rc; String text; }

    static Output apply(File exe, File patchDir, File steamapps) throws Exception {
        return runOut("mono", exe.getPath(), patchDir.getPath(), "--steamapps", steamapps.getPath(), "--yes", "--lang", "ru");
    }

    static Output runOut(String... cmd) throws Exception {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        p.getOutputStream().close();
        byte[] b;
        try (InputStream in = p.getInputStream()) { java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream(); byte[] buf = new byte[8192]; int n; while ((n = in.read(buf)) > 0) bo.write(buf, 0, n); b = bo.toByteArray(); }
        Output o = new Output();
        o.rc = p.waitFor();
        o.text = new String(b, StandardCharsets.UTF_8);
        if (o.rc != 0) System.out.println("  [installer rc " + o.rc + "] " + o.text.replace("\n", "\n  "));
        return o;
    }

    static int run(String... cmd) throws Exception { return runOut(cmd).rc; }

    static boolean filesMatch(File game, Map<String, Object> files) throws Exception {
        boolean ok = true;
        for (Map.Entry<String, Object> e : files.entrySet()) {
            File f = new File(game, e.getKey());
            String sha = f.isFile() ? sha1(Files.readAllBytes(f.toPath())) : "missing";
            if (!sha.equals(e.getValue())) { System.out.println("  mismatch " + e.getKey()); ok = false; }
        }
        return ok;
    }

    static boolean noTemp(File dir) {
        for (File f : listFiles(dir)) if (f.getName().endsWith(".sdlnew")) return false;
        return true;
    }

    static Map<String, String> hashTree(File dir) throws Exception {
        Map<String, String> m = new TreeMap<>();
        for (File f : listFiles(dir)) if (f.isFile()) m.put(dir.toPath().relativize(f.toPath()).toString(), sha1(Files.readAllBytes(f.toPath())));
        return m;
    }

    static List<File> listFiles(File dir) {
        List<File> out = new ArrayList<>();
        File[] k = dir.listFiles();
        if (k == null) return out;
        for (File f : k) { out.add(f); if (f.isDirectory()) out.addAll(listFiles(f)); }
        return out;
    }

    static void copyTree(File from, File to) throws Exception {
        to.mkdirs();
        File[] k = from.listFiles();
        if (k == null) return;
        for (File f : k) {
            File t = new File(to, f.getName());
            if (f.isDirectory()) copyTree(f, t);
            else Files.copy(f.toPath(), t.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
        }
    }

    static void deleteTree(File f) {
        File[] k = f.listFiles();
        if (k != null) for (File c : k) deleteTree(c);
        f.setWritable(true);
        f.delete();
    }

    static String sha1(byte[] d) throws Exception {
        StringBuilder b = new StringBuilder();
        for (byte x : MessageDigest.getInstance("SHA-1").digest(d)) b.append(String.format("%02x", x & 0xFF));
        return b.toString();
    }
}
