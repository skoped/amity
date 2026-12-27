package com.amity.app.core;

import android.content.Context;
import android.content.SharedPreferences;

/** User-selectable VM resources. A zero memory value means "auto". */
public final class VmSettings {
    private VmSettings() {}

    public static final int[][] RESOLUTIONS = {
            {720, 1280},   // portrait phone default
            {800, 1280},
            {800, 500},    // upstream default
            {1280, 720},   // landscape
    };

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("amity_vm", Context.MODE_PRIVATE);
    }

    public static int memoryPref(Context c) {
        return prefs(c).getInt("memory_mb", 0);
    }

    public static void setMemoryPref(Context c, int mb) {
        prefs(c).edit().putInt("memory_mb", mb).apply();
    }

    public static int resolutionIndex(Context c) {
        return Math.max(0, Math.min(RESOLUTIONS.length - 1, prefs(c).getInt("resolution", 0)));
    }

    public static void setResolutionIndex(Context c, int idx) {
        prefs(c).edit().putInt("resolution", idx).apply();
    }

    public static int autoMemoryMb(long totalRamMb) {
        if (totalRamMb >= 11000) return 4096;
        if (totalRamMb >= 7000) return 3072;
        if (totalRamMb >= 5400) return 2048;
        return 1536;
    }

    public static int memoryMb(Context c) {
        int pref = memoryPref(c);
        if (pref > 0) return pref;
        return autoMemoryMb(DeviceReport.totalRamMb(c));
    }

    public static int cpus() {
        return Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors()));
    }

    public static String memoryLabel(Context c) {
        int pref = memoryPref(c);
        return pref == 0 ? "Auto (" + autoMemoryMb(DeviceReport.totalRamMb(c)) + " MB)" : pref + " MB";
    }

    public static String resolutionLabel(Context c) {
        int[] r = RESOLUTIONS[resolutionIndex(c)];
        return r[0] + " x " + r[1];
    }
}
