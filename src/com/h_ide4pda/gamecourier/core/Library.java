package com.h_ide4pda.gamecourier.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Owned games via licenses and PICS, plus depot details for one app. */
public final class Library {
    public interface Progress { void onProgress(String status, int done, int total); }

    public static final class Game {
        public final int appId;
        public final String name;
        public Game(int appId, String name) { this.appId = appId; this.name = name; }
    }

    public static final class Depot {
        public int depotId;
        public String name;
        public String oslist = "", osarch = "", language = "";
        public boolean lowViolence;
        /** Content only for Steam Deck (config "steamdeck" 1): Steam on Windows does not download it. */
        public boolean steamDeck;
        public int dlcAppId;
        public long manifestGid;
        public long size, downloadSize;
        public boolean shared;   // redistributable from another app; Steam installs these itself
        public boolean owned;
        public boolean encryptedManifest;
        /** Depot of an optional DLC (config "optionaldlc" = its appid): Steam installs it only when the user ticks it. */
        public boolean optionalDlc;
    }

    /** A DLC that has files of its own (depots) in this game. */
    public static final class Dlc {
        public final int appId;
        public String name;
        /** On the account: bought separately, part of the game's edition, or a free DLC added to the library. */
        public boolean owned;
        /**
         * Optional DLC (appinfo extended/optionaldlc, or optionaldlc in its depots' config), such as Counter-Strike 2
         * Workshop Tools: Steam does not download it by itself and keeps it only while it is listed in the
         * appmanifest's "optionaldlc"; without that Steam deletes its files.
         */
        public boolean optional;
        public final List<Depot> depots = new ArrayList<>();
        Dlc(int appId) { this.appId = appId; }
    }

    public static final class AppDetails {
        public int appId;
        public String name;
        public String installDir;
        public long buildId;
        public final List<Depot> depots = new ArrayList<>();
        /** Languages that have their own depots (english first if present). */
        public final List<String> languages = new ArrayList<>();
        /** Languages the game supports according to its store data (may live in shared depots). */
        public final List<String> supportedLanguages = new ArrayList<>();
        /** DLC with Windows files of their own, in Steam's order. */
        public final List<Dlc> dlcs = new ArrayList<>();
        /** DLC of the game with nothing of their own to download (their content is usually in the game's files). */
        public int dlcWithoutFiles;
        /** Depot that carries the game's Workshop items (appinfo depots/workshopdepot); 0: the app's own id. */
        public int workshopDepot;
        /** The game has a Steam Workshop (appinfo common/workshop_visible). */
        public boolean hasWorkshop;
    }

    private final CMClient cm;
    private final Set<Integer> ownedApps = new HashSet<>();
    private final Set<Integer> ownedDepots = new HashSet<>();
    private final Map<Integer, Long> appTokens = new HashMap<>();
    private boolean packagesLoaded;

    public Library(CMClient cm) { this.cm = cm; }

    // ------------------------------------------------------------- packages

    /** Reads every licensed package and records the apps and depots they grant. */
    public synchronized void loadPackages(Progress progress) throws IOException {
        List<Proto.Msg> licenses = cm.licenses();
        Map<Integer, Long> pkgs = new HashMap<>();
        for (Proto.Msg l : licenses) pkgs.put((int) l.getLong(1, 0), l.getLong(17, 0));
        ownedApps.clear();
        ownedDepots.clear();
        List<Integer> ids = new ArrayList<>(pkgs.keySet());
        Collections.sort(ids);
        int batch = 200;
        for (int i = 0; i < ids.size(); i += batch) {
            if (progress != null) progress.onProgress("packages", i, ids.size());
            Proto.Writer req = new Proto.Writer();
            for (int id : ids.subList(i, Math.min(ids.size(), i + batch))) {
                Proto.Writer pi = new Proto.Writer().uint32(1, id);
                long tok = pkgs.get(id);
                if (tok != 0) pi.varint(2, tok);
                req.message(1, pi);
            }
            for (Proto.Msg resp : picsInfo(req)) {
                for (Proto.Msg p : resp.getMsgs(3)) {
                    byte[] buf = p.getBytes(5);
                    if (buf == null || buf.length < 5) continue;
                    try {
                        KV kv = KV.parseBinary(buf, 4);
                        for (KV a : kv.get("appids").children) addInt(ownedApps, a.value);
                        for (KV d : kv.get("depotids").children) addInt(ownedDepots, d.value);
                    } catch (IOException e) {
                        Log.w("Package " + p.getLong(1, 0) + " unreadable: " + e.getMessage());
                    }
                }
            }
        }
        packagesLoaded = true;
        Log.i("Packages: " + ids.size() + ", apps " + ownedApps.size() + ", depots " + ownedDepots.size());
    }

    private static void addInt(Set<Integer> set, String v) {
        if (v == null) return;
        try { set.add((int) Long.parseLong(v.trim())); } catch (NumberFormatException ignored) { }
    }

    private List<Proto.Msg> picsInfo(Proto.Writer req) throws IOException {
        List<CMClient.Packet> parts = cm.callMulti(CMClient.PICS_PRODUCT_INFO_REQUEST, req, null, 120000,
                p -> !p.msg().getBool(6));
        List<Proto.Msg> out = new ArrayList<>(parts.size());
        for (CMClient.Packet p : parts) out.add(p.msg());
        return out;
    }

    private void requestAppTokens(List<Integer> apps) throws IOException {
        List<Integer> need = new ArrayList<>();
        for (int a : apps) if (!appTokens.containsKey(a)) need.add(a);
        for (int i = 0; i < need.size(); i += 500) {
            Proto.Writer w = new Proto.Writer();
            for (int a : need.subList(i, Math.min(need.size(), i + 500))) w.uint32(2, a);
            Proto.Msg r = cm.call(CMClient.PICS_ACCESS_TOKEN_REQUEST, w, 60000).msg();
            for (Proto.Msg t : r.getMsgs(3)) appTokens.put((int) t.getLong(1, 0), t.getLong(2, 0));
            for (long d : r.getLongs(4)) appTokens.put((int) d, 0L);
        }
    }

    /** Full app info text KeyValues for the given apps. */
    public Map<Integer, KV> appInfo(List<Integer> apps) throws IOException {
        requestAppTokens(apps);
        Map<Integer, KV> out = new HashMap<>();
        for (int i = 0; i < apps.size(); i += 60) {
            Proto.Writer req = new Proto.Writer();
            for (int a : apps.subList(i, Math.min(apps.size(), i + 60))) {
                Proto.Writer ai = new Proto.Writer().uint32(1, a);
                Long tok = appTokens.get(a);
                if (tok != null && tok != 0) ai.varint(2, tok);
                req.message(2, ai);
            }
            for (Proto.Msg resp : picsInfo(req)) {
                for (Proto.Msg a : resp.getMsgs(1)) {
                    byte[] buf = a.getBytes(5);
                    if (buf == null || buf.length == 0) continue;
                    try {
                        out.put((int) a.getLong(1, 0), KV.parseText(buf));
                    } catch (IOException e) {
                        Log.w("App " + a.getLong(1, 0) + " info unreadable: " + e.getMessage());
                    }
                }
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- games

    /** All owned apps of type game, sorted by name. */
    public List<Game> games(Progress progress) throws IOException {
        if (!packagesLoaded) loadPackages(progress);
        List<Integer> apps = new ArrayList<>(ownedApps);
        Collections.sort(apps);
        List<Game> games = new ArrayList<>();
        int step = 120;
        for (int i = 0; i < apps.size(); i += step) {
            if (progress != null) progress.onProgress("apps", i, apps.size());
            Map<Integer, KV> info = appInfo(apps.subList(i, Math.min(apps.size(), i + step)));
            for (Map.Entry<Integer, KV> e : info.entrySet()) {
                KV common = e.getValue().get("common");
                String type = common.str("type");
                String name = common.str("name");
                if (type != null && type.equalsIgnoreCase("game") && name != null) games.add(new Game(e.getKey(), name));
            }
        }
        if (progress != null) progress.onProgress("apps", apps.size(), apps.size());
        Collections.sort(games, (a, b) -> a.name.compareToIgnoreCase(b.name));
        Log.i("Games found: " + games.size());
        return games;
    }

    // -------------------------------------------------------------- details

    public AppDetails details(int appId) throws IOException {
        if (!packagesLoaded) loadPackages(null);
        KV info = appInfo(Collections.singletonList(appId)).get(appId);
        if (info == null) throw new IOException("Steam returned no information for app " + appId);
        AppDetails d = parseDetails(appId, info, ownedApps, ownedDepots);
        List<Integer> dlcIds = new ArrayList<>();
        for (Dlc x : d.dlcs) dlcIds.add(x.appId);
        if (!dlcIds.isEmpty()) {
            try {
                Map<Integer, KV> names = appInfo(dlcIds);
                for (Dlc x : d.dlcs) {
                    KV i = names.get(x.appId);
                    String n = i == null ? null : i.get("common").str("name");
                    if (n != null && !n.trim().isEmpty()) x.name = n.trim();
                    if (i != null && (i.get("extended").bool("optionaldlc") || i.get("common").bool("optionaldlc"))) x.optional = true;
                }
            } catch (IOException e) {
                Log.w("DLC names unavailable: " + e.getMessage());
            }
        }
        return d;
    }

    public static AppDetails parseDetails(int appId, KV info, Set<Integer> ownedApps, Set<Integer> ownedDepots) {
        AppDetails d = new AppDetails();
        d.appId = appId;
        d.name = info.get("common").str("name");
        if (d.name == null) d.name = "App " + appId;
        d.installDir = info.get("config").str("installdir");
        if (d.installDir == null || d.installDir.trim().isEmpty()) d.installDir = sanitize(d.name);
        KV depots = info.get("depots");
        d.buildId = depots.get("branches").get("public").num("buildid", 0);
        d.workshopDepot = (int) depots.num("workshopdepot", 0);
        d.hasWorkshop = info.get("common").bool("workshop_visible");
        Set<String> langs = new LinkedHashSet<>();
        for (KV c : depots.children) {
            int id;
            try { id = Integer.parseInt(c.name); } catch (NumberFormatException e) { continue; }
            if (c.value != null) continue;
            Depot dp = new Depot();
            dp.depotId = id;
            dp.name = c.str("name");
            KV cfg = c.get("config");
            dp.oslist = nz(cfg.str("oslist"));
            dp.osarch = nz(cfg.str("osarch"));
            dp.language = nz(cfg.str("language"));
            dp.lowViolence = cfg.bool("lowviolence");
            dp.steamDeck = cfg.bool("steamdeck");
            String opt = cfg.str("optionaldlc");
            dp.optionalDlc = opt != null && !opt.trim().isEmpty() && !opt.trim().equals("0");
            dp.dlcAppId = (int) c.num("dlcappid", 0);
            dp.encryptedManifest = c.get("encryptedmanifests").valid();
            KV pub = c.get("manifests").get("public");
            if (pub.valid()) {
                if (pub.value != null) dp.manifestGid = parseU64(pub.value);
                else {
                    dp.manifestGid = parseU64(pub.str("gid"));
                    dp.size = pub.num("size", 0);
                    dp.downloadSize = pub.num("download", 0);
                }
            }
            if (dp.size == 0) dp.size = c.num("maxsize", 0);
            dp.shared = c.get("depotfromapp").valid() || c.get("sharedinstall").valid();
            dp.owned = ownedDepots.contains(id) || ownedApps.contains(id)
                    || (dp.dlcAppId != 0 && ownedApps.contains(dp.dlcAppId))
                    || info.get("common").bool("FreeToDownload");
            if (!dp.language.isEmpty()) langs.add(dp.language.toLowerCase(Locale.US));
            d.depots.add(dp);
        }
        if (langs.remove("english")) d.languages.add("english");
        d.languages.addAll(langs);
        Map<Integer, Dlc> dlcs = new LinkedHashMap<>();
        for (Depot dp : d.depots) {
            if (dp.dlcAppId == 0 || dp.shared || dp.manifestGid == 0 || !windows(dp) || dp.steamDeck || dp.lowViolence) continue;
            Dlc x = dlcs.get(dp.dlcAppId);
            if (x == null) dlcs.put(dp.dlcAppId, x = new Dlc(dp.dlcAppId));
            x.depots.add(dp);
            if (dp.owned) x.owned = true;
            if (dp.optionalDlc) x.optional = true;
            if (x.name == null && dp.name != null && !dp.name.trim().isEmpty()) x.name = dp.name.trim();
        }
        for (Dlc x : dlcs.values()) {
            if (ownedApps.contains(x.appId)) x.owned = true;
            if (x.name == null) x.name = "DLC " + x.appId;
        }
        d.dlcs.addAll(dlcs.values());
        String list = info.get("extended").str("listofdlc");
        if (list != null) {
            Set<Integer> listed = new LinkedHashSet<>();
            for (String id : list.split(",")) addInt(listed, id);
            listed.removeAll(dlcs.keySet());
            d.dlcWithoutFiles = listed.size();
        }
        Set<String> sup = new LinkedHashSet<>();
        for (KV l : info.get("common").get("supported_languages").children) {
            if (l.value == null && !"false".equalsIgnoreCase(l.str("supported"))) sup.add(l.name.toLowerCase(Locale.US));
        }
        if (sup.isEmpty()) {
            for (KV l : info.get("common").get("languages").children) {
                if (!"0".equals(l.value)) sup.add(l.name.toLowerCase(Locale.US));
            }
        }
        if (sup.remove("english")) d.supportedLanguages.add("english");
        d.supportedLanguages.addAll(sup);
        Log.i("App " + appId + ": depot languages " + d.languages + ", supported " + d.supportedLanguages);
        return d;
    }

    /** Whether the DLC of this depot is optional (see Dlc.optional). */
    public static boolean optionalDlc(AppDetails app, Depot d) {
        if (d.optionalDlc) return true;
        for (Dlc x : app.dlcs) if (x.appId == d.dlcAppId && x.optional) return true;
        return false;
    }

    /** Depots Steam on 64-bit Windows would install for this language, with every owned DLC or none. */
    public static List<Depot> select(AppDetails app, String language, boolean includeDlc) {
        return select(app, language, includeDlc ? null : Collections.<Integer>emptySet());
    }

    /**
     * The language to install with and to write into the appmanifest. Steam picks depots by that language: a depot
     * for another language is left out. So when a game has depots for some languages and none for this one, Steam
     * would install none of them and delete the English files that are on the disk (METAL GEAR SOLID V: English and
     * Japanese depots, "russian" in the appmanifest). Such a game is installed as English; a language it has in its
     * common files is then chosen in the game's own settings. A game with no language depots keeps the language.
     */
    public static String installLanguage(AppDetails app, String language) {
        String l = language == null || language.trim().isEmpty() ? "english" : language.trim().toLowerCase(Locale.US);
        boolean otherLanguages = false;
        for (Depot d : app.depots) {
            if (d.language.isEmpty() || !windows(d)) continue;
            if (d.language.equalsIgnoreCase(l)) return l;
            if (!d.shared && d.manifestGid != 0) otherLanguages = true;
        }
        return otherLanguages ? "english" : l;
    }

    /** Depots Steam on 64-bit Windows would install for this language; dlcApps = the DLC to include (null = every owned one). */
    public static List<Depot> select(AppDetails app, String language, Set<Integer> dlcApps) {
        boolean has64 = false;
        for (Depot d : app.depots) if (d.osarch.equals("64") && windows(d)) has64 = true;
        language = installLanguage(app, language);
        List<Depot> out = new ArrayList<>();
        for (Depot d : app.depots) {
            if (d.shared || d.manifestGid == 0) continue;
            if (!windows(d)) continue;
            if (!d.osarch.isEmpty() && !d.osarch.equals("64") && has64) continue;
            if (!d.language.isEmpty() && !d.language.equalsIgnoreCase(language)) continue;
            if (d.lowViolence) continue;
            if (d.steamDeck) continue;
            if (d.dlcAppId != 0 && dlcApps != null && !dlcApps.contains(d.dlcAppId)) continue;
            if (!d.owned) continue;
            out.add(d);
        }
        return out;
    }

    private static boolean windows(Depot d) {
        if (d.oslist.isEmpty()) return true;
        for (String s : d.oslist.split(",")) if (s.trim().equalsIgnoreCase("windows")) return true;
        return false;
    }

    private static String nz(String s) { return s == null ? "" : s.trim(); }

    static long parseU64(String s) {
        if (s == null) return 0;
        try { return Long.parseUnsignedLong(s.trim()); } catch (NumberFormatException e) { return 0; }
    }

    static String sanitize(String n) { return n.replaceAll("[\\\\/:*?\"<>|]", "").trim(); }
}
