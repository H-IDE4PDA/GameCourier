package com.h_ide4pda.gamecourier.core;

import static com.h_ide4pda.gamecourier.core.I18n.t;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Update package for a game that is installed on another computer.
 *
 * The computer's appmanifest_<appid>.acf says which manifest of every depot it has. The patch holds only the
 * chunks that are not already somewhere in those old files (data.bin) and a plan (patch.txt) telling the
 * Windows tool, for every changed file, which byte range comes from which old file or from data.bin.
 */
public final class SteamPatch {
    private SteamPatch() { }

    public static final int FLAG_USER_CONFIG = 1;

    /** What the other computer has installed, read from its appmanifest. */
    public static final class Installed {
        public int appId;
        public long buildId;
        /** When Steam last updated the game on the computer (unix seconds; 0 if unknown). */
        public long lastUpdated;
        public String name, installDir, language, betaKey;
        public final LinkedHashMap<Integer, Long> depots = new LinkedHashMap<>();
        public final Map<Integer, Long> sizes = new HashMap<>();
        public final Map<Integer, Integer> dlc = new HashMap<>();
        /** DLC the owner switched off in Steam (DisabledDLC): Steam does not download them. */
        public final Set<Integer> disabledDlc = new LinkedHashSet<>();
        /** DLC installed on the computer (the dlcappid of its depots). */
        public Set<Integer> installedDlc() { return new HashSet<>(dlc.values()); }
    }

    public static Installed parseAcf(byte[] data) throws IOException {
        KV root = KV.parseText(data);
        if (!root.name.equalsIgnoreCase("AppState")) throw new IOException(t(S.PATCH_001));
        Installed in = new Installed();
        in.appId = (int) root.num("appid", 0);
        if (in.appId == 0) throw new IOException(t(S.PATCH_002));
        in.buildId = root.num("buildid", 0);
        in.lastUpdated = root.num("LastUpdated", 0);
        in.name = root.str("name");
        in.installDir = root.str("installdir");
        if (in.installDir == null || in.installDir.isEmpty()) throw new IOException(t(S.PATCH_003));
        KV uc = root.get("UserConfig"), mc = root.get("MountedConfig");
        in.language = firstNonEmpty(mc.str("language"), uc.str("language"), "english").toLowerCase(Locale.US);
        in.betaKey = firstNonEmpty(mc.str("BetaKey"), uc.str("BetaKey"), "");
        for (String x : firstNonEmpty(mc.str("DisabledDLC"), uc.str("DisabledDLC"), "").split(",")) {
            try { if (!x.trim().isEmpty()) in.disabledDlc.add(Integer.parseInt(x.trim())); } catch (NumberFormatException ignored) { }
        }
        for (KV d : root.get("InstalledDepots").children) {
            int id;
            try { id = Integer.parseInt(d.name); } catch (NumberFormatException e) { continue; }
            long gid = Library.parseU64(d.str("manifest"));
            if (gid == 0) continue;
            in.depots.put(id, gid);
            in.sizes.put(id, d.num("size", 0));
            int dlc = (int) d.num("dlcappid", 0);
            if (dlc != 0) in.dlc.put(id, dlc);
        }
        if (in.depots.isEmpty()) throw new IOException(t(S.PATCH_004));
        return in;
    }

    private static String firstNonEmpty(String... s) {
        for (String x : s) if (x != null && !x.trim().isEmpty()) return x.trim();
        return "";
    }

    /** Public depots to bring up to date: the installed ones plus depots that are new in this build. */
    public static List<Library.Depot> targets(Library.AppDetails app, Installed in) {
        return targets(app, in, null);
    }

    /**
     * Public depots to bring up to date, plus the depots of {@code addDlc}: owned DLC not on the computer that the user
     * chose to add. The update then also brings the DLC's files, and the installer adds it to the appmanifest.
     */
    public static List<Library.Depot> targets(Library.AppDetails app, Installed in, Set<Integer> addDlc) {
        Map<Integer, Library.Depot> byId = new HashMap<>();
        for (Library.Depot d : app.depots) byId.put(d.depotId, d);
        List<Library.Depot> out = new ArrayList<>();
        for (int id : in.depots.keySet()) {
            Library.Depot d = byId.get(id);
            if (d == null || d.manifestGid == 0) {
                Log.w("Installed depot " + id + " has no public manifest now; left as it is");
                continue;
            }
            out.add(d);
        }
        Set<Integer> installedDlc = in.installedDlc();
        for (Library.Depot d : Library.select(app, in.language, true)) {
            if (in.depots.containsKey(d.depotId)) continue;
            boolean add = d.dlcAppId != 0 && addDlc != null && addDlc.contains(d.dlcAppId);
            // Owned DLC the user did not install stays uninstalled; a new depot of an installed DLC comes along.
            if (d.dlcAppId != 0 && !installedDlc.contains(d.dlcAppId) && !add) continue;
            Log.i((add ? "DLC " + d.dlcAppId + " to add: depot " : "New depot in this build: ") + d.depotId);
            out.add(d);
        }
        return out;
    }

    /** Owned DLC with files for the computer's language that are not installed there: the ones the user can add. */
    public static List<Library.Dlc> missingDlc(Library.AppDetails app, Installed in) {
        Set<Integer> installed = in.installedDlc();
        Set<Integer> withFiles = new HashSet<>();
        for (Library.Depot d : Library.select(app, in.language, true)) if (d.dlcAppId != 0) withFiles.add(d.dlcAppId);
        List<Library.Dlc> out = new ArrayList<>();
        for (Library.Dlc x : app.dlcs) if (x.owned && withFiles.contains(x.appId) && !installed.contains(x.appId)) out.add(x);
        return out;
    }

    /**
     * The language the computer's appmanifest should have instead of its own, or null when it is right. Games
     * downloaded by GameCourier before 0.7.3 may carry a language Steam installs no depots for, so Steam deletes
     * their files once it is online (see Library.installLanguage); the update fixes that.
     */
    public static String languageFix(Library.AppDetails app, Installed in) {
        String l = Library.installLanguage(app, in.language);
        return l.equalsIgnoreCase(in.language) ? null : l;
    }

    public static boolean upToDate(Library.AppDetails app, Installed in, List<Library.Depot> targets) {
        if (app.buildId != in.buildId) return false;
        for (Library.Depot d : targets) {
            Long old = in.depots.get(d.depotId);
            if (old == null || old != d.manifestGid) return false;
        }
        return true;
    }

    public static int changedDepots(Installed in, List<Library.Depot> targets) {
        int n = 0;
        for (Library.Depot d : targets) {
            Long old = in.depots.get(d.depotId);
            if (old == null || old != d.manifestGid) n++;
        }
        return n;
    }

    // ------------------------------------------------------------------ plan

    /** A chunk that is not on the other computer and goes into data.bin. */
    public static final class Needed {
        public final int depotId;
        public final DepotManifest.Chunk chunk;
        public final long dataOffset;
        Needed(int depotId, DepotManifest.Chunk c, long off) { this.depotId = depotId; chunk = c; dataOffset = off; }
    }

    public static final class Plan {
        /** The plan as text: only from plan() without a file (tests, small updates). */
        public String text;
        /** SHA-1 (hex) of the plan as written, file or text. */
        public String sha1;
        public long dataSize;
        public final List<Needed> needed = new ArrayList<>();
        public int changedFiles, deletedFiles, reusedChunks;
        String header;
        /** Set when the update also fixes the appmanifest's language (see languageFix). */
        public String languageFrom, languageTo;
        public long changedBytes;
    }

    private static final class Src {
        final String file;
        final long offset;
        Src(String f, long o) { file = f; offset = o; }
    }

    /**
     * @param oldM old manifests of the changed depots that were installed before
     * @param newM new manifests of all changed depots
     */
    // ---- reading the manifests of a large game in little memory (Downloader.runPatch) ----
    // 1. the computer's manifest with OLD_INDEX: names, sizes, content hashes (chunks only of files without a hash);
    // 2. the new manifest with changedOnly(): chunks only of the files that change;
    // 3. the computer's manifest again with reusable(): chunks the changed files can take from the computer.
    // plan() gives the same result on these as on full manifests: it reads no other chunks.

    /** The computer's files by lower-case name; the first file of a name counts, as in plan(). */
    public static Map<String, DepotManifest.FileEntry> oldFileIndex(Map<Integer, DepotManifest> oldM) {
        Map<String, DepotManifest.FileEntry> oldFiles = new HashMap<>();
        for (DepotManifest m : oldM.values())
            for (DepotManifest.FileEntry f : m.files)
                if (!f.isDirectory() && !f.isSymlink()) oldFiles.putIfAbsent(lower(f.name), f);
        return oldFiles;
    }

    /** Whether the new build changes this file on the computer. */
    public static boolean changes(Map<String, DepotManifest.FileEntry> oldFiles, DepotManifest.FileEntry f) {
        DepotManifest.FileEntry old = oldFiles.get(lower(f.name));
        return old == null || !sameContent(old, f);
    }

    /** Chunks of the files the update writes: the only chunks it may take from the computer. */
    public static Set<ShaKey> wantedChunks(Map<String, DepotManifest.FileEntry> oldFiles, Map<Integer, DepotManifest> newM, List<Library.Depot> targets) {
        Set<ShaKey> wanted = new HashSet<>();
        Set<String> seen = new HashSet<>();
        for (Library.Depot d : targets) {
            DepotManifest m = newM.get(d.depotId);
            if (m == null) continue;
            for (DepotManifest.FileEntry f : m.files) {
                if (!seen.add(lower(f.name)) || f.isDirectory() || f.isSymlink() || !changes(oldFiles, f)) continue;
                for (DepotManifest.Chunk c : f.chunks) wanted.add(new ShaKey(c.sha));
            }
        }
        return wanted;
    }

    public static final DepotManifest.ChunkFilter OLD_INDEX = new DepotManifest.ChunkFilter() {
        @Override public boolean keepAll(DepotManifest.FileEntry f) { return isZero(f.shaContent); }
        @Override public boolean keep(DepotManifest.FileEntry f, DepotManifest.Chunk c) { return false; }
    };

    public static DepotManifest.ChunkFilter changedOnly(final Map<String, DepotManifest.FileEntry> oldFiles) {
        return new DepotManifest.ChunkFilter() {
            @Override public boolean keepAll(DepotManifest.FileEntry f) { return isZero(f.shaContent) || changes(oldFiles, f); }
            @Override public boolean keep(DepotManifest.FileEntry f, DepotManifest.Chunk c) { return false; }
        };
    }

    public static DepotManifest.ChunkFilter reusable(final Set<ShaKey> wanted) {
        return new DepotManifest.ChunkFilter() {
            @Override public boolean keepAll(DepotManifest.FileEntry f) { return isZero(f.shaContent); }
            @Override public boolean keep(DepotManifest.FileEntry f, DepotManifest.Chunk c) { return wanted.contains(new ShaKey(c.sha)); }
        };
    }

    /** A chunk's SHA-1 as a map key without making a hex string of it. */
    public static final class ShaKey {
        final byte[] sha;
        final int hash;
        ShaKey(byte[] sha) { this.sha = sha; hash = java.util.Arrays.hashCode(sha); }
        @Override public int hashCode() { return hash; }
        @Override public boolean equals(Object o) { return o instanceof ShaKey && java.util.Arrays.equals(sha, ((ShaKey) o).sha); }
    }

    /** The plan as text in memory: for tests and small updates. */
    public static Plan plan(Installed from, Library.AppDetails app, List<Library.Depot> targets,
                            Map<Integer, DepotManifest> oldM, Map<Integer, DepotManifest> newM) {
        java.io.StringWriter body = new java.io.StringWriter();
        Plan p;
        try {
            p = plan(from, app, targets, oldM, newM, body);
        } catch (IOException e) {
            throw new IllegalStateException(e);   // a StringWriter does not fail
        }
        p.text = p.header + body + "END\n";
        p.header = null;
        p.sha1 = Downloader.sha1Hex(utf8(p.text));
        return p;
    }

    /**
     * The plan written to a file (patch.txt): an update of a large game lists hundreds of thousands of chunks, and that
     * text alone (100 MB in memory for Battlefield 6) did not fit in the app's memory. The body goes to a temporary
     * file next to {@code out} first, because the header counts what the body holds.
     */
    public static Plan plan(Installed from, Library.AppDetails app, List<Library.Depot> targets,
                            Map<Integer, DepotManifest> oldM, Map<Integer, DepotManifest> newM, java.io.File out) throws IOException {
        java.io.File bodyFile = new java.io.File(out.getPath() + ".body");
        Plan p;
        try (java.io.Writer body = new java.io.BufferedWriter(new java.io.OutputStreamWriter(new java.io.FileOutputStream(bodyFile), StandardCharsets.UTF_8), 1 << 16)) {
            p = plan(from, app, targets, oldM, newM, body);
        }
        java.security.MessageDigest sha;
        try { sha = java.security.MessageDigest.getInstance("SHA-1"); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
        try (java.io.OutputStream o = new java.security.DigestOutputStream(new java.io.BufferedOutputStream(new java.io.FileOutputStream(out), 1 << 16), sha);
             java.io.InputStream in = new java.io.FileInputStream(bodyFile)) {
            o.write(utf8(p.header));
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
            o.write(utf8("END\n"));
        } finally {
            bodyFile.delete();
        }
        p.header = null;
        p.sha1 = Downloader.hex(sha.digest());
        return p;
    }

    private static Plan plan(Installed from, Library.AppDetails app, List<Library.Depot> targets,
                             Map<Integer, DepotManifest> oldM, Map<Integer, DepotManifest> newM, java.io.Writer body) throws IOException {
        Plan p = new Plan();
        Map<String, DepotManifest.FileEntry> oldFiles = oldFileIndex(oldM);
        // Chunks of the files that change: only these need a source on the computer. Indexing every old chunk took
        // hundreds of megabytes for a large game (Battlefield 6) and ran the app out of memory.
        Set<ShaKey> wanted = wantedChunks(oldFiles, newM, targets);
        Map<ShaKey, Src> sources = new HashMap<>();
        for (DepotManifest m : oldM.values()) {
            for (DepotManifest.FileEntry f : m.files) {
                if (f.isDirectory() || f.isSymlink()) continue;
                // A user config file may have been edited on the computer, so it is no source of chunks.
                if ((f.flags & FLAG_USER_CONFIG) != 0) continue;
                for (DepotManifest.Chunk c : f.chunks) {
                    ShaKey k = new ShaKey(c.sha);
                    if (wanted.contains(k)) sources.putIfAbsent(k, new Src(f.name, c.offset));
                }
            }
        }
        wanted = null;

        Map<String, Needed> data = new LinkedHashMap<>();
        Set<String> written = new HashSet<>();
        int dirs = 0;
        for (Library.Depot d : targets) {
            DepotManifest m = newM.get(d.depotId);
            if (m == null) continue;
            for (DepotManifest.FileEntry f : m.files) {
                String key = lower(f.name);
                if (!written.add(key)) { Log.w("File listed twice, keeping the first: " + f.name); continue; }
                // what is left in oldFiles at the end is not in the new build: those files are deleted
                DepotManifest.FileEntry old = oldFiles.remove(key);
                if (f.isDirectory()) {
                    body.write("DIR\t" + f.name + "\n");
                    dirs++;
                    continue;
                }
                if (f.isSymlink()) { Log.w("Symlink skipped: " + f.name); continue; }
                if (old != null && sameContent(old, f)) continue;
                List<DepotManifest.Chunk> chunks = new ArrayList<>(f.chunks);
                chunks.sort((a, b) -> Long.compare(a.offset, b.offset));
                // the depot comes last: the installer can then install only the depots a computer lacks (a DLC)
                body.write("FILE\t" + f.name + "\t" + f.size + "\t" + (isZero(f.shaContent) ? "-" : Downloader.hex(f.shaContent)) + "\t" + d.depotId + "\n");
                p.changedFiles++;
                p.changedBytes += f.size;
                for (DepotManifest.Chunk c : chunks) {
                    String hex = Downloader.hex(c.sha);
                    String adler = Long.toHexString(c.crc & 0xFFFFFFFFL);
                    Src s = sources.get(new ShaKey(c.sha));
                    if (s != null) {
                        p.reusedChunks++;
                        body.write("O\t" + c.offset + "\t" + c.originalSize + "\t" + adler + "\t" + s.offset + "\t" + s.file + "\n");
                    } else {
                        Needed n = data.get(hex);
                        if (n == null) {
                            n = new Needed(d.depotId, c, p.dataSize);
                            data.put(hex, n);
                            p.dataSize += c.originalSize;
                        }
                        body.write("D\t" + c.offset + "\t" + c.originalSize + "\t" + adler + "\t" + n.dataOffset + "\n");
                    }
                }
            }
        }
        written = null;
        List<String> dels = new ArrayList<>();
        for (DepotManifest m : oldM.values()) {
            for (DepotManifest.FileEntry f : m.files) {
                if (f.isDirectory() || f.isSymlink()) continue;
                if (oldFiles.containsKey(lower(f.name))) dels.add(f.name);
            }
        }
        for (String s : dels) body.write("DEL\t" + s + "\n");
        p.deletedFiles = dels.size();
        p.needed.addAll(data.values());

        StringBuilder h = new StringBuilder();
        h.append("GAMECOURIER-PATCH\t1\n");
        h.append("APP\t").append(from.appId).append('\t').append(from.installDir).append('\t').append(oneLine(app.name)).append('\n');
        h.append("BUILD\t").append(from.buildId).append('\t').append(app.buildId).append('\n');
        String lang = languageFix(app, from);
        if (lang != null) {
            h.append("LANG\t").append(from.language).append('\t').append(lang).append('\n');
            p.languageFrom = from.language;
            p.languageTo = lang;
        }
        for (Library.Depot d : targets) {
            Long old = from.depots.get(d.depotId);
            DepotManifest m = newM.get(d.depotId);
            long size = m != null ? m.totalOriginalSize : from.sizes.getOrDefault(d.depotId, d.size);
            h.append("DEPOT\t").append(d.depotId).append('\t').append(old == null ? "0" : Long.toUnsignedString(old)).append('\t')
                    .append(Long.toUnsignedString(d.manifestGid)).append('\t').append(size).append('\t').append(d.dlcAppId)
                    // 1: an optional DLC, which the installer lists in the appmanifest's "optionaldlc"
                    .append('\t').append(d.dlcAppId != 0 && Library.optionalDlc(app, d) ? 1 : 0).append('\n');
        }
        h.append("DATA\t").append(p.dataSize).append('\n');
        h.append("COUNTS\t").append(p.changedFiles).append('\t').append(p.deletedFiles).append('\t').append(dirs).append('\n');
        p.header = h.toString();
        Log.i("Patch plan: " + p.changedFiles + " files (" + p.changedBytes + " bytes), " + p.reusedChunks + " chunks reused, "
                + p.needed.size() + " chunks to download (" + p.dataSize + " bytes), " + p.deletedFiles + " files to delete");
        return p;
    }

    static boolean sameContent(DepotManifest.FileEntry a, DepotManifest.FileEntry b) {
        if (a.size != b.size) return false;
        if (!isZero(a.shaContent) || !isZero(b.shaContent)) return Arrays.equals(a.shaContent, b.shaContent);
        if (a.chunks.size() != b.chunks.size()) return false;
        for (int i = 0; i < a.chunks.size(); i++) {
            if (!Arrays.equals(a.chunks.get(i).sha, b.chunks.get(i).sha) || a.chunks.get(i).offset != b.chunks.get(i).offset) return false;
        }
        return true;
    }

    static boolean isZero(byte[] b) {
        if (b == null || b.length == 0) return true;
        for (byte x : b) if (x != 0) return false;
        return true;
    }

    private static String lower(String s) { return s.replace('\\', '/').toLowerCase(Locale.ROOT); }

    static String oneLine(String s) { return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' '); }

    /** Folder of the update inside the updates folder: the game's name in Steam. */
    public static String folderName(Library.AppDetails app, Installed in) {
        String n = app.name != null && !app.name.trim().isEmpty() ? app.name : in.name != null && !in.name.trim().isEmpty() ? in.name : in.installDir;
        return sanitize(n);
    }

    /** True when {@code dir} already holds a finished update from build {@code from} to {@code to} of this app. */
    public static boolean alreadyDownloaded(java.io.File dir, int appId, long from, long to) {
        return alreadyDownloaded(dir, appId, from, to, null);
    }

    /**
     * The same, and the update holds exactly these depots ({@code null}: any), so an update downloaded without a DLC
     * does not count when the DLC is wanted now. Only the plan's header and its last line are read: the plan of a
     * large game is tens of megabytes.
     */
    public static boolean alreadyDownloaded(java.io.File dir, int appId, long from, long to, List<Library.Depot> depots) {
        java.io.File plan = new java.io.File(dir, "patch.txt"), data = new java.io.File(dir, "data.bin");
        if (!plan.isFile() || !data.isFile() || new java.io.File(dir, ".state").exists()) return false;
        try {
            try (java.io.RandomAccessFile r = new java.io.RandomAccessFile(plan, "r")) {
                if (r.length() < 4) return false;
                byte[] end = new byte[4];
                r.seek(r.length() - 4);
                r.readFully(end);
                if (!new String(end, StandardCharsets.US_ASCII).equals("END\n")) return false;
            }
            boolean app = false, build = false;
            long size = -1;
            Set<Integer> planDepots = new HashSet<>();
            try (java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(
                    new java.io.FileInputStream(plan), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    String[] f = line.split("\t");
                    if (f[0].equals("APP") && f.length > 1) app = f[1].equals(String.valueOf(appId));
                    else if (f[0].equals("BUILD") && f.length > 2) build = f[1].equals(String.valueOf(from)) && f[2].equals(String.valueOf(to));
                    else if (f[0].equals("DEPOT") && f.length > 1) planDepots.add(Integer.parseInt(f[1]));
                    else if (f[0].equals("DATA") && f.length > 1) size = Long.parseLong(f[1]);
                    else if (f[0].equals("COUNTS")) break;   // the header ends here
                }
            }
            if (depots != null) {
                Set<Integer> want = new HashSet<>();
                for (Library.Depot d : depots) want.add(d.depotId);
                if (!want.equals(planDepots)) return false;
            }
            return app && build && size == data.length();
        } catch (Exception e) {
            return false;
        }
    }

    public static String sanitize(String s) {
        String t = s.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        return t.isEmpty() ? "game" : t;
    }

    static byte[] utf8(String s) { return s.getBytes(StandardCharsets.UTF_8); }
}
