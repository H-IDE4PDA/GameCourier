package com.h_ide4pda.gamecourier.app;

import static com.h_ide4pda.gamecourier.core.I18n.t;
import com.h_ide4pda.gamecourier.core.S;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Environment;
import android.os.IBinder;
import android.os.PowerManager;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.h_ide4pda.gamecourier.core.DownloadQueue;
import com.h_ide4pda.gamecourier.core.DownloadQueue.Job;
import com.h_ide4pda.gamecourier.core.Downloader;
import com.h_ide4pda.gamecourier.core.EpicApi;
import com.h_ide4pda.gamecourier.core.EpicDownloader;
import com.h_ide4pda.gamecourier.core.Library;
import com.h_ide4pda.gamecourier.core.Log;
import com.h_ide4pda.gamecourier.core.PatchTool;
import com.h_ide4pda.gamecourier.core.SteamPatch;

/** Foreground service that works through the download queue, one job at a time, with the screen off. */
public final class DownloadService extends Service {
    static final String CHANNEL = "downloads";
    static final int NOTIF_ID = 1;

    private static DownloadQueue queue;
    private static volatile Runnable stopper;
    private static volatile boolean workerAlive;
    private static final Object LOCK = new Object();
    private static boolean kick;
    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());

    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifi;
    private Thread worker;

    public static synchronized DownloadQueue queue(Context ctx) {
        if (queue == null) queue = new DownloadQueue(new File(ctx.getApplicationContext().getFilesDir(), "queue.json"));
        return queue;
    }

    public static File libraryRoot() {
        return new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "SteamLibrary");
    }

    public static File epicRoot() {
        return new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "EpicGames");
    }

    public static File updatesRoot() {
        return new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "SteamUpdates");
    }

    /** Folder in Download/SteamUpdates for a game's Workshop items. */
    public static String workshopFolderName(Library.AppDetails app) {
        return SteamPatch.sanitize(app.name) + t(S.WS_FOLDER_SUFFIX);
    }

    /** Creates Download/SteamUpdates with a short hint file, so the folder is there to copy appmanifest files into. */
    public static File ensureUpdatesFolder() {
        File root = updatesRoot();
        if (!root.isDirectory() && !root.mkdirs()) Log.w("Cannot create " + root);
        File hint = new File(root, PatchTool.folderHintName());
        // a hint left in another language (the phone's language changed) gives way to this one
        for (String n : PatchTool.allNames(S.FILE_HINT_NAME)) if (!n.equals(hint.getName())) new File(root, n).delete();
        if (root.isDirectory() && !hint.exists()) {
            try (java.io.FileOutputStream o = new java.io.FileOutputStream(hint)) {
                o.write(PatchTool.folderHint().replace("\n", "\r\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            } catch (IOException e) {
                Log.w("Cannot write " + hint + ": " + e.getMessage());
            }
        }
        return root;
    }

    // ------------------------------------------------------------ queue api

    /** Adds a job; starts the worker when the queue was idle. */
    public static DownloadQueue.Result enqueue(Context ctx, Job job) {
        DownloadQueue.Result r = queue(ctx).add(job);
        Log.i("Queue add " + job.key() + ": " + r.message);
        if (r.ok && r.startNow) startWorker(ctx);
        return r;
    }

    public static void pause(Context ctx) {
        queue(ctx).pause();
        Runnable st = stopper;
        if (st != null) st.run();
    }

    public static void resume(Context ctx) {
        if (queue(ctx).resume()) startWorker(ctx);
    }

    public static void cancel(Context ctx, Job j) {
        DownloadQueue.After a = queue(ctx).cancel(j);
        if (a == DownloadQueue.After.STOP_WORKER) {
            Runnable st = stopper;
            if (st != null) st.run();
        } else if (a == DownloadQueue.After.START_WORKER) {
            startWorker(ctx);
        }
    }

    /** The waiting job starts now; the running one pauses and becomes first in line (see DownloadQueue.promote). */
    public static void promote(Context ctx, Job j) {
        DownloadQueue.After a = queue(ctx).promote(j);
        if (a == DownloadQueue.After.STOP_WORKER) {
            Runnable st = stopper;
            if (st != null) st.run();
        } else if (a == DownloadQueue.After.START_WORKER) {
            startWorker(ctx);
        }
    }

    public static DownloadQueue.Result retry(Context ctx, Job j) {
        DownloadQueue.Result r = queue(ctx).retry(j);
        if (r.ok && r.startNow) startWorker(ctx);
        return r;
    }

    public static boolean workerRunning() { return workerAlive; }

    private static void startWorker(Context ctx) {
        ctx.startForegroundService(new Intent(ctx, DownloadService.class));
    }

    // ------------------------------------------------------------- service

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        com.h_ide4pda.gamecourier.core.I18n.setLanguage(java.util.Locale.getDefault().getLanguage());
        createChannel(this);
        startForeground(NOTIF_ID, notification("GameCourier", t(S.SVC_001), 0, 0, true));
        synchronized (LOCK) {
            if (workerAlive) { kick = true; return START_NOT_STICKY; }
        }
        DownloadQueue q = queue(this);
        if (q.active() == null || q.paused()) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY; }

        if (wake == null) {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GameCourier:download");
            wake.setReferenceCounted(false);
        }
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        if (wifi == null && wm != null) {
            wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "GameCourier:download");
            wifi.setReferenceCounted(false);
        }
        if (wifi != null) wifi.acquire();
        synchronized (LOCK) { workerAlive = true; kick = false; }
        worker = new Thread(this::runQueue, "download");
        worker.start();
        return START_NOT_STICKY;
    }

    private void runQueue() {
        DownloadQueue q = queue(this);
        System.setProperty("http.maxConnections", "16");
        try {
            while (true) {
                Job job = q.begin();
                if (job == null) {
                    synchronized (LOCK) {
                        if (kick) { kick = false; continue; }
                        workerAlive = false;
                    }
                    break;
                }
                applyCpuSetting();
                Log.i("Queue: starting " + job.key() + " (" + job.name + "), waiting " + q.waitingCount());
                String outcome = runJob(job);
                Log.i("Queue: " + job.key() + " -> " + outcome + (job.error != null ? " (" + job.error + ")" : ""));
                q.finish(job, outcome);
                if (!DownloadQueue.PAUSED.equals(outcome)) notifyFinished(job);
            }
        } catch (Throwable t) {
            Log.e("Queue worker crashed", t);
        } finally {
            synchronized (LOCK) { workerAlive = false; }
            stopper = null;
            // Cleanup on the main thread, where onStartCommand runs, so a job added right now is not lost.
            main.post(() -> {
                synchronized (LOCK) { if (workerAlive) return; }
                if (wake != null && wake.isHeld()) wake.release();
                if (wifi != null && wifi.isHeld()) wifi.release();
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
            });
        }
    }

    private volatile boolean netLost;

    /** Holds the CPU awake during downloads unless the user turned that off. */
    private void applyCpuSetting() {
        if (wake == null) return;
        if (AppSettings.keepCpuAwake(this)) wake.acquire(12 * 60 * 60 * 1000L);
        else if (wake.isHeld()) wake.release();
    }

    /**
     * Runs one job; returns DONE, ERROR, CANCELLED or PAUSED. Waits for a network the user allows, binds the
     * app to it, and when the network changes mid-download stops, waits again and continues from where it was.
     */
    private String runJob(final Job job) {
        final DownloadQueue q = queue(this);
        final NetworkGate gate = new NetworkGate(this);
        try {
            while (true) {
                android.net.Network net = null;
                String lastWhy = null;
                while (net == null) {
                    if (job.cancel) return DownloadQueue.CANCELLED;
                    if (q.paused() || q.givingWay(job)) return DownloadQueue.PAUSED;
                    String why = gate.reason();
                    if (why == null) net = gate.allowed();
                    if (net != null) break;
                    if (why == null) why = t(S.SVC_002);
                    TrafficMeter.tick(this, TrafficMeter.typeOf(this, null), job);
                    if (!why.equals(lastWhy)) {
                        lastWhy = why;
                        job.status = why;
                        job.speed = 0;
                        Log.i("Waiting for network (" + NetworkGate.mode(this) + "): " + why + " / " + gate.describe());
                        notifyProgress(job.name, why, 0, 0, false);
                    }
                    try { Thread.sleep(2000); } catch (InterruptedException e) { return DownloadQueue.PAUSED; }
                }
                Log.i("Downloading over " + gate.describe());
                gate.bind(net);
                // The Steam connection may sit on another network (opened by the library screen); open a new one here.
                if (!"epic".equals(job.kind)) SteamSession.get(this).dropConnection();
                netLost = false;
                final android.net.Network bound = net;
                final String netType = TrafficMeter.typeOf(this, bound);
                TrafficMeter.tick(this, netType, null);
                TrafficMeter.workerTicking = true;
                Thread watch = new Thread(() -> {
                    boolean cpu = AppSettings.keepCpuAwake(this);
                    while (true) {
                        try { Thread.sleep(1000); } catch (InterruptedException e) { return; }
                        TrafficMeter.tick(this, netType, job);
                        if (cpu != AppSettings.keepCpuAwake(this)) { cpu = !cpu; applyCpuSetting(); }
                        if (netLost || !gate.stillOk(bound)) {
                            if (!netLost) Log.w("Network changed during download: " + gate.describe());
                            netLost = true;
                            Runnable st = stopper;
                            if (st != null) st.run();
                        }
                    }
                }, "net-watch");
                watch.start();
                String r;
                try {
                    r = runOnce(job);
                } finally {
                    watch.interrupt();
                    TrafficMeter.tick(this, netType, job);
                    TrafficMeter.workerTicking = false;
                    TrafficMeter.flush(this);
                    gate.bind(null);
                }
                if (job.cancel) return DownloadQueue.CANCELLED;
                if (DownloadQueue.PAUSED.equals(r) && (q.paused() || q.givingWay(job))) return DownloadQueue.PAUSED;
                if (netLost || (DownloadQueue.ERROR.equals(r) && gate.reason() != null)) {
                    Log.i("Network gone or not allowed any more; " + job.key() + " waits and continues (" + r + ", " + job.error + ")");
                    job.error = null;
                    continue;
                }
                return r;
            }
        } finally {
            netLost = false;
            stopper = null;
        }
    }

    private String runOnce(final Job job) {
        final DownloadQueue q = queue(this);
        final long[] last = {0, 0, 0};
        job.prepTotal = 0;
        Downloader.Listener listener = new Downloader.Listener() {
            @Override public void onStatus(String st) {
                job.prepTotal = 0;
                job.status = st;
                Log.i("Status: " + st);
            }
            @Override public void onPrepare(int done, int total) {
                job.prepDone = done; job.prepTotal = total;
                long now = System.currentTimeMillis();
                if (now - last[2] > 2000) {
                    last[2] = now;
                    notifyProgress(job.name, MainActivity.prepareText(job), total > 0 ? (int) (done * 100L / total) : 0, 100, false);
                }
            }
            @Override public void onProgress(long done, long total, long bps, int dc, int tc) {
                job.done = done; job.total = total; job.speed = bps; job.doneChunks = dc; job.totalChunks = tc;
                long now = System.currentTimeMillis();
                if (now - last[0] > 2000) {
                    last[0] = now;
                    int pct = total > 0 ? (int) (done * 100 / total) : 0;
                    int w = q.waitingCount();
                    String text = String.format(Locale.US, t(S.SVC_003), pct, MainActivity.size(bps)) + (w > 0 ? t(S.SVC_004) + w : "");
                    notifyProgress(job.name, text, pct, 100, false);
                }
                if (now - last[1] > 30000) { last[1] = now; q.saveProgress(); }
            }
        };
        try {
            notifyProgress(job.name, t(S.SVC_001), 0, 0, true);
            boolean stopped;
            if ("epic".equals(job.kind)) {
                job.status = t(S.UI_044);
                EpicApi api = EpicSession.get(this).api();
                File root = epicRoot();
                if (!root.isDirectory() && !root.mkdirs()) throw new IOException(t(S.SVC_005) + root);
                EpicDownloader d = new EpicDownloader(api, job.epicGame(), root, listener);
                job.gameDir = d.gameDir().getPath();
                stopper = d::stop;
                if (job.cancel || q.paused() || netLost || q.givingWay(job)) d.stop();
                d.run();
                stopped = d.isStopped();
            } else {
                SteamSession s = SteamSession.get(this);
                job.status = t(S.SVC_006);
                s.ensureLoggedOn();
                job.status = t(S.SVC_007);
                Library.AppDetails app = s.details(job.appId);
                job.installDir = app.installDir;
                Downloader d;
                int workshopItems = 0;
                if ("steam-patch".equals(job.kind)) {
                    SteamPatch.Installed from = SteamPatch.parseAcf(job.acf);
                    List<Library.Depot> targets = SteamPatch.targets(app, from, new java.util.HashSet<>(job.addDlc));
                    if (!from.betaKey.isEmpty() && !from.betaKey.equalsIgnoreCase("public"))
                        throw new IOException(t(S.UI_154) + from.betaKey + t(S.SVC_008));
                    if (targets.isEmpty()) throw new IOException(t(S.SVC_009));
                    if (SteamPatch.upToDate(app, from, targets) && SteamPatch.languageFix(app, from) == null) {
                        job.patchSummary = t(S.SVC_010) + app.buildId + t(S.SVC_011);
                        job.gameDir = null;
                        return DownloadQueue.DONE;
                    }
                    File root = ensureUpdatesFolder();
                    if (!root.isDirectory()) throw new IOException(t(S.SVC_005) + root);
                    d = new Downloader(s.cm(), app, targets, from.language, root, listener);
                    d.setPatchFrom(from);
                    job.gameDir = d.patchDir().getPath();
                } else if ("steam-workshop".equals(job.kind)) {
                    List<com.h_ide4pda.gamecourier.core.Workshop.Item> items = new ArrayList<>();
                    for (com.h_ide4pda.gamecourier.core.Workshop.Item it : com.h_ide4pda.gamecourier.core.Workshop.details(s.cm(), job.workshopIds)) {
                        if (it.appId != 0 && it.appId != app.appId) { Log.w("Workshop item " + it.id + " is for app " + it.appId + ", skipped"); continue; }
                        if (!it.downloadable()) { Log.w("Workshop item " + it.id + " cannot be downloaded: result " + it.result + ", manifest " + it.manifest + ", banned " + it.banned); continue; }
                        items.add(it);
                    }
                    if (items.isEmpty()) throw new IOException(t(S.WS_NOTHING));
                    File root = ensureUpdatesFolder();
                    if (!root.isDirectory()) throw new IOException(t(S.SVC_005) + root);
                    workshopItems = items.size();
                    d = new Downloader(s.cm(), app, new ArrayList<Library.Depot>(), job.language, root, listener);
                    File dir = new File(root, workshopFolderName(app));
                    d.setWorkshop(items, dir);
                    job.gameDir = dir.getPath();
                } else {
                    List<Library.Depot> depots = new ArrayList<>();
                    for (int id : job.depotIds) {
                        for (Library.Depot dp : app.depots) if (dp.depotId == id) depots.add(dp);
                    }
                    if (depots.isEmpty()) throw new IOException(t(S.SVC_012));
                    File root = libraryRoot();
                    if (!root.isDirectory() && !root.mkdirs()) throw new IOException(t(S.SVC_005) + root);
                    d = new Downloader(s.cm(), app, depots, job.language, root, listener);
                    job.gameDir = d.gameDir().getPath();
                }
                stopper = d::stop;
                if (job.cancel || q.paused() || netLost || q.givingWay(job)) d.stop();
                d.run();
                stopped = d.isStopped();
                if ("steam-workshop".equals(job.kind) && !d.isStopped())
                    job.patchSummary = com.h_ide4pda.gamecourier.core.I18n.f(S.SVC_WS_DONE, workshopItems, MainActivity.size(d.workshopBytes()));
                SteamPatch.Plan plan = d.lastPlan();
                if (plan != null) {
                    job.patchSummary = t(S.SVC_013) + plan.changedFiles + " (" + MainActivity.size(plan.changedBytes) + ")"
                            + t(S.SVC_014) + plan.deletedFiles + t(S.SVC_015) + MainActivity.size(plan.dataSize)
                            + t(S.SVC_016) + plan.reusedChunks
                            + (plan.languageTo != null ? com.h_ide4pda.gamecourier.core.I18n.f(S.SVC_LANG_FIX, plan.languageFrom, plan.languageTo) : "")
                            + (!job.addDlc.isEmpty() ? com.h_ide4pda.gamecourier.core.I18n.f(S.SVC_DLC_ADDED, job.addDlc.size()) : "");
                }
            }
            if (stopped) return job.cancel ? DownloadQueue.CANCELLED : DownloadQueue.PAUSED;
            return DownloadQueue.DONE;
        } catch (Throwable t) {
            if (job.cancel) return DownloadQueue.CANCELLED;
            if (q.paused() || netLost || q.givingWay(job)) return DownloadQueue.PAUSED;
            Log.e("Download failed: " + job.key(), t);
            job.error = t instanceof OutOfMemoryError ? com.h_ide4pda.gamecourier.core.I18n.t(S.SVC_OUT_OF_MEMORY)
                    : t.getMessage() != null ? t.getMessage() : t.toString();
            return DownloadQueue.ERROR;
        } finally {
            stopper = null;
        }
    }

    // -------------------------------------------------------- notifications

    private void notifyProgress(String title, String text, int progress, int max, boolean indeterminate) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.notify(NOTIF_ID, notification(title, text, progress, max, indeterminate));
    }

    private void notifyFinished(Job j) {
        String title = DownloadQueue.DONE.equals(j.phase) ? t(S.SVC_017) : DownloadQueue.CANCELLED.equals(j.phase) ? t(S.SVC_018) : t(S.SVC_019);
        String text = j.name + (j.error != null ? ": " + j.error : "");
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.notify(1000 + j.id, new Notification.Builder(this, CHANNEL)
                .setSmallIcon(DownloadQueue.DONE.equals(j.phase) ? android.R.drawable.stat_sys_download_done : android.R.drawable.stat_notify_error)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(openApp())
                .build());
    }

    static void createChannel(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, t(S.UI_167), NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
        }
    }

    private PendingIntent openApp() {
        Intent i = new Intent(this, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification notification(String title, String text, int progress, int max, boolean indeterminate) {
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(title)
                .setContentText(text)
                .setProgress(max, progress, indeterminate)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openApp())
                .build();
    }

    @Override
    public void onDestroy() {
        // Stopping the service (for example by the system) pauses the queue; the user continues it later.
        if (workerAlive) {
            queue(this).pause();
            Runnable st = stopper;
            if (st != null) st.run();
        }
        if (wake != null && wake.isHeld()) wake.release();
        if (wifi != null && wifi.isHeld()) wifi.release();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
