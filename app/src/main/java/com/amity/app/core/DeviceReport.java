package com.amity.app.core;

import android.app.ActivityManager;
import android.content.Context;
import android.content.res.Resources;
import android.os.Build;
import android.os.StatFs;
import android.provider.Settings;
import android.system.Os;
import android.system.OsConstants;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Snapshot of the things that decide whether Amity can run and how it should configure QEMU. */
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
    public final boolean kvmAccessible;
    /** null = not exposed, 0 = phantom-process killing disabled, 1 = enabled. */
    public final Integer phantomKill;
    public final boolean installed;

    private DeviceReport(String primaryAbi, boolean arm64, int sdk, String androidRelease,
                         long totalRamMb, long availRamMb, long freeStorageBytes, int cores,
                         int pageSizeKb, boolean kvmAccessible, Integer phantomKill, boolean installed) {
        this.primaryAbi = primaryAbi;
        this.arm64 = arm64;
        this.sdk = sdk;
        this.androidRelease = androidRelease;
        this.totalRamMb = totalRamMb;
        this.availRamMb = availRamMb;
        this.freeStorageBytes = freeStorageBytes;
        this.cores = cores;
        this.pageSizeKb = pageSizeKb;
        this.kvmAccessible = kvmAccessible;
        this.phantomKill = phantomKill;
        this.installed = installed;
    }

    public static long totalRamMb(Context c) {
        ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        if (am != null) am.getMemoryInfo(mi);
        return mi.totalMem / (1024L * 1024L);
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

        File kvm = new File("/dev/kvm");
        boolean kvmOk = kvm.exists() && kvm.canRead() && kvm.canWrite();

        Integer phantom = null;
        try {
            String v = Settings.Global.getString(c.getContentResolver(),
                    "settings_enable_monitor_phantom_procs");
            if ("0".equals(v) || "false".equalsIgnoreCase(v)) phantom = 0;
            else if ("1".equals(v) || "true".equalsIgnoreCase(v)) phantom = 1;
        } catch (Throwable ignored) {
        }

        return new DeviceReport(primary, arm64, Build.VERSION.SDK_INT, Build.VERSION.RELEASE,
                mi.totalMem / (1024L * 1024L), mi.availMem / (1024L * 1024L), free,
                Runtime.getRuntime().availableProcessors(), pageKb, kvmOk, phantom,
                ImageStore.isInstalled(c));
    }

    /** Hard problems that stop setup or boot, in user-facing language. */
    public List<String> blockers() {
        List<String> out = new ArrayList<>();
        if (!arm64) {
            out.add("This build needs an arm64-v8a phone. Detected primary ABI: " + primaryAbi + ".");
        }
        if (sdk < 28) {
            out.add("Android 9 (API 28) or newer is required.");
        }
        if (!installed && freeStorageBytes < AmityConfig.MIN_FREE_BYTES) {
            out.add("At least 6 GB of free storage is needed to download and unpack OpenHarmony.");
        }
        return out;
    }

    /** Non-fatal conditions worth showing before a slow first boot. */
    public List<String> warnings() {
        List<String> out = new ArrayList<>();
        if (totalRamMb < 5600) {
            out.add("Less than 6 GB RAM: the VM may be killed or run very slowly.");
        }
        if (phantomKill != null && phantomKill == 1) {
            out.add("Android's phantom-process killer is enabled and may stop QEMU. "
                    + "Disable 'Stop restricting child processes' in Developer options.");
        }
        out.add("QEMU runs with TCG software emulation only (no KVM/HVF acceleration), "
                + "so boot and the guest desktop will be slow.");
        if (pageSizeKb > 4) {
            out.add(pageSizeKb + " KB page size detected. If QEMU fails to start, report your device in Issues.");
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

    public String phantomLabel() {
        if (phantomKill == null) return "Not exposed by this ROM";
        return phantomKill == 0 ? "Disabled (good)" : "Enabled (may kill QEMU)";
    }
}
