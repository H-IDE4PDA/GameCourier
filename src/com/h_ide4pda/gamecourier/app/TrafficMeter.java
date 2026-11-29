package com.h_ide4pda.gamecourier.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.TrafficStats;
import android.os.Process;

import com.h_ide4pda.gamecourier.core.DownloadQueue;

/**
 * Counts the app's own traffic (all of it: downloads, library, logins) per network type, from the system's
 * per-app byte counters. The download worker ticks every second with the network it is bound to; the screen
 * ticks while it is open and nothing downloads.
 */
final class TrafficMeter {
    private TrafficMeter() { }

    static final String WIFI = "wifi", MOBILE = "mobile", OTHER = "other";

    private static long last = -1;
    private static long wifi = -1, mobile, other, since;
    private static long lastSave;
    static volatile boolean workerTicking;

    private static SharedPreferences p(Context c) {
        return c.getApplicationContext().getSharedPreferences("traffic", Context.MODE_PRIVATE);
    }

    private static void load(Context c) {
        if (wifi >= 0) return;
        SharedPreferences s = p(c);
        wifi = s.getLong("wifi", 0);
        mobile = s.getLong("mobile", 0);
        other = s.getLong("other", 0);
        since = s.getLong("since", 0);
        if (since == 0) { since = System.currentTimeMillis(); save(c); }
    }

    private static void save(Context c) {
        p(c).edit().putLong("wifi", wifi).putLong("mobile", mobile).putLong("other", other).putLong("since", since).apply();
        lastSave = System.currentTimeMillis();
    }

    static boolean supported() {
        return TrafficStats.getUidRxBytes(Process.myUid()) != TrafficStats.UNSUPPORTED;
    }

    /** Adds the bytes moved since the last tick to {@code type}, and to the job when one is given. */
    static synchronized void tick(Context c, String type, DownloadQueue.Job job) {
        load(c);
        long rx = TrafficStats.getUidRxBytes(Process.myUid()), tx = TrafficStats.getUidTxBytes(Process.myUid());
        if (rx < 0 || tx < 0) return;
        long total = rx + tx;
        if (last < 0 || total < last) { last = total; return; }
        long d = total - last;
        last = total;
        if (d > 0) {
            if (WIFI.equals(type)) wifi += d;
            else if (MOBILE.equals(type)) mobile += d;
            else other += d;
            if (job != null) {
                if (WIFI.equals(type)) job.wifiBytes += d;
                else if (MOBILE.equals(type)) job.mobileBytes += d;
            }
        }
        if (System.currentTimeMillis() - lastSave > 10_000) save(c);
    }

    static synchronized void flush(Context c) { load(c); save(c); }

    /** {wifi, mobile, other, since}. */
    static synchronized long[] totals(Context c) {
        load(c);
        return new long[]{wifi, mobile, other, since};
    }

    static synchronized void reset(Context c) {
        load(c);
        wifi = mobile = other = 0;
        since = System.currentTimeMillis();
        save(c);
    }

    static String typeOf(Context c, Network n) {
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        if (n == null) n = cm.getActiveNetwork();
        NetworkCapabilities caps = n != null ? cm.getNetworkCapabilities(n) : null;
        if (caps == null) return OTHER;
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return WIFI;
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return MOBILE;
        return OTHER;
    }
}
