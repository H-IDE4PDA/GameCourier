package com.h_ide4pda.gamecourier.app;

import android.content.Context;
import android.content.SharedPreferences;

/** User settings for downloads: conditions, CPU and screen. The network mode lives in NetworkGate. */
final class AppSettings {
    private AppSettings() { }

    static final String ONLY_CHARGING = "onlyCharging", LOW_BATTERY = "lowBattery", LOW_BATTERY_LEVEL = "lowBatteryLevel",
            OVERHEAT = "overheat", KEEP_CPU = "keepCpuAwake", KEEP_SCREEN = "keepScreenOn";

    /** Battery temperature that pauses downloads, and the one at which they continue. */
    static final float HOT_C = 43f, COOL_C = 39f;

    private static SharedPreferences p(Context c) {
        return c.getApplicationContext().getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    static boolean onlyCharging(Context c) { return p(c).getBoolean(ONLY_CHARGING, false); }
    static boolean lowBattery(Context c) { return p(c).getBoolean(LOW_BATTERY, true); }
    static int lowBatteryLevel(Context c) { return p(c).getInt(LOW_BATTERY_LEVEL, 20); }
    static boolean overheat(Context c) { return p(c).getBoolean(OVERHEAT, true); }
    static boolean keepCpuAwake(Context c) { return p(c).getBoolean(KEEP_CPU, true); }
    static boolean keepScreenOn(Context c) { return p(c).getBoolean(KEEP_SCREEN, false); }

    static void set(Context c, String key, boolean v) { p(c).edit().putBoolean(key, v).apply(); }
    static void setInt(Context c, String key, int v) { p(c).edit().putInt(key, v).apply(); }
}
