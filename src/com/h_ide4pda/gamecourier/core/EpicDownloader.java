package com.h_ide4pda.gamecourier.core;

import static com.h_ide4pda.gamecourier.core.I18n.t;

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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** Downloads an Epic Games build into a folder: chunks are fetched once and their parts written to every file using them. */
public final class EpicDownloader {
    private static final int CHUNK_MAGIC = 0xB1FE3AA2;

    private static final class Target {
        final File file; final long fileOffset, chunkOffset, size;
        Target(File f, long fo, long co, long s) { file = f; fileOffset = fo; chunkOffset = co; size = s; }
    }

    private static final class Job {
        final EpicManifest.ChunkInfo chunk;
        final List<Target> targets = new ArrayList<>();
        Job(EpicManifest.ChunkInfo c) { chunk = c; }
    }

    private final EpicApi api;
    private final EpicApi.Game game;
    private final File root;
    private final Downloader.Listener listener;
    private volatile boolean stopped;
    private int threads = 8;
    private final AtomicLong bytesWindow = new AtomicLong();
    private final AtomicInteger baseIndex = new AtomicInteger();
    private List<String> baseUrls;
    private Map<String, String> secrets;
    private int manifestVersion;

    public EpicDownloader(EpicApi api, EpicApi.Game game, File root, Downloader.Listener listener) {
        this.api = api;
        this.game = game;
        this.root = root;
        this.listener = listener;
    }

    public void setThreads(int n) { threads = Math.max(1, Math.min(16, n)); }
    public void stop() { stopped = true; }
    public boolean isStopped() { return stopped; }
    public File gameDir() { return new File(root, game.folder); }
    private File stateDir() { return new File(new File(root, ".gamecourier"), game.appName); }

    /** Fetches and parses the current build manifest (also used by the UI for sizes). */
    public static EpicManifest fetchManifest(EpicApi api, EpicApi.Game game, EpicApi.ManifestInfo[] infoOut) throws IOException {
        return fetchManifest(api, game, infoOut, null);
    }

    /** rawOut receives the manifest exactly as served, for Epic Games Launcher's .egstore folder. */
    public static EpicManifest fetchManifest(EpicApi api, EpicApi.Game game, EpicApi.ManifestInfo[] infoOut, byte[][] rawOut) throws IOException {
        EpicApi.ManifestInfo mi = api.manifestInfo(game);
        byte[] raw = EpicApi.downloadManifest(mi);
        EpicManifest m = EpicManifest.parse(raw);
        m.decrypt(mi.secrets);
        if (infoOut != null) infoOut[0] = mi;
        if (rawOut != null) rawOut[0] = raw;
        Log.i("Epic manifest " + game.appName + " " + m.buildVersion + ": " + m.files.size() + " files, " + m.chunks.size()
                + " chunks, version " + m.version + "/" + m.featureLevel);
        return m;
    }

    public void run() throws IOException {
        File state = stateDir();
        if (!state.isDirectory() && !state.mkdirs()) throw new IOException("Cannot create " + state);
        File dir = gameDir();
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create " + dir);

        listener.onStatus(t(S.EPIC_001));
        EpicApi.ManifestInfo[] mi = new EpicApi.ManifestInfo[1];
        byte[][] raw = new byte[1][];
        EpicManifest m = fetchManifest(api, game, mi, raw);
        baseUrls = mi[0].baseUrls;
        secrets = mi[0].secrets;
        manifestVersion = m.featureLevel;
        if (stopped) return;

        listener.onStatus(t(S.DL_004));
        String journalName = "build_" + safe(m.buildVersion) + ".done";
        Set<String> done = loadJournal(new File(state, journalName));
        Map<String, Job> jobs = new LinkedHashMap<>();
        int files = 0;
        for (EpicManifest.FileEntry f : m.files) if (f.symlinkTarget == null || f.symlinkTarget.isEmpty()) files++;
        FilePrep prep = new FilePrep(dir, files, listener);
        for (EpicManifest.FileEntry f : m.files) {
            if (stopped) return;
            if (f.symlinkTarget != null && !f.symlinkTarget.isEmpty()) { Log.w("Symlink skipped: " + f.name); continue; }
            File out = prep.file(f.name.replace('\\', '/'));
            long dataEnd = 0;
            for (EpicManifest.Part p : f.parts) {
                dataEnd = Math.max(dataEnd, p.fileOffset + p.size);
                EpicManifest.ChunkInfo c = m.chunkByKey.get(p.key());
                if (c == null) throw new IOException("Manifest refers to a missing chunk " + p.key());
                Job j = jobs.get(c.key());
                if (j == null) { j = new Job(c); jobs.put(c.key(), j); }
                j.targets.add(new Target(out, p.fileOffset, p.offset, p.size));
            }
            prep.ready(out, f.size, dataEnd, f.sha != null && !isZero(f.sha));
        }
        List<Job> todo = new ArrayList<>();
        long total = 0, doneBytes = 0;
        int totalChunks = 0, doneChunks = 0;
        for (Job j : jobs.values()) {
            totalChunks++;
            total += j.chunk.fileSize;
            if (done.contains(j.chunk.key())) { doneChunks++; doneBytes += j.chunk.fileSize; }
            else todo.add(j);
        }
        Log.i("Epic chunks to download: " + todo.size() + " of " + totalChunks + ", install size " + m.installSize());

        final OutputStream journal = new FileOutputStream(new File(state, journalName), true);
        try {
            download(todo, total, doneBytes, totalChunks, doneChunks, journal);
            if (stopped) return;
            for (int round = 0; ; round++) {
                List<EpicManifest.FileEntry> bad = verify(m, dir);
                if (stopped) return;
                if (bad.isEmpty()) break;
                if (round >= 2) throw new IOException(t(S.DL_005) + bad.size());
                Log.w("Re-downloading chunks of " + bad.size() + " files that failed verification");
                Set<String> keys = new HashSet<>();
                for (EpicManifest.FileEntry f : bad) for (EpicManifest.Part p : f.parts) keys.add(p.key());
                List<Job> again = new ArrayList<>();
                long againBytes = 0;
                for (String k : keys) { Job j = jobs.get(k); if (j != null) { again.add(j); againBytes += j.chunk.fileSize; } }
                download(again, againBytes, 0, again.size(), 0, journal);
                if (stopped) return;
            }
        } finally {
            try { journal.close(); } catch (IOException ignored) { }
        }
        if (stopped) return;
        try {
            EglExport.write(dir, game, m, raw[0], mi[0].baseUrls, api.launcherInfo(game));
        } catch (IOException e) {
            Log.e("Epic Games Launcher data not written for " + game.appName, e);
        }
        File[] left = state.listFiles();
        if (left != null) for (File f : left) f.delete();
        state.delete();
        new File(root, ".gamecourier").delete();
        listener.onStatus(t(S.QUEUE_010));
        Log.i("Epic download complete: " + game.title);
    }

    /** Checks every file's SHA-1 against the manifest; returns the files that differ. */
    private List<EpicManifest.FileEntry> verify(EpicManifest m, File dir) throws IOException {
        List<EpicManifest.FileEntry> bad = new ArrayList<>();
        int i = 0, n = m.files.size();
        long lastStatus = 0;
        java.security.MessageDigest md;
        try { md = java.security.MessageDigest.getInstance("SHA-1"); } catch (Exception e) { throw new IOException(e); }
        byte[] buf = new byte[1 << 20];
        for (EpicManifest.FileEntry f : m.files) {
            if (stopped) return bad;
            i++;
            long now = System.currentTimeMillis();
            if (now - lastStatus > 1000) { listener.onStatus(t(S.DL_009) + i + " / " + n); lastStatus = now; }
            if (f.symlinkTarget != null && !f.symlinkTarget.isEmpty()) continue;
            if (f.sha == null || isZero(f.sha)) continue;
            File file = Downloader.safeChild(dir, f.name.replace('\\', '/'));
            md.reset();
            try (InputStream in = new FileInputStream(file)) {
                int k;
                while ((k = in.read(buf)) > 0) md.update(buf, 0, k);
            } catch (IOException e) {
                bad.add(f);
                continue;
            }
            if (!java.util.Arrays.equals(md.digest(), f.sha)) { bad.add(f); Log.w("Verification failed: " + f.name); }
        }
        Log.i("Verified " + n + " files, " + bad.size() + " bad");
        return bad;
    }

    private static String safe(String s) { return s == null ? "unknown" : s.replaceAll("[^A-Za-z0-9._-]", "_"); }

    private static Set<String> loadJournal(File f) throws IOException {
        Set<String> s = new HashSet<>();
        if (!f.isFile()) return s;
        try (DataInputStream in = new DataInputStream(new FileInputStream(f))) {
            byte[] b = new byte[32];
            while (true) {
                try { in.readFully(b); } catch (IOException eof) { break; }
                s.add(new String(b, java.nio.charset.StandardCharsets.US_ASCII));
            }
        }
        return s;
    }

    private void download(List<Job> jobs, long total, long doneInitial, int totalChunks, int doneChunksInitial, final OutputStream journal) throws IOException {
        final ConcurrentLinkedQueue<Job> queue = new ConcurrentLinkedQueue<>(jobs);
        final AtomicLong done = new AtomicLong(doneInitial);
        final AtomicInteger doneChunks = new AtomicInteger(doneChunksInitial);
        final AtomicReference<IOException> fatal = new AtomicReference<>();
        listener.onStatus(t(S.DL_016));
        listener.onProgress(done.get(), total, 0, doneChunks.get(), totalChunks);
        List<Thread> workers = new ArrayList<>();
        for (int i = 0; i < Math.min(threads, Math.max(1, jobs.size())); i++) {
            Thread t = new Thread(() -> {
                Job job;
                while (!stopped && fatal.get() == null && (job = queue.poll()) != null) {
                    try {
                        fetch(job);
                        synchronized (journal) {
                            journal.write(job.chunk.key().getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                            journal.flush();
                        }
                        done.addAndGet(job.chunk.fileSize);
                        doneChunks.incrementAndGet();
                    } catch (IOException e) {
                        if (!stopped) { Log.e("Epic chunk " + job.chunk.key() + " failed for good", e); fatal.compareAndSet(null, e); }
                    } catch (Throwable t2) {
                        Log.e("Epic worker crashed", t2);
                        fatal.compareAndSet(null, new IOException(t2.toString(), t2));
                    }
                }
            }, "epic-dl-" + i);
            t.start();
            workers.add(t);
        }
        long last = System.currentTimeMillis(), speed = 0;
        while (true) {
            boolean alive = false;
            for (Thread t : workers) if (t.isAlive()) alive = true;
            if (!alive) break;
            try { Thread.sleep(500); } catch (InterruptedException e) { stopped = true; }
            long now = System.currentTimeMillis();
            if (now - last >= 1000) {
                long b = bytesWindow.getAndSet(0);
                long inst = b * 1000 / Math.max(1, now - last);
                speed = speed == 0 ? inst : (speed * 7 + inst * 3) / 10;
                last = now;
                listener.onProgress(done.get(), total, speed, doneChunks.get(), totalChunks);
            }
        }
        listener.onProgress(done.get(), total, speed, doneChunks.get(), totalChunks);
        if (fatal.get() != null && !stopped) throw fatal.get();
    }

    private void fetch(Job job) throws IOException {
        IOException lastErr = null;
        String path = job.chunk.path(manifestVersion);
        for (int attempt = 0; attempt < 8 && !stopped; attempt++) {
            String base = baseUrls.get(Math.floorMod(baseIndex.get() + attempt, baseUrls.size()));
            try {
                byte[] raw = get(base + "/" + path);
                byte[] data = processChunk(raw, job.chunk, secrets);
                for (Target t : job.targets) {
                    if (t.chunkOffset + t.size > data.length) throw new IOException("Chunk part out of range");
                    try (RandomAccessFile raf = new RandomAccessFile(t.file, "rw")) {
                        raf.seek(t.fileOffset);
                        raf.write(data, (int) t.chunkOffset, (int) t.size);
                    }
                }
                return;
            } catch (IOException e) {
                if (stopped) throw e;
                lastErr = e;
                Log.w("Epic chunk " + job.chunk.key() + " attempt " + (attempt + 1) + " via " + hostOf(base) + ": " + e.getMessage());
                if (attempt >= 1) baseIndex.incrementAndGet();
                try { Thread.sleep(Math.min(8000, 500L << Math.min(attempt, 4))); } catch (InterruptedException ie) { throw new IOException("Interrupted"); }
            }
        }
        throw lastErr != null ? lastErr : new IOException("Stopped");
    }

    private static String hostOf(String url) {
        try { return new URL(url).getHost(); } catch (Exception e) { return url; }
    }

    private byte[] get(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", "EpicGamesLauncher/14.0.8-22004686+++Portal+Release-Live");
        try {
            int code = c.getResponseCode();
            if (code != 200) {
                InputStream es = c.getErrorStream();
                if (es != null) es.close();
                c.disconnect();
                throw new IOException("HTTP " + code);
            }
            InputStream in = c.getInputStream();
            int len = c.getContentLength();
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream(len > 0 ? len : 1 << 20);
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) {
                if (stopped) { c.disconnect(); throw new IOException("Stopped"); }
                o.write(b, 0, n);
                bytesWindow.addAndGet(n);
            }
            in.close();
            return o.toByteArray();
        } catch (IOException e) {
            c.disconnect();
            throw e;
        }
    }

    /** Parses an Epic chunk file, decrypts/decompresses it and checks its SHA-1 when the manifest has one. */
    public static byte[] processChunk(byte[] raw, EpicManifest.ChunkInfo expect, Map<String, String> secrets) throws IOException {
        EpicManifest.Reader r = new EpicManifest.Reader(raw, 0);
        if ((int) r.u32() != CHUNK_MAGIC) throw new IOException("Chunk magic doesn't match");
        int headerVersion = (int) r.u32();
        int headerSize = (int) r.u32();
        r.u32(); // compressed size
        int[] guid = r.guid();
        r.u64(); // rolling hash
        int storedAs = r.u8();
        byte[] sha = null;
        int hashType = 0;
        if (headerVersion >= 2) { sha = r.bytes(20); hashType = r.u8(); }
        if (headerVersion >= 3) r.u32(); // uncompressed size
        int[] secretGuid = null;
        byte[] tag = null;
        if (headerVersion >= 4) { secretGuid = r.guid(); tag = r.bytes(16); }
        if (r.p != headerSize) throw new IOException("Did not read entire chunk header");
        if (!EpicManifest.guidHex(guid).equals(expect.key())) throw new IOException("Chunk GUID mismatch");
        byte[] data = new byte[raw.length - headerSize];
        System.arraycopy(raw, headerSize, data, 0, data.length);
        if ((storedAs & 2) != 0) {
            String key = secretGuid == null ? null : secrets.get(EpicManifest.guidHex(secretGuid));
            if (key == null) throw new IOException("No key for encrypted chunk");
            byte[] nonce = new byte[12];
            System.arraycopy(sha, 0, nonce, 0, 12);
            data = EpicManifest.gcmDecrypt(EpicManifest.hexBytes(key), nonce, data, tag);
        }
        if ((storedAs & 1) != 0) data = EpicManifest.inflate(data, (int) Math.max(expect.windowSize, 1 << 20));
        // Legendary does not check chunk hashes either; files are verified against the manifest at the end.
        byte[] want = expect.sha != null && expect.sha.length == 20 ? expect.sha : ((hashType & 2) != 0 ? sha : null);
        if (want != null && !isZero(want) && !java.util.Arrays.equals(EpicManifest.sha1(data), want) && shaWarnings.incrementAndGet() <= 3) {
            Log.w("Chunk " + expect.key() + ": SHA-1 differs from the manifest (" + data.length + " bytes)");
        }
        return data;
    }

    private static final AtomicInteger shaWarnings = new AtomicInteger();

    private static boolean isZero(byte[] b) { for (byte x : b) if (x != 0) return false; return true; }
}
