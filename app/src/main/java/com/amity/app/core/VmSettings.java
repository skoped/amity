package com.amity.app.core;

import android.content.Context;
import android.content.SharedPreferences;

/** User-selectable VM resources. A zero memory or CPU value means "auto". */
public final class VmSettings {
    private VmSettings() {}

    public static final int[][] RESOLUTIONS = {
            {720, 1280},   // portrait phone default
            {800, 1280},
            {800, 500},    // upstream default
            {1280, 720},   // landscape
            {540, 960},    // fewest pixels: lightest for the guest's software renderer
    };

    /** vCPU choices offered in the UI. 0 = auto (the value used before this setting existed). */
    public static final int[] CPU_CHOICES = {0, 2, 4, 6, 8};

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

    /** Auto vCPU count for a host with the given number of cores: the old fixed rule. */
    public static int autoCpus(int cores) {
        return Math.max(2, Math.min(4, cores));
    }

    /** Explicit vCPU preference: 0 means auto. Values are clamped to what the phone can run. */
    public static int cpusPref(Context c) {
        int pref = prefs(c).getInt("cpus", 0);
        if (pref == 0) return 0;
        return Math.max(2, Math.min(8, pref));
    }

    public static void setCpusPref(Context c, int cpus) {
        prefs(c).edit().putInt("cpus", cpus).apply();
    }

    public static int cpus(Context c) {
        int pref = cpusPref(c);
        int cores = Runtime.getRuntime().availableProcessors();
        if (pref > 0) return Math.min(pref, Math.max(2, cores));
        return autoCpus(cores);
    }

    public static String cpusLabel(Context c) {
        int pref = cpusPref(c);
        return pref == 0 ? "Auto (" + autoCpus(Runtime.getRuntime().availableProcessors()) + ")" : pref + "";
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
