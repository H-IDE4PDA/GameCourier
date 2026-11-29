package com.h_ide4pda.gamecourier.app;

import static com.h_ide4pda.gamecourier.core.I18n.t;
import com.h_ide4pda.gamecourier.core.S;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.BatteryManager;
import android.os.PowerManager;

import java.util.Locale;

/**
 * Which network downloads may use: only Wi-Fi, only mobile data, or any.
 * The worker waits until the phone's current network is allowed, binds the app to that network for the
 * download (so traffic never silently moves to mobile data), and stops as soon as the network changes.
 */
final class NetworkGate {
    static final String WIFI = "wifi", MOBILE = "mobile", ANY = "any";
    private static final String PREFS = "network";

    private final ConnectivityManager cm;
    private final Context ctx;
    private Network unvalidatedSince;
    private long unvalidatedAt;
    private boolean lowHeld, hotHeld;

    NetworkGate(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        cm = this.ctx.getSystemService(ConnectivityManager.class);
    }

    static String mode(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("mode", WIFI);
    }

    static void setMode(Context c, String mode) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("mode", mode).apply();
    }

    static String label(String mode) {
        return MOBILE.equals(mode) ? t(S.NET_001) : ANY.equals(mode) ? t(S.NET_002) : t(S.NET_003);
    }

    /** The current network when downloads may use it now. */
    Network allowed() { return reason() == null ? cm.getActiveNetwork() : null; }

    /** Battery and temperature right now: {percent or -1, plugged 0/1, tenths of °C or Integer.MIN_VALUE}. */
    static int[] battery(Context c) {
        Intent b = c.getApplicationContext().registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (b == null) return new int[]{-1, 0, Integer.MIN_VALUE};
        int level = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        int pct = level >= 0 && scale > 0 ? level * 100 / scale : -1;
        return new int[]{pct, b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0 ? 1 : 0, b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE)};
    }

    /** Charging, battery level and overheating, as the user set them; null when downloads may run. */
    String conditions() {
        int[] b = battery(ctx);
        int pct = b[0];
        boolean plugged = b[1] == 1;
        if (AppSettings.onlyCharging(ctx) && !plugged) {
            return t(S.NET_004);
        }
        if (AppSettings.lowBattery(ctx) && !plugged && pct >= 0) {
            int lim = AppSettings.lowBatteryLevel(ctx);
            if (lowHeld ? pct < lim + 5 : pct <= lim) {
                lowHeld = true;
                return t(S.NET_005) + pct + t(S.NET_006) + lim + t(S.NET_007);
            }
        }
        lowHeld = false;
        if (AppSettings.overheat(ctx)) {
            float t = b[2] == Integer.MIN_VALUE ? Float.NaN : b[2] / 10f;
            int thermal = PowerManager.THERMAL_STATUS_NONE;
            try { thermal = ctx.getSystemService(PowerManager.class).getCurrentThermalStatus(); } catch (Exception ignored) { }
            boolean hot = hotHeld
                    ? (!Float.isNaN(t) && t > AppSettings.COOL_C) || thermal >= PowerManager.THERMAL_STATUS_MODERATE
                    : (!Float.isNaN(t) && t >= AppSettings.HOT_C) || thermal >= PowerManager.THERMAL_STATUS_SEVERE;
            if (hot) {
                hotHeld = true;
                return t(S.NET_008) + (Float.isNaN(t) ? "" : String.format(Locale.US, t(S.NET_009), t))
                        + t(S.NET_010) + (int) AppSettings.COOL_C + " °C.";
            }
        }
        hotHeld = false;
        return null;
    }

    /** Why downloads have to wait right now, or null when they may run on the current network. */
    String reason() {
        String cond = conditions();
        if (cond != null) return cond;
        String mode = mode(ctx);
        Network n = cm.getActiveNetwork();
        NetworkCapabilities c = n != null ? cm.getNetworkCapabilities(n) : null;
        if (c == null || !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            return WIFI.equals(mode) ? t(S.NET_011) : MOBILE.equals(mode) ? t(S.NET_012) : t(S.SVC_002);
        }
        boolean wifi = c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET);
        boolean cell = c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR);
        if (WIFI.equals(mode) && !wifi) {
            return t(S.NET_013) + (cell ? t(S.NET_014) : t(S.NET_015)) + t(S.NET_016);
        }
        if (MOBILE.equals(mode) && !cell) {
            return t(S.NET_017);
        }
        if (c.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)) {
            return t(S.NET_018);
        }
        if (!c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
            // Android has not confirmed internet on this network yet. Some VPNs never get that mark, so after
            // a short wait the network is tried anyway.
            long now = System.currentTimeMillis();
            if (!n.equals(unvalidatedSince)) { unvalidatedSince = n; unvalidatedAt = now; }
            if (now - unvalidatedAt < 20_000) return t(S.NET_019);
        }
        return null;
    }

    /** Sends all of the app's new connections through this network (null: the system's choice). */
    void bind(Network n) {
        try {
            cm.bindProcessToNetwork(n);
        } catch (Exception e) {
            com.h_ide4pda.gamecourier.core.Log.w("bindProcessToNetwork: " + e);
        }
    }

    /** True while {@code bound} is still the phone's network and still allowed. */
    boolean stillOk(Network bound) {
        Network n = cm.getActiveNetwork();
        return bound != null && bound.equals(n) && reason() == null;
    }

    String describe() {
        Network n = cm.getActiveNetwork();
        NetworkCapabilities c = n != null ? cm.getNetworkCapabilities(n) : null;
        return n == null ? "none" : n + " " + c;
    }
}
