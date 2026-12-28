package com.amity.app.core;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;
import android.os.StatFs;
import android.system.Os;
import android.system.OsConstants;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Snapshot of the things that decide whether Amity can install and run Arch Linux ARM. */
public final class DeviceReport {
    public final String primaryAbi;
    public final boolean arm64;
    public final int sdk;
    public final String androidRelease;
    public final long totalRamMb;
    public final long availRamMb;
    public final long freeStorageBytes;
    public final int cores;
    public final int pageSizeKb;
    public final boolean installed;

    private DeviceReport(String primaryAbi, boolean arm64, int sdk, String androidRelease,
                         long totalRamMb, long availRamMb, long freeStorageBytes, int cores,
                         int pageSizeKb, boolean installed) {
        this.primaryAbi = primaryAbi;
        this.arm64 = arm64;
        this.sdk = sdk;
        this.androidRelease = androidRelease;
        this.totalRamMb = totalRamMb;
        this.availRamMb = availRamMb;
        this.freeStorageBytes = freeStorageBytes;
        this.cores = cores;
        this.pageSizeKb = pageSizeKb;
        this.installed = installed;
    }

    public static DeviceReport collect(Context c) {
        String[] abis = Build.SUPPORTED_ABIS;
        String primary = abis != null && abis.length > 0 ? abis[0] : "unknown";
        boolean arm64 = Arrays.asList(abis == null ? new String[0] : abis).contains("arm64-v8a");

        ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        if (am != null) am.getMemoryInfo(mi);

        StatFs fs = new StatFs(c.getFilesDir().getAbsolutePath());
        long free = fs.getAvailableBytes();

        int pageKb = 4;
        try {
            pageKb = (int) (Os.sysconf(OsConstants._SC_PAGESIZE) / 1024L);
        } catch (Throwable ignored) {
        }

        return new DeviceReport(primary, arm64, Build.VERSION.SDK_INT, Build.VERSION.RELEASE,
                mi.totalMem / (1024L * 1024L), mi.availMem / (1024L * 1024L), free,
                Runtime.getRuntime().availableProcessors(), pageKb,
                new ArchRootfs(c.getFilesDir()).isInstalled());
    }

    /** Hard problems that stop setup, in user-facing language. */
    public List<String> blockers() {
        List<String> out = new ArrayList<>();
        if (!arm64) {
            out.add("This build needs an arm64-v8a phone. Detected primary ABI: " + primaryAbi + ".");
        }
        if (sdk < 28) {
            out.add("Android 9 (API 28) or newer is required.");
        }
        if (!installed && freeStorageBytes < AmityConfig.MIN_FREE_BYTES) {
            out.add("At least 6 GB of free storage is needed to download and unpack Arch Linux ARM.");
        }
        return out;
    }

    /** Non-fatal conditions worth showing before an install. */
    public List<String> warnings() {
        List<String> out = new ArrayList<>();
        if (pageSizeKb > 4) {
            out.add(pageSizeKb + " KB page size detected. Arch Linux ARM binaries are built for 4 KB "
                    + "pages; programs may fail to start on this device. Please report it in Issues.");
        }
        return out;
    }

    public String storageLabel() {
        return String.format(Locale.US, "%.1f GB free", freeStorageBytes / (1024.0 * 1024.0 * 1024.0));
    }

    public String ramLabel() {
        return String.format(Locale.US, "%.1f GB total, %.1f GB available",
                totalRamMb / 1024.0, availRamMb / 1024.0);
    }
}
