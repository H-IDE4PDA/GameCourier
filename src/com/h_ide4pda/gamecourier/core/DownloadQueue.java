package com.h_ide4pda.gamecourier.core;

import static com.h_ide4pda.gamecourier.core.I18n.t;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * One active download plus up to {@link #MAX_WAITING} waiting ones and a list of finished ones.
 * Kept in a small JSON file so the queue survives the app being closed or killed.
 * The worker (DownloadService) calls {@link #begin()} and {@link #finish}; the UI calls the rest.
 */
public final class DownloadQueue {
    public static final int MAX_WAITING = 10;
    public static final int MAX_HISTORY = 30;

    public static final String QUEUED = "queued", RUNNING = "running", PAUSED = "paused",
            DONE = "done", ERROR = "error", CANCELLED = "cancelled";

    /** What to download plus its progress. Descriptor fields are fixed; the rest is written by the worker. */
    public static final class Job {
        public int id;
        public String kind = "steam";                  // steam, steam-patch, steam-workshop, epic
        public String name = "";
        public int appId;
        public String language;
        public List<Integer> depotIds = new ArrayList<>();
        public byte[] acf;                             // steam-patch: appmanifest from the computer
        public List<Integer> addDlc = new ArrayList<>();   // steam-patch: owned DLC to add to the game on the computer
        public List<Long> workshopIds = new ArrayList<>();  // steam-workshop: the Workshop items to download
        public String epicAppName, epicNamespace, epicCatalogItemId, epicFolder, epicBuildVersion;
        public long estimate;                          // bytes on disk, 0 when not known

        public volatile String phase = QUEUED;
        public volatile String status = t(S.QUEUE_001), error;
        public volatile long done, total, speed;
        public volatile int doneChunks, totalChunks;
        public volatile int prepDone, prepTotal;       // files readied before the data comes; total 0 at any other time
        public boolean preparing() { return running() && prepTotal > 0; }
        public volatile String gameDir, installDir, patchSummary;
        public volatile long finishedAt;
        public volatile long wifiBytes, mobileBytes;   // traffic of this job by network type
        public volatile boolean cancel;

        public boolean running() { return RUNNING.equals(phase); }
        public boolean finished() { return DONE.equals(phase) || ERROR.equals(phase) || CANCELLED.equals(phase); }

        public String key() { return kind + ":" + ("epic".equals(kind) ? epicAppName : String.valueOf(appId)); }

        public EpicApi.Game epicGame() {
            EpicApi.Game g = new EpicApi.Game();
            g.appName = epicAppName;
            g.namespace = epicNamespace;
            g.catalogItemId = epicCatalogItemId;
            g.title = name;
            g.folder = epicFolder;
            g.buildVersion = epicBuildVersion;
            return g;
        }

        Job copyDescriptor() {
            Job j = new Job();
            j.kind = kind; j.name = name; j.appId = appId; j.language = language; j.depotIds = new ArrayList<>(depotIds);
            j.addDlc = new ArrayList<>(addDlc);
            j.workshopIds = new ArrayList<>(workshopIds);
            j.acf = acf; j.epicAppName = epicAppName; j.epicNamespace = epicNamespace; j.epicCatalogItemId = epicCatalogItemId;
            j.epicFolder = epicFolder; j.epicBuildVersion = epicBuildVersion; j.estimate = estimate; j.installDir = installDir;
            return j;
        }
    }

    public static final class Result {
        public final boolean ok, startNow;
        public final String message;
        Result(boolean ok, boolean startNow, String message) { this.ok = ok; this.startNow = startNow; this.message = message; }
    }

    /** What the caller has to do after {@link #cancel}. */
    public enum After { NOTHING, STOP_WORKER, START_WORKER }

    private final File store;
    private Job active;
    private final List<Job> waiting = new ArrayList<>();
    private final List<Job> history = new ArrayList<>();
    private boolean paused;
    private int nextId = 1;
    private volatile int version;

    public DownloadQueue(File store) {
        this.store = store;
        load();
    }

    // ---------------------------------------------------------------- reads

    public synchronized Job active() { return active; }
    public synchronized List<Job> waiting() { return new ArrayList<>(waiting); }
    public synchronized List<Job> history() { return new ArrayList<>(history); }
    public synchronized boolean paused() { return paused; }
    public synchronized boolean busy() { return active != null; }
    public synchronized int waitingCount() { return waiting.size(); }
    /** Changes whenever a job is added, removed, moved or changes phase. */
    public int version() { return version; }

    public synchronized long queuedEstimate() {
        long s = active != null ? Math.max(0, active.estimate - active.done) : 0;
        for (Job j : waiting) s += j.estimate;
        return s;
    }

    // -------------------------------------------------------------- changes

    public synchronized Result add(Job j) {
        String key = j.key();
        if (active != null && active.key().equals(key)) return new Result(false, false, t(S.UI_LQ) + j.name + t(S.QUEUE_002));
        for (Job w : waiting) if (w.key().equals(key)) return new Result(false, false, t(S.UI_LQ) + j.name + t(S.QUEUE_003));
        j.id = nextId++;
        j.phase = QUEUED;
        j.status = t(S.QUEUE_001);
        j.error = null;
        j.cancel = false;
        if (active == null) {
            active = j;
            paused = false;
            changed();
            return new Result(true, true, t(S.QUEUE_004) + j.name + t(S.QUEUE_005));
        }
        if (waiting.size() >= MAX_WAITING) {
            return new Result(false, false, t(S.QUEUE_006) + MAX_WAITING + t(S.QUEUE_007));
        }
        waiting.add(j);
        changed();
        return new Result(true, false, t(S.UI_LQ) + j.name + t(S.QUEUE_008) + waiting.size() + t(S.UI_112) + MAX_WAITING + ".");
    }

    /** Worker: the job to run now, or null when the queue is empty or paused. */
    public synchronized Job begin() {
        if (active == null || paused) return null;
        active.phase = RUNNING;
        active.status = t(S.QUEUE_009);
        active.error = null;
        active.cancel = false;
        changed();
        return active;
    }

    /** Worker: the job stopped with outcome DONE, ERROR, CANCELLED or PAUSED. */
    public synchronized void finish(Job j, String outcome) {
        if (j != active) return;
        Job up = promoted;
        promoted = null;
        if (up != null && !waiting.contains(up)) up = null;   // cancelled meanwhile
        if (PAUSED.equals(outcome) && up != null) {
            // stopped to give way (promote): first in line now, it continues later from where it stopped
            j.phase = QUEUED;
            j.status = t(S.QUEUE_001);
            j.speed = 0;
            waiting.remove(up);
            waiting.add(0, j);
            active = up;
            changed();
            return;
        }
        if (up != null) { waiting.remove(up); waiting.add(0, up); }   // it finished before giving way: the chosen job is next
        if (PAUSED.equals(outcome)) {
            // pause() already set the flag; if the user pressed "continue" meanwhile, the job simply runs again.
            j.phase = PAUSED;
            j.status = t(S.UI_171);
            j.speed = 0;
            changed();
            return;
        }
        j.phase = outcome;
        j.speed = 0;
        j.finishedAt = System.currentTimeMillis();
        if (DONE.equals(outcome)) j.status = t(S.QUEUE_010);
        else if (CANCELLED.equals(outcome)) j.status = t(S.QUEUE_011);
        else j.status = t(S.QUEUE_012);
        toHistory(j);
        active = waiting.isEmpty() ? null : waiting.remove(0);
        changed();
    }

    /** Pauses the queue; the caller stops the running job. */
    public synchronized void pause() {
        paused = true;
        if (active != null && active.running()) active.status = t(S.UI_194);
        changed();
    }

    /** Lets the queue run again; true when there is something to start. */
    public synchronized boolean resume() {
        paused = false;
        if (active == null && !waiting.isEmpty()) active = waiting.remove(0);
        changed();
        return active != null;
    }

    public synchronized After cancel(Job j) {
        if (j == active) {
            if (j.running()) {
                j.cancel = true;
                j.status = t(S.QUEUE_013);
                changed();
                return After.STOP_WORKER;
            }
            j.phase = CANCELLED;
            j.status = t(S.QUEUE_011);
            j.finishedAt = System.currentTimeMillis();
            toHistory(j);
            active = waiting.isEmpty() ? null : waiting.remove(0);
            changed();
            return active != null && !paused ? After.START_WORKER : After.NOTHING;
        }
        if (waiting.remove(j)) changed();
        return After.NOTHING;
    }

    /** The waiting job that takes the running one's place once its worker has stopped it (promote). */
    private Job promoted;

    /** True while the active job is being stopped to give way to another (promote): its stop is no error. */
    public synchronized boolean givingWay(Job j) { return j == active && promoted != null; }

    /**
     * The first waiting job goes above the active one and starts; the active job becomes first in line and later
     * continues from where it stopped. STOP_WORKER: the caller stops the running download, and finish() swaps them.
     */
    public synchronized After promote(Job j) {
        if (!waiting.contains(j)) return After.NOTHING;
        if (active == null) {
            waiting.remove(j);
            active = j;
            changed();
            return paused ? After.NOTHING : After.START_WORKER;
        }
        if (active.running()) {
            promoted = j;
            active.status = t(S.QUEUE_GIVE_WAY);
            changed();
            return After.STOP_WORKER;
        }
        // not running (the queue is paused, or the worker has not taken it yet): swap at once
        Job was = active;
        waiting.remove(j);
        was.phase = QUEUED;
        was.status = t(S.QUEUE_001);
        was.speed = 0;
        waiting.add(0, was);
        active = j;
        changed();
        return paused ? After.NOTHING : After.START_WORKER;
    }

    /** Moves a waiting job up (delta < 0) or down. */
    public synchronized void move(Job j, int delta) {
        int i = waiting.indexOf(j);
        if (i < 0) return;
        int k = Math.max(0, Math.min(waiting.size() - 1, i + delta));
        if (k == i) return;
        waiting.remove(i);
        waiting.add(k, j);
        changed();
    }

    /** Puts a finished job back into the queue. Already downloaded parts are kept, so it continues where it stopped. */
    public synchronized Result retry(Job j) {
        Result r = add(j.copyDescriptor());
        if (r.ok) { history.remove(j); changed(); }
        return r;
    }

    public synchronized void removeFromHistory(Job j) { if (history.remove(j)) changed(); }

    public synchronized void clearHistory() { if (!history.isEmpty()) { history.clear(); changed(); } }

    /** Saves progress numbers now and then; structural changes are saved at once. */
    public synchronized void saveProgress() { save(); }

    private void toHistory(Job j) {
        history.add(0, j);
        while (history.size() > MAX_HISTORY) history.remove(history.size() - 1);
    }

    private void changed() {
        version++;
        save();
    }

    // ---------------------------------------------------------- persistence

    private void save() {
        if (store == null) return;
        StringBuilder b = new StringBuilder();
        b.append("{\"v\":1,\"paused\":").append(paused).append(",\"nextId\":").append(nextId).append(",\"active\":");
        if (active != null) write(b, active); else b.append("null");
        b.append(",\"waiting\":[");
        for (int i = 0; i < waiting.size(); i++) { if (i > 0) b.append(','); write(b, waiting.get(i)); }
        b.append("],\"history\":[");
        for (int i = 0; i < history.size(); i++) { if (i > 0) b.append(','); write(b, history.get(i)); }
        b.append("]}");
        try {
            Downloader.writeFile(store, b.toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            Log.w("Cannot save the download queue: " + e.getMessage());
        }
    }

    private void load() {
        if (store == null || !store.isFile()) return;
        try {
            Object root = Json.parse(new String(Downloader.readFile(store), StandardCharsets.UTF_8));
            @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) root;
            paused = Boolean.TRUE.equals(m.get("paused"));
            nextId = (int) num(m.get("nextId"), 1);
            Object a = m.get("active");
            if (a instanceof Map) {
                active = read(a);
                if (active.running() || QUEUED.equals(active.phase)) {
                    // The app was closed while it ran: wait for the user instead of starting on its own.
                    active.phase = PAUSED;
                    active.status = t(S.QUEUE_014);
                    paused = true;
                }
            }
            for (Object o : (List<?>) m.get("waiting")) waiting.add(read(o));
            for (Object o : (List<?>) m.get("history")) history.add(read(o));
            for (Job j : all()) nextId = Math.max(nextId, j.id + 1);
        } catch (Exception e) {
            Log.w("Download queue file unreadable, starting empty: " + e);
            active = null;
            waiting.clear();
            history.clear();
            paused = false;
        }
    }

    private List<Job> all() {
        List<Job> l = new ArrayList<>(waiting);
        l.addAll(history);
        if (active != null) l.add(active);
        return l;
    }

    private static void write(StringBuilder b, Job j) {
        b.append('{');
        kv(b, "id", j.id); kv(b, "kind", j.kind); kv(b, "name", j.name); kv(b, "appId", j.appId); kv(b, "language", j.language);
        b.append("\"depotIds\":[");
        for (int i = 0; i < j.depotIds.size(); i++) { if (i > 0) b.append(','); b.append(j.depotIds.get(i)); }
        b.append("],\"addDlc\":[");
        for (int i = 0; i < j.addDlc.size(); i++) { if (i > 0) b.append(','); b.append(j.addDlc.get(i)); }
        b.append("],\"workshopIds\":[");
        for (int i = 0; i < j.workshopIds.size(); i++) { if (i > 0) b.append(','); b.append(j.workshopIds.get(i)); }
        b.append("],");
        kv(b, "acf", j.acf == null ? null : Base64.getEncoder().encodeToString(j.acf));
        kv(b, "epicAppName", j.epicAppName); kv(b, "epicNamespace", j.epicNamespace); kv(b, "epicCatalogItemId", j.epicCatalogItemId);
        kv(b, "epicFolder", j.epicFolder); kv(b, "epicBuildVersion", j.epicBuildVersion); kv(b, "estimate", j.estimate);
        kv(b, "phase", j.phase); kv(b, "status", j.status); kv(b, "error", j.error); kv(b, "done", j.done); kv(b, "total", j.total);
        kv(b, "gameDir", j.gameDir); kv(b, "installDir", j.installDir); kv(b, "patchSummary", j.patchSummary);
        kv(b, "wifiBytes", j.wifiBytes); kv(b, "mobileBytes", j.mobileBytes);
        b.append("\"finishedAt\":").append(j.finishedAt).append('}');
    }

    private static Job read(Object o) {
        @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) o;
        Job j = new Job();
        j.id = (int) num(m.get("id"), 0);
        j.kind = str(m, "kind", "steam");
        j.name = str(m, "name", "");
        j.appId = (int) num(m.get("appId"), 0);
        j.language = str(m, "language", null);
        Object d = m.get("depotIds");
        if (d instanceof List) for (Object x : (List<?>) d) j.depotIds.add((int) num(x, 0));
        Object ad = m.get("addDlc");
        if (ad instanceof List) for (Object x : (List<?>) ad) j.addDlc.add((int) num(x, 0));
        Object wi = m.get("workshopIds");
        if (wi instanceof List) for (Object x : (List<?>) wi) j.workshopIds.add(num(x, 0));
        String acf = str(m, "acf", null);
        if (acf != null) j.acf = Base64.getDecoder().decode(acf);
        j.epicAppName = str(m, "epicAppName", null);
        j.epicNamespace = str(m, "epicNamespace", null);
        j.epicCatalogItemId = str(m, "epicCatalogItemId", null);
        j.epicFolder = str(m, "epicFolder", null);
        j.epicBuildVersion = str(m, "epicBuildVersion", null);
        j.estimate = num(m.get("estimate"), 0);
        j.phase = str(m, "phase", QUEUED);
        j.status = str(m, "status", "");
        j.error = str(m, "error", null);
        j.done = num(m.get("done"), 0);
        j.total = num(m.get("total"), 0);
        j.gameDir = str(m, "gameDir", null);
        j.installDir = str(m, "installDir", null);
        j.patchSummary = str(m, "patchSummary", null);
        j.finishedAt = num(m.get("finishedAt"), 0);
        j.wifiBytes = num(m.get("wifiBytes"), 0);
        j.mobileBytes = num(m.get("mobileBytes"), 0);
        return j;
    }

    private static long num(Object o, long def) { return o instanceof Number ? ((Number) o).longValue() : def; }

    private static String str(Map<String, Object> m, String k, String def) {
        Object o = m.get(k);
        return o instanceof String ? (String) o : def;
    }

    private static void kv(StringBuilder b, String k, long v) { b.append('"').append(k).append("\":").append(v).append(','); }

    private static void kv(StringBuilder b, String k, String v) {
        b.append('"').append(k).append("\":");
        if (v == null) b.append("null");
        else {
            b.append('"');
            for (int i = 0; i < v.length(); i++) {
                char c = v.charAt(i);
                if (c == '"' || c == '\\') b.append('\\').append(c);
                else if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
                else b.append(c);
            }
            b.append('"');
        }
        b.append(',');
    }

    /** Unmodifiable view for tests. */
    List<Job> allForTest() { return Collections.unmodifiableList(all()); }
}
