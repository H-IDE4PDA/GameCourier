package com.h_ide4pda.gamecourier.core;

import static com.h_ide4pda.gamecourier.core.I18n.t;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** Downloads the chosen depots of an app into a Steam library folder and writes its appmanifest. */
public final class Downloader {
    public interface Listener {
        void onStatus(String status);
        void onProgress(long doneBytes, long totalBytes, long bytesPerSecond, int doneChunks, int totalChunks);
        /** Before the data: files looked at, of all files. Ends with the next onStatus. */
        default void onPrepare(int doneFiles, int totalFiles) { }
    }

    public static final class CdnServer {
        String host, vhost, type;
        volatile boolean https;
        float load;
        int entries;
        volatile int failures;
        @Override public String toString() { return vhost + " (" + type + ")"; }
    }

    private static final class Target {
        final File file;
        final long offset;
        Target(File f, long o) { file = f; offset = o; }
    }

    private static final class Job {
        final int depotId;
        final byte[] depotKey;
        final DepotManifest.Chunk chunk;
        final String shaHex;
        final List<Target> targets = new ArrayList<>(1);
        final Journal journal;
        Job(int depotId, byte[] key, DepotManifest.Chunk c, String hex, Journal j) { this.depotId = depotId; depotKey = key; chunk = c; shaHex = hex; journal = j; }
    }

    /** Append-only list of finished chunk ids so an interrupted download can resume. */
    private static final class Journal {
        final File file;
        final Set<String> done = new HashSet<>();
        private OutputStream out;
        Journal(File f) throws IOException {
            file = f;
            if (f.exists()) {
                try (DataInputStream in = new DataInputStream(new FileInputStream(f))) {
                    byte[] b = new byte[20];
                    while (true) {
                        try { in.readFully(b); } catch (IOException eof) { break; }
                        done.add(hex(b));
                    }
                }
            }
            out = new FileOutputStream(f, true);
        }
        synchronized void add(byte[] sha) throws IOException { out.write(sha); out.flush(); }
        synchronized void close() { try { out.close(); } catch (IOException ignored) { } }
    }

    private final CMClient cm;
    private final Library.AppDetails app;
    private final List<Library.Depot> depots;
    private final String language;
    private final File libraryRoot;
    private final Listener listener;
    private volatile boolean stopped;
    private final List<CdnServer> servers = new ArrayList<>();
    private final AtomicInteger nextServer = new AtomicInteger();
    private final Map<String, String> cdnTokens = new ConcurrentHashMap<>();
    private int threads = 8;

    public Downloader(CMClient cm, Library.AppDetails app, List<Library.Depot> depots, String language, File libraryRoot, Listener listener) {
        this.cm = cm;
        this.app = app;
        this.depots = depots;
        this.language = language;
        this.libraryRoot = libraryRoot;
        this.listener = listener;
    }

    public void setThreads(int n) { threads = Math.max(1, Math.min(16, n)); }
    public void stop() { stopped = true; }
    public boolean isStopped() { return stopped; }

    public File gameDir() { return new File(new File(new File(libraryRoot, "steamapps"), "common"), app.installDir); }
    public File appManifestFile() { return new File(new File(libraryRoot, "steamapps"), "appmanifest_" + app.appId + ".acf"); }
    private File stateDir() { return new File(new File(libraryRoot, ".gamecourier"), String.valueOf(app.appId)); }

    /** Runs the whole download on the calling thread. Throws on failure; returns normally when done or stopped. */
    public void run() throws IOException {
        if (patchFrom != null) { runPatch(); return; }
        if (workshopItems != null) { runWorkshop(); return; }
        File state = stateDir();
        if (!state.isDirectory() && !state.mkdirs()) throw new IOException("Cannot create " + state);
        File game = gameDir();
        if (!game.isDirectory() && !game.mkdirs()) throw new IOException("Cannot create " + game);

        listener.onStatus(t(S.DL_001));
        loadServers();

        Map<Library.Depot, DepotManifest> manifests = new LinkedHashMap<>();
        Map<Integer, byte[]> keys = new HashMap<>();
        for (Library.Depot d : depots) {
            if (stopped) return;
            listener.onStatus(t(S.DL_002) + d.depotId);
            byte[] key = depotKey(d.depotId);
            if (key == null) {
                Log.w("No key for depot " + d.depotId + ", skipping");
                continue;
            }
            keys.put(d.depotId, key);
            listener.onStatus(t(S.DL_003) + d.depotId);
            DepotManifest m = manifest(d, key, state);
            manifests.put(d, m);
        }
        if (manifests.isEmpty()) throw new IOException("Steam did not give access to any depot of this game");

        List<Part> parts = new ArrayList<>();
        long sizeOnDisk = 0;
        for (Map.Entry<Library.Depot, DepotManifest> e : manifests.entrySet()) {
            parts.add(new Part(e.getKey().depotId, keys.get(e.getKey().depotId), e.getValue(), game));
            sizeOnDisk += filesSize(e.getValue());
        }
        if (!fetch(parts, state)) return;

        listener.onStatus(t(S.DL_007));
        writeAppManifest(manifests, sizeOnDisk);
        for (File f : listOrEmpty(state)) f.delete();
        state.delete();
        new File(libraryRoot, ".gamecourier").delete();
        listener.onStatus(t(S.QUEUE_010));
        Log.i("Download complete: " + app.name);
    }

    /** The files of one manifest, written under {@code dir}. */
    private static final class Part {
        final int depotId;
        final byte[] key;
        final DepotManifest m;
        final File dir;
        Part(int depotId, byte[] key, DepotManifest m, File dir) { this.depotId = depotId; this.key = key; this.m = m; this.dir = dir; }
    }

    private static long filesSize(DepotManifest m) {
        long n = 0;
        for (DepotManifest.FileEntry f : m.files) if (!f.isDirectory() && !f.isSymlink()) n += f.size;
        return n;
    }

    /**
     * Downloads the files of these manifests and checks every file against its SHA-1; chunks already done in an
     * earlier session (journals in {@code state}) are not fetched again. Returns false when stopped.
     */
    private boolean fetch(List<Part> parts, File state) throws IOException {
        listener.onStatus(t(S.DL_004));
        List<Job> jobs = new ArrayList<>();
        List<Journal> journals = new ArrayList<>();
        long totalBytes = 0, doneBytesInitial = 0, sizeOnDisk = 0;
        int totalChunks = 0, doneChunksInitial = 0;
        Map<String, Job> allJobs = new HashMap<>();
        List<Object[]> toVerify = new ArrayList<>();
        int files = 0, filesDone = 0;
        for (Part part : parts) for (DepotManifest.FileEntry f : part.m.files) if (!f.isDirectory() && !f.isSymlink()) files++;
        for (Part part : parts) {
            DepotManifest m = part.m;
            FilePrep prep = new FilePrep(part.dir, files, filesDone, listener);
            Journal j = new Journal(new File(state, "depot_" + part.depotId + "_" + Long.toUnsignedString(m.gid) + ".done"));
            journals.add(j);
            Map<String, Job> byChunk = new LinkedHashMap<>();
            for (DepotManifest.FileEntry f : m.files) {
                if (stopped) { for (Journal x : journals) x.close(); return false; }
                if (f.isDirectory()) { safeChild(part.dir, f.name).mkdirs(); continue; }
                if (f.isSymlink()) { Log.w("Symlink skipped: " + f.name + " -> " + f.linkTarget); continue; }
                File out = prep.file(f.name);
                sizeOnDisk += f.size;
                long dataEnd = 0;
                for (DepotManifest.Chunk c : f.chunks) {
                    dataEnd = Math.max(dataEnd, c.offset + c.originalSize);
                    String hex = hex(c.sha);
                    Job job = byChunk.get(hex);
                    if (job == null) {
                        job = new Job(part.depotId, part.key, c, hex, j);
                        byChunk.put(hex, job);
                    }
                    job.targets.add(new Target(out, c.offset));
                }
                prep.ready(out, f.size, dataEnd, f.shaContent != null && !SteamPatch.isZero(f.shaContent));
                toVerify.add(new Object[]{out, f, part.depotId + "_" + Long.toUnsignedString(m.gid)});
            }
            filesDone = prep.done();
            for (Job job : byChunk.values()) {
                allJobs.put(part.depotId + "_" + Long.toUnsignedString(m.gid) + ":" + job.shaHex, job);
                totalChunks++;
                totalBytes += job.chunk.compressedSize;
                if (j.done.contains(job.shaHex)) {
                    doneChunksInitial++;
                    doneBytesInitial += job.chunk.compressedSize;
                } else jobs.add(job);
            }
        }
        long free = libraryRoot.getUsableSpace();
        Log.i("Chunks to download: " + jobs.size() + " of " + totalChunks + ", disk " + sizeOnDisk + ", free " + free);

        try {
            download(jobs, totalBytes, doneBytesInitial, totalChunks, doneChunksInitial);
            if (stopped) return false;
            // Chunks counted as done in an earlier session are trusted by the journal, so every file is
            // checked against the SHA-1 in the manifest and the chunks of a file that differs come again.
            for (int round = 0; ; round++) {
                List<Object[]> bad = verifyFiles(toVerify);
                if (stopped) return false;
                if (bad.isEmpty()) break;
                if (round >= 2) throw new IOException(t(S.DL_005) + bad.size()
                        + t(S.DL_006) + ((DepotManifest.FileEntry) bad.get(0)[1]).name + ")");
                Log.w("Re-downloading the chunks of " + bad.size() + " files that failed verification");
                Map<String, Job> again = new LinkedHashMap<>();
                long againBytes = 0;
                for (Object[] b : bad) {
                    for (DepotManifest.Chunk c : ((DepotManifest.FileEntry) b[1]).chunks) {
                        String k = b[2] + ":" + hex(c.sha);
                        Job job = allJobs.get(k);
                        if (job != null && again.put(k, job) == null) againBytes += job.chunk.compressedSize;
                    }
                }
                download(new ArrayList<>(again.values()), againBytes, 0, again.size(), 0);
                if (stopped) return false;
            }
        } finally {
            for (Journal j : journals) j.close();
        }
        return !stopped;
    }

    /** Compares every downloaded file with the SHA-1 in its manifest; returns {file, entry, depot} of those that differ. */
    private List<Object[]> verifyFiles(List<Object[]> files) throws IOException {
        final List<Object[]> bad = java.util.Collections.synchronizedList(new ArrayList<Object[]>());
        final ConcurrentLinkedQueue<Object[]> queue = new ConcurrentLinkedQueue<>(files);
        final AtomicInteger checked = new AtomicInteger();
        final AtomicLong bytes = new AtomicLong();
        long total = 0;
        for (Object[] f : files) total += ((DepotManifest.FileEntry) f[1]).size;
        final long totalBytes = total;
        listener.onStatus(t(S.DL_008));
        List<Thread> workers = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            Thread t = new Thread(() -> {
                byte[] buf = new byte[1 << 20];
                java.security.MessageDigest md;
                try { md = java.security.MessageDigest.getInstance("SHA-1"); } catch (Exception e) { throw new RuntimeException(e); }
                Object[] item;
                while (!stopped && (item = queue.poll()) != null) {
                    File out = (File) item[0];
                    DepotManifest.FileEntry f = (DepotManifest.FileEntry) item[1];
                    checked.incrementAndGet();
                    if (f.size == 0 || SteamPatch.isZero(f.shaContent)) continue;
                    md.reset();
                    boolean ok;
                    try (InputStream in = new FileInputStream(out)) {
                        long len = 0;
                        int k;
                        while ((k = in.read(buf)) > 0) { md.update(buf, 0, k); len += k; bytes.addAndGet(k); }
                        ok = len == f.size && java.util.Arrays.equals(md.digest(), f.shaContent);
                    } catch (IOException e) {
                        ok = false;
                    }
                    if (!ok) { bad.add(item); Log.w("Verification failed: " + f.name); }
                }
            }, "verify-" + i);
            t.start();
            workers.add(t);
        }
        for (Thread t : workers) {
            while (t.isAlive()) {
                try { t.join(1000); } catch (InterruptedException e) { stopped = true; }
                listener.onStatus(t(S.DL_009) + checked.get() + " / " + files.size());
                listener.onProgress(bytes.get(), totalBytes, 0, 0, 0);
            }
        }
        Log.i("Verified " + files.size() + " files, " + bad.size() + " differ");
        return new ArrayList<>(bad);
    }

    // ------------------------------------------------------------- workshop

    private List<Workshop.Item> workshopItems;
    private File workshopDir;
    private long workshopBytes;

    /**
     * Switches this downloader to Workshop items of the app: each item's files go to {@code dir}/<item id>, with
     * workshop.txt (the list the installer works from), apply.cs and the installer's .bat.
     */
    public void setWorkshop(List<Workshop.Item> items, File dir) { workshopItems = items; workshopDir = dir; }

    /** Bytes of the Workshop items downloaded (their files on disk). */
    public long workshopBytes() { return workshopBytes; }

    private void runWorkshop() throws IOException {
        File dir = workshopDir;
        File state = new File(dir, ".state");
        if (!state.isDirectory() && !state.mkdirs()) throw new IOException("Cannot create " + state);
        listener.onStatus(t(S.DL_001));
        loadServers();
        // DepotDownloader does the same: the depot is appinfo's workshopdepot, else the app's own id
        int depot = app.workshopDepot != 0 ? app.workshopDepot : app.appId;
        listener.onStatus(t(S.DL_002) + depot);
        byte[] key = depotKey(depot);
        if (key == null) throw new IOException(t(S.WS_NO_ACCESS));
        Set<String> wanted = new HashSet<>();
        for (Workshop.Item it : workshopItems) wanted.add(String.valueOf(it.id));
        // items of an earlier download that are not wanted now leave the folder: it is copied to the computer whole
        for (File f : listOrEmpty(dir)) {
            if (f.isDirectory() && f.getName().matches("\\d+") && !wanted.contains(f.getName())) deleteTree(f);
        }
        List<Part> parts = new ArrayList<>();
        Map<Part, Workshop.Item> itemOf = new LinkedHashMap<>();
        Map<Workshop.Item, String> legacySha = new LinkedHashMap<>();
        for (Workshop.Item it : workshopItems) {
            if (stopped) return;
            if (it.legacy()) {
                // an old item kept as one web file: Steam keeps it as <handle>_legacy.bin in the item's folder
                listener.onStatus(t(S.WS_WEB_FILE) + it.title);
                File itemDir = new File(dir, String.valueOf(it.id));
                File f = new File(itemDir, it.legacyFileName());
                for (File o : listOrEmpty(itemDir)) if (!o.getName().equals(f.getName())) deleteTree(o);
                if (!f.isFile() || it.fileSize <= 0 || f.length() != it.fileSize) downloadWebFile(it.fileUrl, f, it.fileSize);
                if (stopped) return;
                legacySha.put(it, sha1Hex(f));
                continue;
            }
            listener.onStatus(t(S.WS_MANIFEST) + it.title);
            DepotManifest m = manifest(depot, it.manifest, key, state);
            File itemDir = new File(dir, String.valueOf(it.id));
            removeOtherFiles(itemDir, m);
            Part part = new Part(depot, key, m, itemDir);
            parts.add(part);
            itemOf.put(part, it);
        }
        if (!fetch(parts, state)) return;

        listener.onStatus(t(S.WS_WRITING));
        StringBuilder b = new StringBuilder("GAMECOURIER-WORKSHOP\t1\n");
        b.append("APP\t").append(app.appId).append('\t').append(app.installDir).append('\t').append(SteamPatch.oneLine(app.name)).append('\n');
        b.append("DEPOT\t").append(depot).append('\n');
        // the account the items are installed for: Steam keeps it with each item (subscribedby)
        if (cm.steamId() != 0) b.append("ACCOUNT\t").append(cm.steamId() & 0xFFFFFFFFL).append('\n');
        workshopBytes = 0;
        for (Part part : parts) {
            Workshop.Item it = itemOf.get(part);
            long size = filesSize(part.m);
            workshopBytes += size;
            b.append("ITEM\t").append(it.id).append('\t').append(Long.toUnsignedString(part.m.gid)).append('\t').append(it.timeUpdated)
                    .append('\t').append(size).append('\t').append(SteamPatch.oneLine(it.title)).append('\n');
            for (DepotManifest.FileEntry f : part.m.files) {
                if (f.isSymlink()) continue;
                if (f.isDirectory()) { b.append("D\t").append(it.id).append('\t').append(f.name).append('\n'); continue; }
                b.append("F\t").append(it.id).append('\t').append(f.size).append('\t')
                        .append(f.size == 0 || SteamPatch.isZero(f.shaContent) ? "-" : hex(f.shaContent)).append('\t').append(f.name).append('\n');
            }
        }
        for (Map.Entry<Workshop.Item, String> e : legacySha.entrySet()) {
            Workshop.Item it = e.getKey();
            long size = new File(new File(dir, String.valueOf(it.id)), it.legacyFileName()).length();
            workshopBytes += size;
            b.append("ITEM\t").append(it.id).append("\t-1\t").append(it.timeUpdated).append('\t').append(size).append('\t')
                    .append(SteamPatch.oneLine(it.title)).append('\t').append(Long.toUnsignedString(it.ugcHandle)).append('\n');
            b.append("F\t").append(it.id).append('\t').append(size).append('\t').append(e.getValue()).append('\t').append(it.legacyFileName()).append('\n');
        }
        b.append("END\n");
        writeFile(new File(dir, "workshop.txt"), b.toString().getBytes(StandardCharsets.UTF_8));
        writeFile(new File(dir, "apply.cs"), SteamPatch.utf8(PatchTool.SOURCE));
        for (String n : PatchTool.allNames(S.FILE_BAT_WORKSHOP)) if (!n.equals(t(S.FILE_BAT_WORKSHOP))) new File(dir, n).delete();
        writeFile(new File(dir, t(S.FILE_BAT_WORKSHOP)), PatchTool.bat().replace("\n", "\r\n").getBytes(StandardCharsets.US_ASCII));
        for (File f : listOrEmpty(state)) f.delete();
        state.delete();
        listener.onStatus(t(S.QUEUE_010));
        Log.i("Workshop items complete: " + parts.size() + " in " + dir + ", " + workshopBytes + " bytes");
    }

    /** Downloads a web file (an old Workshop item) to {@code out}, through a temporary file; checks the size when it is known. */
    private void downloadWebFile(String address, File out, long expected) throws IOException {
        File parent = out.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("Cannot create folder " + parent);
        File tmp = new File(out.getPath() + ".part");
        IOException last = null;
        for (int attempt = 0; attempt < 4 && !stopped; attempt++) {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
                c.setConnectTimeout(15000);
                c.setReadTimeout(30000);
                c.setInstanceFollowRedirects(true);
                c.setRequestProperty("User-Agent", "Valve/Steam HTTP Client 1.0");
                int code = c.getResponseCode();
                if (code != 200) {
                    InputStream es = c.getErrorStream();
                    if (es != null) es.close();
                    throw new HttpStatusException(code, "HTTP " + code + " for " + address);
                }
                long got = 0;
                try (InputStream in = c.getInputStream(); FileOutputStream o = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        if (stopped) throw new IOException("Stopped");
                        o.write(buf, 0, n);
                        got += n;
                        bytesWindow.addAndGet(n);
                    }
                }
                if (expected > 0 && got != expected) throw new IOException("Got " + got + " of " + expected + " bytes from " + address);
                if (out.exists() && !out.delete()) throw new IOException("Cannot replace " + out);
                if (!tmp.renameTo(out)) throw new IOException("Cannot write " + out);
                Log.i("Web file " + out.getName() + ": " + got + " bytes");
                return;
            } catch (IOException e) {
                last = e;
                Log.w("Web file attempt " + (attempt + 1) + ": " + e.getMessage());
                try { Thread.sleep(1000L << attempt); } catch (InterruptedException ie) { throw new IOException("Interrupted"); }
            }
        }
        tmp.delete();
        if (stopped) return;
        throw last != null ? last : new IOException("Download failed: " + address);
    }

    /** Files in an item's folder that its manifest no longer has (an older version downloaded before) are deleted. */
    private static void removeOtherFiles(File itemDir, DepotManifest m) {
        if (!itemDir.isDirectory()) return;
        Set<String> keep = new HashSet<>();
        for (DepotManifest.FileEntry f : m.files) keep.add(f.name.replace('\\', '/').toLowerCase(java.util.Locale.ROOT));
        removeOther(itemDir, "", keep);
    }

    private static void removeOther(File dir, String prefix, Set<String> keep) {
        for (File f : listOrEmpty(dir)) {
            String rel = prefix + f.getName();
            if (f.isDirectory()) {
                removeOther(f, rel + "/", keep);
                if (!keep.contains(rel.toLowerCase(java.util.Locale.ROOT))) f.delete();   // only when empty
            } else if (!keep.contains(rel.toLowerCase(java.util.Locale.ROOT))) {
                Log.i("Not in the item any more: " + rel);
                f.delete();
            }
        }
    }

    private static void deleteTree(File f) {
        for (File c : listOrEmpty(f)) deleteTree(c);
        f.delete();
    }

    // ---------------------------------------------------------------- patch

    private SteamPatch.Installed patchFrom;

    /** Switches this downloader to building an update for the computer whose appmanifest this is. */
    public void setPatchFrom(SteamPatch.Installed installed) { patchFrom = installed; }

    public File patchDir() {
        return new File(libraryRoot, SteamPatch.folderName(app, patchFrom));
    }

    private void runPatch() throws IOException {
        File dir = patchDir();
        File state = new File(dir, ".state");
        if (!state.isDirectory() && !state.mkdirs()) throw new IOException("Cannot create " + state);
        listener.onStatus(t(S.DL_001));
        loadServers();

        Log.i("Memory for the app: " + Runtime.getRuntime().maxMemory() / 1048576 + " MB");
        // A large game (Battlefield 6: about 75 MB per manifest) cannot keep two full manifests in the phone's
        // memory for an app, so they are read in three passes that keep only the chunk lists the plan uses
        // (see SteamPatch.OLD_INDEX). Each manifest is downloaded once and read again from its cached copy.
        Map<Integer, DepotManifest> oldM = new LinkedHashMap<>(), newM = new LinkedHashMap<>();
        Map<Integer, byte[]> keys = new HashMap<>();
        List<Library.Depot> changed = new ArrayList<>();
        for (Library.Depot d : depots) {
            if (stopped) return;
            Long oldGid = patchFrom.depots.get(d.depotId);
            if (oldGid != null && oldGid == d.manifestGid) continue;
            listener.onStatus(t(S.DL_002) + d.depotId);
            byte[] key = depotKey(d.depotId);
            if (key == null) throw new IOException(t(S.DL_010) + d.depotId);
            keys.put(d.depotId, key);
            changed.add(d);
        }
        for (Library.Depot d : changed) {
            if (stopped) return;
            Long oldGid = patchFrom.depots.get(d.depotId);
            if (oldGid == null) continue;
            listener.onStatus(t(S.DL_012) + d.depotId);
            oldM.put(d.depotId, oldManifest(d.depotId, oldGid, keys.get(d.depotId), state, SteamPatch.OLD_INDEX));
        }
        Map<String, DepotManifest.FileEntry> oldFiles = SteamPatch.oldFileIndex(oldM);
        for (Library.Depot d : changed) {
            if (stopped) return;
            listener.onStatus(t(S.DL_011) + d.depotId);
            newM.put(d.depotId, manifest(d.depotId, d.manifestGid, keys.get(d.depotId), state, SteamPatch.changedOnly(oldFiles)));
        }
        Set<SteamPatch.ShaKey> wanted = SteamPatch.wantedChunks(oldFiles, newM, depots);
        oldFiles = null;
        oldM.clear();
        for (Library.Depot d : changed) {
            if (stopped) return;
            Long oldGid = patchFrom.depots.get(d.depotId);
            if (oldGid != null) oldM.put(d.depotId, oldManifest(d.depotId, oldGid, keys.get(d.depotId), state, SteamPatch.reusable(wanted)));
        }
        wanted = null;
        if (stopped) return;
        listener.onStatus(t(S.DL_014));
        // The plan goes straight to a file: for a large game it is tens of megabytes of text.
        File planNew = new File(state, "patch.new");
        SteamPatch.Plan plan = SteamPatch.plan(patchFrom, app, depots, oldM, newM, planNew);
        // the plan keeps the chunks it downloads; the manifests are not needed any more
        oldM.clear();
        newM.clear();
        String planId = plan.sha1.substring(0, 12);

        File data = new File(dir, "data.bin");
        File planFile = new File(dir, "patch.txt");
        File journalFile = new File(state, "data_" + planId + ".done");
        if (!journalFile.exists()) {
            if (planFile.isFile() && data.isFile() && data.length() == plan.dataSize && planFile.length() == planNew.length()
                    && sha1Hex(planFile).equals(plan.sha1)) {
                // The same update was downloaded before and is complete: nothing to fetch again.
                Log.i("This update is already downloaded in " + dir);
                writeTool(dir);
                for (File f : listOrEmpty(state)) f.delete();
                state.delete();
                lastPlan = plan;
                listener.onProgress(1, 1, 0, 0, 0);
                listener.onStatus(t(S.QUEUE_010));
                return;
            }
            if (planFile.isFile() && data.isFile() && data.length() == plan.dataSize && olderPlanFormat(planFile, planNew)) {
                // The same update, downloaded by an app whose plan did not say which depot each file is from: the data
                // stays, only the plan and the installer are replaced (the installer can then install a DLC alone).
                Log.i("This update is already downloaded in " + dir + "; its plan now names the depot of each file");
                writeTool(dir);
                if (!planFile.delete() || !planNew.renameTo(planFile)) throw new IOException("Cannot replace " + planFile);
                for (File f : listOrEmpty(state)) f.delete();
                state.delete();
                lastPlan = plan;
                listener.onProgress(1, 1, 0, 0, 0);
                listener.onStatus(t(S.QUEUE_010));
                return;
            }
            // A different plan (another version on the computer or a newer build): the old update in this folder goes.
            for (File f : listOrEmpty(state)) if (f.getName().startsWith("data_")) f.delete();
            List<String> old = new ArrayList<>(Arrays.asList("patch.txt", "data.bin", "apply.cs"));
            old.addAll(Arrays.asList(PatchTool.allNames(S.FILE_BAT)));
            old.addAll(Arrays.asList(PatchTool.allNames(S.FILE_README_NAME)));
            for (String n : old) {
                File f = new File(dir, n);
                if (f.exists() && !f.delete()) throw new IOException("Cannot replace " + f);
            }
        }
        try (RandomAccessFile raf = new RandomAccessFile(data, "rw")) {
            if (raf.length() != plan.dataSize) raf.setLength(plan.dataSize);
        }
        Journal journal = new Journal(journalFile);
        List<Job> jobs = new ArrayList<>();
        long totalBytes = 0, doneBytes = 0;
        int doneChunks = 0;
        for (SteamPatch.Needed n : plan.needed) {
            String hex = hex(n.chunk.sha);
            Job job = new Job(n.depotId, keys.get(n.depotId), n.chunk, hex, journal);
            job.targets.add(new Target(data, n.dataOffset));
            totalBytes += n.chunk.compressedSize;
            if (journal.done.contains(hex)) { doneChunks++; doneBytes += n.chunk.compressedSize; }
            else jobs.add(job);
        }
        Log.i("Patch chunks to download: " + jobs.size() + " of " + plan.needed.size() + ", data.bin " + plan.dataSize + " bytes");
        try {
            download(jobs, totalBytes, doneBytes, plan.needed.size(), doneChunks);
        } finally {
            journal.close();
        }
        if (stopped) return;

        listener.onStatus(t(S.DL_015));
        writeTool(dir);
        if (planFile.exists() && !planFile.delete()) throw new IOException("Cannot replace " + planFile);
        if (!planNew.renameTo(planFile)) throw new IOException("Cannot move " + planNew + " to " + planFile);
        for (File f : listOrEmpty(state)) f.delete();
        state.delete();
        lastPlan = plan;
        listener.onStatus(t(S.QUEUE_010));
        Log.i("Patch complete: " + dir);
    }

    private void writeTool(File dir) throws IOException {
        // help files of another language (the phone's language changed) give way to this one
        for (String n : PatchTool.allNames(S.FILE_BAT)) if (!n.equals(PatchTool.batName())) new File(dir, n).delete();
        for (String n : PatchTool.allNames(S.FILE_README_NAME)) if (!n.equals(PatchTool.readmeName())) new File(dir, n).delete();
        writeFile(new File(dir, "apply.cs"), SteamPatch.utf8(PatchTool.SOURCE));
        writeFile(new File(dir, PatchTool.batName()), PatchTool.bat().replace("\n", "\r\n").getBytes(StandardCharsets.US_ASCII));
        writeFile(new File(dir, PatchTool.readmeName()), SteamPatch.utf8(PatchTool.readme(app.name, patchFrom.buildId, app.buildId).replace("\n", "\r\n")));
    }

    private SteamPatch.Plan lastPlan;
    public SteamPatch.Plan lastPlan() { return lastPlan; }

    /**
     * The same plan as {@code plan}, written by an earlier build of 0.7.4: without the depot of each file, or without
     * the optional-DLC flag of each depot. The data of such an update is the same, so it is kept.
     */
    static boolean olderPlanFormat(File old, File plan) throws IOException {
        String have = sha1Hex(old);
        return have.equals(planSha1(plan, false, false)) || have.equals(planSha1(plan, true, false));
    }

    /** SHA-1 of a plan with or without the depot at the end of FILE lines and the optional flag at the end of DEPOT lines. */
    static String planSha1(File plan, boolean fileDepots, boolean depotFlags) throws IOException {
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(new FileInputStream(plan), StandardCharsets.UTF_8))) {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-1");
            String line;
            while ((line = r.readLine()) != null) {
                if (!fileDepots && line.startsWith("FILE\t") && line.split("\t", -1).length == 5) line = line.substring(0, line.lastIndexOf('\t'));
                if (!depotFlags && line.startsWith("DEPOT\t") && line.split("\t", -1).length == 7) line = line.substring(0, line.lastIndexOf('\t'));
                md.update((line + "\n").getBytes(StandardCharsets.UTF_8));
            }
            return hex(md.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    static String sha1Hex(File f) throws IOException {
        try (java.io.InputStream in = new java.io.FileInputStream(f)) {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-1");
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            return hex(md.digest());
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    static String sha1Hex(byte[] b) {
        try { return hex(java.security.MessageDigest.getInstance("SHA-1").digest(b)); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private static File[] listOrEmpty(File dir) {
        File[] f = dir.listFiles();
        return f == null ? new File[0] : f;
    }

    /** Resolves a manifest path inside the game folder, refusing anything that escapes it. */
    static File safeChild(File root, String rel) throws IOException {
        File f = new File(root, rel);
        String r = root.getCanonicalPath(), p = f.getCanonicalPath();
        if (!p.equals(r) && !p.startsWith(r + File.separator)) throw new IOException("Unsafe path in manifest: " + rel);
        return f;
    }

    // ------------------------------------------------------------- servers

    private void loadServers() throws IOException {
        Proto.Msg r = cm.service("ContentServerDirectory.GetServersForSteamPipe#1",
                new Proto.Writer().uint32(1, cm.cellId()).uint32(2, 20), true, 30000);
        List<CdnServer> list = new ArrayList<>();
        for (Proto.Msg s : r.getMsgs(1)) {
            CdnServer c = new CdnServer();
            c.type = s.getString(1);
            c.host = s.getString(8);
            c.vhost = s.getString(9);
            if (c.vhost == null || c.vhost.isEmpty()) c.vhost = c.host;
            c.load = s.getFloat(5, 0);
            c.entries = Math.max(1, s.getInt(6, 1));
            String hs = s.getString(12);
            c.https = !"none".equalsIgnoreCase(hs == null ? "" : hs) && hs != null && !hs.isEmpty();
            List<Long> allowed = s.getLongs(13);
            boolean eligible = allowed.isEmpty() || allowed.contains((long) app.appId);
            if (s.getBool(10)) continue; // proxy entries are not content servers
            if (!eligible || c.vhost == null) continue;
            if (!"CDN".equals(c.type) && !"SteamCache".equals(c.type)) continue;
            list.add(c);
        }
        Collections.sort(list, (a, b) -> Float.compare(a.load, b.load));
        servers.clear();
        for (CdnServer c : list) for (int i = 0; i < Math.min(c.entries, 4); i++) servers.add(c);
        if (servers.isEmpty()) throw new IOException("Steam returned no download servers");
        Log.i("CDN servers: " + list);
    }

    private CdnServer pickServer() {
        synchronized (servers) {
            int n = servers.size();
            for (int k = 0; k < n; k++) {
                CdnServer s = servers.get(Math.floorMod(nextServer.getAndIncrement(), n));
                if (s.failures < 5) return s;
            }
            for (CdnServer s : servers) s.failures = 0;
            return servers.get(0);
        }
    }

    // -------------------------------------------------------- keys/manifests

    private byte[] depotKey(int depotId) throws IOException {
        CMClient.Packet p = cm.call(CMClient.CLIENT_GET_DEPOT_KEY, new Proto.Writer().uint32(1, depotId).uint32(2, app.appId), 30000);
        Proto.Msg m = p.msg();
        int r = m.getInt(1, 2);
        if (r != 1) {
            Log.w("Depot key for " + depotId + ": " + SteamException.name(r));
            return null;
        }
        return m.getBytes(3);
    }

    private DepotManifest manifest(Library.Depot d, byte[] key, File state) throws IOException {
        return manifest(d.depotId, d.manifestGid, key, state);
    }

    private DepotManifest oldManifest(int depotId, long gid, byte[] key, File state, DepotManifest.ChunkFilter filter) throws IOException {
        try {
            return manifest(depotId, gid, key, state, filter);
        } catch (IOException e) {
            throw new IOException(t(S.DL_013) + depotId + "): " + e.getMessage(), e);
        }
    }

    private DepotManifest manifest(int depotId, long gid, byte[] key, File state) throws IOException {
        return manifest(depotId, gid, key, state, null);
    }

    private DepotManifest manifest(int depotId, long gid, byte[] key, File state, DepotManifest.ChunkFilter filter) throws IOException {
        File cache = new File(state, "manifest_" + depotId + "_" + Long.toUnsignedString(gid) + ".bin");
        byte[] raw = null;
        if (!cache.isFile() || cache.length() == 0) {
            long code = 0;
            try {
                Proto.Msg r = cm.service("ContentServerDirectory.GetManifestRequestCode#1", new Proto.Writer()
                        .uint32(1, app.appId).uint32(2, depotId).varint(3, gid), true, 30000);
                code = r.getLong(1, 0);
            } catch (SteamException e) {
                Log.w("Manifest request code for " + depotId + ": " + e.getMessage());
            }
            // A Workshop item's manifest may come without a code: the content servers then take the address without it.
            if (code == 0 && workshopItems == null) throw new IOException("Steam did not issue a manifest code for depot " + depotId + " manifest " + Long.toUnsignedString(gid));
            IOException last = null;
            for (int attempt = 0; attempt < 6 && raw == null; attempt++) {
                CdnServer s = pickServer();
                String path = "/depot/" + depotId + "/manifest/" + Long.toUnsignedString(gid) + "/5" + (code != 0 ? "/" + Long.toUnsignedString(code) : "");
                try {
                    raw = DepotManifest.unzip(httpGet(s, depotId, path, -1));
                } catch (IOException e) {
                    last = e;
                    s.failures++;
                    Log.w("Manifest " + depotId + " from " + s + ": " + e.getMessage());
                }
            }
            if (raw == null) throw last != null ? last : new IOException("Manifest download failed");
            writeFile(cache, raw);
            raw = null;
        }
        // Read from the cache file mapped into memory: the raw manifest (75 MB for Battlefield 6) stays out of the heap.
        DepotManifest m;
        try (java.io.RandomAccessFile f = new java.io.RandomAccessFile(cache, "r")) {
            m = DepotManifest.parse(f.getChannel().map(java.nio.channels.FileChannel.MapMode.READ_ONLY, 0, f.length()), key, filter);
        }
        m.decryptFilenames(key);
        Log.i("Depot " + depotId + " manifest " + Long.toUnsignedString(gid) + ": " + m.files.size() + " files, " + m.totalOriginalSize + " bytes"
                + (filter != null ? " (chunk lists kept only where the update needs them)" : ""));
        return m;
    }

    private static final class HttpStatusException extends IOException {
        final int code;
        HttpStatusException(int code, String msg) { super(msg); this.code = code; }
    }

    private byte[] httpGet(CdnServer s, int depotId, String path, int expectedLength) throws IOException {
        boolean triedToken = false;
        while (true) {
            String token = cdnTokens.get(depotId + "@" + s.host);
            String q = token == null ? "" : (token.startsWith("?") ? token : "?" + token);
            URL url = new URL((s.https ? "https://" : "http://") + s.vhost + path + q);
            HttpURLConnection c = (HttpURLConnection) url.openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent", "Valve/Steam HTTP Client 1.0");
            c.setRequestProperty("Accept", "text/html,*/*;q=0.9");
            try {
                int code = c.getResponseCode();
                if (code == 403 && !triedToken) {
                    triedToken = true;
                    InputStream es = c.getErrorStream();
                    if (es != null) es.close();
                    if (requestCdnToken(depotId, s)) continue;
                }
                if (code != 200) {
                    InputStream es = c.getErrorStream();
                    if (es != null) es.close();
                    throw new HttpStatusException(code, "HTTP " + code);
                }
                InputStream in = c.getInputStream();
                byte[] data;
                if (expectedLength >= 0) {
                    data = new byte[expectedLength];
                    int p = 0;
                    while (p < expectedLength) {
                        if (stopped) throw new IOException("Stopped");
                        int n = in.read(data, p, expectedLength - p);
                        if (n < 0) throw new IOException("Connection closed after " + p + " of " + expectedLength + " bytes");
                        p += n;
                        bytesWindow.addAndGet(n);
                    }
                    in.close();
                } else {
                    // A manifest: read into one array of the announced size, not a growing buffer (large games).
                    long announced = c.getContentLengthLong();
                    if (announced > 0 && announced < Integer.MAX_VALUE - 16) {
                        data = new byte[(int) announced];
                        int p = 0, n;
                        while (p < data.length && (n = in.read(data, p, data.length - p)) > 0) p += n;
                        if (p != data.length) throw new IOException("Connection closed after " + p + " of " + announced + " bytes");
                    } else {
                        ByteArrayOutputStream o = new ByteArrayOutputStream();
                        byte[] b = new byte[65536];
                        int n;
                        while ((n = in.read(b)) > 0) o.write(b, 0, n);
                        data = o.toByteArray();
                    }
                    in.close();
                }
                if (expectedLength < 0) c.disconnect();
                return data;
            } catch (javax.net.ssl.SSLException e) {
                c.disconnect();
                if (s.https) {
                    Log.w("TLS failed for " + s.vhost + ", switching it to http: " + e.getMessage());
                    s.https = false;
                }
                throw e;
            } catch (IOException e) {
                c.disconnect();
                throw e;
            }
        }
    }

    private boolean requestCdnToken(int depotId, CdnServer s) {
        try {
            Proto.Msg r = cm.service("ContentServerDirectory.GetCDNAuthToken#1", new Proto.Writer()
                    .uint32(1, depotId).string(2, s.host).uint32(3, app.appId), true, 20000);
            String t = r.getString(1);
            if (t == null || t.isEmpty()) return false;
            cdnTokens.put(depotId + "@" + s.host, t);
            Log.i("Got CDN token for " + s.host);
            return true;
        } catch (IOException e) {
            Log.w("CDN token for " + s.host + ": " + e.getMessage());
            return false;
        }
    }

    // ------------------------------------------------------------ download

    private final AtomicLong bytesWindow = new AtomicLong();
    private static final AtomicInteger shaWarnings = new AtomicInteger();

    private void download(List<Job> jobs, long totalBytes, long doneInitial, int totalChunks, int doneChunksInitial) throws IOException {
        final ConcurrentLinkedQueue<Job> queue = new ConcurrentLinkedQueue<>(jobs);
        final AtomicLong done = new AtomicLong(doneInitial);
        final AtomicInteger doneChunks = new AtomicInteger(doneChunksInitial);
        final AtomicReference<IOException> fatal = new AtomicReference<>();
        listener.onStatus(t(S.DL_016));
        listener.onProgress(done.get(), totalBytes, 0, doneChunks.get(), totalChunks);
        List<Thread> workers = new ArrayList<>();
        for (int i = 0; i < Math.min(threads, Math.max(1, jobs.size())); i++) {
            Thread t = new Thread(() -> {
                Job job;
                while (!stopped && fatal.get() == null && (job = queue.poll()) != null) {
                    try {
                        fetch(job);
                        done.addAndGet(job.chunk.compressedSize);
                        doneChunks.incrementAndGet();
                    } catch (IOException e) {
                        if (!stopped) {
                            Log.e("Chunk " + job.shaHex + " failed for good", e);
                            fatal.compareAndSet(null, e);
                        }
                    } catch (Throwable t2) {
                        Log.e("Worker crashed", t2);
                        fatal.compareAndSet(null, new IOException(t2.toString(), t2));
                    }
                }
            }, "dl-" + i);
            t.start();
            workers.add(t);
        }
        long lastTime = System.currentTimeMillis();
        long speed = 0;
        while (true) {
            boolean alive = false;
            for (Thread t : workers) if (t.isAlive()) alive = true;
            if (!alive) break;
            try { Thread.sleep(500); } catch (InterruptedException e) { stopped = true; }
            long now = System.currentTimeMillis();
            if (now - lastTime >= 1000) {
                long b = bytesWindow.getAndSet(0);
                long inst = b * 1000 / Math.max(1, now - lastTime);
                speed = speed == 0 ? inst : (speed * 7 + inst * 3) / 10;
                lastTime = now;
                listener.onProgress(done.get(), totalBytes, speed, doneChunks.get(), totalChunks);
            }
        }
        listener.onProgress(done.get(), totalBytes, speed, doneChunks.get(), totalChunks);
        if (fatal.get() != null && !stopped) throw fatal.get();
    }

    private void fetch(Job job) throws IOException {
        IOException last = null;
        for (int attempt = 0; attempt < 8 && !stopped; attempt++) {
            CdnServer s = pickServer();
            try {
                byte[] enc = httpGet(s, job.depotId, "/depot/" + job.depotId + "/chunk/" + job.shaHex, job.chunk.compressedSize);
                byte[] data = ChunkCodec.process(enc, job.depotKey, job.chunk.originalSize, job.chunk.crc);
                if (!job.shaHex.equals(sha1Hex(data)) && shaWarnings.incrementAndGet() <= 3) {
                    Log.w("Chunk " + job.shaHex + ": SHA-1 of the data differs (Adler-32 matched)");
                }
                for (Target t : job.targets) {
                    try (RandomAccessFile raf = new RandomAccessFile(t.file, "rw")) {
                        raf.seek(t.offset);
                        raf.write(data);
                    }
                }
                job.journal.add(job.chunk.sha);
                if (s.failures > 0) s.failures--;
                return;
            } catch (IOException e) {
                if (stopped) throw e;
                last = e;
                s.failures++;
                Log.w("Chunk " + job.shaHex + " attempt " + (attempt + 1) + " via " + s + ": " + e.getMessage());
                if (e instanceof HttpStatusException && ((HttpStatusException) e).code == 404 && attempt >= 3) break;
                try { Thread.sleep(Math.min(8000, 500L << Math.min(attempt, 4))); } catch (InterruptedException ie) { throw new IOException("Interrupted"); }
            }
        }
        throw last != null ? last : new IOException("Stopped");
    }

    // -------------------------------------------------------- appmanifest

    private void writeAppManifest(Map<Library.Depot, DepotManifest> manifests, long sizeOnDisk) throws IOException {
        KV root = new KV("AppState", null);
        root.add("appid", String.valueOf(app.appId))
                .add("universe", "1")
                .add("LauncherPath", "")
                .add("name", app.name)
                .add("StateFlags", "4")
                .add("installdir", app.installDir)
                .add("LastUpdated", String.valueOf(System.currentTimeMillis() / 1000))
                .add("LastPlayed", "0")
                .add("SizeOnDisk", String.valueOf(sizeOnDisk))
                .add("StagingSize", "0")
                .add("buildid", String.valueOf(app.buildId))
                .add("LastOwner", Long.toUnsignedString(cm.steamId()))
                .add("DownloadType", "1")
                .add("UpdateResult", "0")
                .add("BytesToDownload", "0")
                .add("BytesDownloaded", "0")
                .add("BytesToStage", "0")
                .add("BytesStaged", "0")
                .add("TargetBuildID", "0")
                .add("AutoUpdateBehavior", "0")
                .add("AllowOtherDownloadsWhileRunning", "0")
                .add("ScheduledAutoUpdate", "0");
        KV inst = root.addSection("InstalledDepots");
        for (Map.Entry<Library.Depot, DepotManifest> e : manifests.entrySet()) {
            KV d = inst.addSection(String.valueOf(e.getKey().depotId));
            d.add("manifest", Long.toUnsignedString(e.getValue().gid));
            d.add("size", String.valueOf(e.getValue().totalOriginalSize));
            if (e.getKey().dlcAppId != 0) d.add("dlcappid", String.valueOf(e.getKey().dlcAppId));
        }
        // Steam picks depots by this language, so it is the language of the depots installed (see installLanguage).
        String lang = Library.installLanguage(app, language);
        // Owned DLC left out of the download: Steam would download it on its own unless it is switched off, the way
        // Steam records a DLC unticked in the game's properties (DisabledDLC, appids separated by commas).
        String disabled = disabledDlc(app, lang, manifests.keySet());
        // Optional DLC downloaded (Counter-Strike 2 Workshop Tools): Steam keeps them only while they are listed here.
        java.util.TreeSet<Integer> opt = new java.util.TreeSet<>();
        for (Library.Depot d : manifests.keySet()) if (d.dlcAppId != 0 && Library.optionalDlc(app, d)) opt.add(d.dlcAppId);
        StringBuilder optional = new StringBuilder();
        for (int x : opt) { if (optional.length() > 0) optional.append(','); optional.append(x); }
        KV uc = root.addSection("UserConfig").add("language", lang);
        KV mc = root.addSection("MountedConfig").add("language", lang);
        if (optional.length() > 0) {
            uc.add("optionaldlc", optional.toString());
            mc.add("optionaldlc", optional.toString());
            Log.i("Optional DLC in the appmanifest: " + optional);
        }
        if (!disabled.isEmpty()) {
            uc.add("DisabledDLC", disabled);
            mc.add("DisabledDLC", disabled);
            Log.i("DLC switched off in the appmanifest: " + disabled);
        }
        File f = appManifestFile();
        f.getParentFile().mkdirs();
        writeFile(f, root.toText().getBytes(StandardCharsets.UTF_8));
        Log.i("Wrote " + f);
    }

    /** Owned DLC with files for this language that are not among the downloaded depots, sorted, comma-separated. */
    static String disabledDlc(Library.AppDetails app, String language, java.util.Collection<Library.Depot> downloaded) {
        Set<Integer> have = new HashSet<>();
        for (Library.Depot d : downloaded) if (d.dlcAppId != 0) have.add(d.dlcAppId);
        java.util.TreeSet<Integer> off = new java.util.TreeSet<>();
        for (Library.Depot d : Library.select(app, language, true)) if (d.dlcAppId != 0 && !have.contains(d.dlcAppId)) off.add(d.dlcAppId);
        StringBuilder sb = new StringBuilder();
        for (int x : off) { if (sb.length() > 0) sb.append(','); sb.append(x); }
        return sb.toString();
    }

    // ----------------------------------------------------------------- io

    static byte[] readFile(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) { return CMClient.readAll(in); }
    }

    static void writeFile(File f, byte[] data) throws IOException {
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream o = new FileOutputStream(tmp)) { o.write(data); }
        if (f.exists() && !f.delete()) throw new IOException("Cannot replace " + f);
        if (!tmp.renameTo(f)) throw new IOException("Cannot write " + f);
    }

    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder(b.length * 2);
        for (byte x : b) {
            s.append(Character.forDigit((x >> 4) & 15, 16));
            s.append(Character.forDigit(x & 15, 16));
        }
        return s.toString();
    }
}
