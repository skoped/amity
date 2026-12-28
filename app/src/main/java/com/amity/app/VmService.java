package com.amity.app;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import com.amity.app.core.AmityConfig;
import com.amity.app.core.DeviceReport;
import com.amity.app.core.EngineAssets;
import com.amity.app.core.ImageStore;
import com.amity.app.core.QemuCommand;
import com.amity.app.core.Vm;
import com.amity.app.core.VmSettings;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Foreground specialUse service that owns the bundled QEMU process.
 * QEMU is a real Linux arm64 binary executed from nativeLibraryDir; it emulates
 * the OpenHarmony guest CPU with TCG and exposes its framebuffer over VNC.
 */
public class VmService extends Service {

    public static final String ACTION_START = "com.amity.app.action.VM_START";
    public static final String ACTION_STOP = "com.amity.app.action.VM_STOP";

    private static final String CHANNEL_ID = "amity_vm";
    private static final int NOTIFICATION_ID = 1002;

    private final Handler main = new Handler(Looper.getMainLooper());
    private NotificationManager notifications;
    private PowerManager.WakeLock wakeLock;

    private volatile Process process;
    private volatile Thread worker;
    private volatile boolean stopRequested;

    @Override
    public void onCreate() {
        super.onCreate();
        notifications = getSystemService(NotificationManager.class);
        if (notifications != null && notifications.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                    "OpenHarmony virtual machine", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Shows while the OpenHarmony VM is starting or running");
            ch.setShowBadge(false);
            notifications.createNotificationChannel(ch);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            requestStop();
            return START_NOT_STICKY;
        }
        if (!ACTION_START.equals(action)) {
            return START_NOT_STICKY;
        }

        // startForegroundService() gives us five seconds to post a notification,
        // regardless of whether the preflight checks below succeed.
        startForegroundCompat(buildNotification("Starting OpenHarmony…",
                "Preparing the QEMU virtual machine", true));

        Thread existing = worker;
        if (existing != null && existing.isAlive()) {
            if (!stopRequested) {
                notify("OpenHarmony is running", "Tap to open the display", true);
            }
            return START_NOT_STICKY;
        }

        stopRequested = false;
        acquireWakeLock();
        Thread t = new Thread(this::runQemu, "amity-qemu");
        worker = t;
        t.start();
        return START_NOT_STICKY;
    }

    private void startForegroundCompat(Notification n) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, n);
        }
    }

    @SuppressLint("WakelockTimeout")
    private void acquireWakeLock() {
        if (wakeLock == null) {
            PowerManager pm = getSystemService(PowerManager.class);
            if (pm == null) return;
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Amity:QEMU");
            wakeLock.setReferenceCounted(false);
        }
        if (!wakeLock.isHeld()) wakeLock.acquire();
    }

    private void releaseWakeLock() {
        PowerManager.WakeLock w = wakeLock;
        if (w != null && w.isHeld()) {
            try {
                w.release();
            } catch (RuntimeException ignored) {
            }
        }
    }

    private Notification buildNotification(String title, String text, boolean withStop) {
        Intent open = new Intent(this, VmActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent content = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(content)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setVisibility(Notification.VISIBILITY_PUBLIC);
        if (withStop) {
            Intent stop = new Intent(this, VmService.class).setAction(ACTION_STOP);
            PendingIntent stopPi = PendingIntent.getService(this, 1, stop,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Icon icon = Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel);
            b.addAction(new Notification.Action.Builder(icon, "Stop", stopPi).build());
        }
        return b.build();
    }

    private void notify(String title, String text, boolean withStop) {
        if (notifications != null) {
            notifications.notify(NOTIFICATION_ID, buildNotification(title, text, withStop));
        }
    }

    private void requestStop() {
        stopRequested = true;
        Process p = process;
        Thread t = worker;
        if (p == null) {
            if (t == null || !t.isAlive()) {
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
            } else {
                notify("Stopping OpenHarmony…", "Cancelling VM start", true);
            }
            return;
        }
        notify("Stopping OpenHarmony…", "Shutting down QEMU", true);
        Thread stopper = new Thread(() -> {
            p.destroy();
            try {
                if (!p.waitFor(5, TimeUnit.SECONDS)) p.destroyForcibly();
            } catch (InterruptedException e) {
                p.destroyForcibly();
                Thread.currentThread().interrupt();
            }
        }, "amity-qemu-stop");
        stopper.setDaemon(true);
        stopper.start();
    }

    /** Worker thread: validates the install, starts QEMU and pumps its output into the log tail. */
    private void runQemu() {
        boolean started = false;
        int exit = -1;
        String fatal = null;
        try {
            DeviceReport report = DeviceReport.collect(this);
            if (!report.arm64) {
                throw new IOException("This APK only supports arm64-v8a phones. Detected primary ABI: "
                        + report.primaryAbi + ".");
            }
            if (!ImageStore.isInstalled(this)) {
                throw new IOException("The OpenHarmony image is not installed. Run setup first.");
            }
            File root = ImageStore.rootDir(this);
            if (root == null) throw new IOException("The OpenHarmony image directory is missing.");
            File bin = ImageStore.qemuBin(this);
            if (!bin.isFile()) {
                throw new IOException("Bundled QEMU engine is missing at " + bin.getAbsolutePath()
                        + ". Reinstall the APK.");
            }
            if (!bin.canExecute()) {
                throw new IOException("Bundled QEMU engine is not executable: " + bin.getAbsolutePath()
                        + ". Reinstall the APK so Android extracts its native libraries.");
            }

            File runDir = ImageStore.runDir(this);
            File tmpDir = ImageStore.tmpDir(this);
            if (!runDir.isDirectory() && !runDir.mkdirs()) {
                throw new IOException("Cannot create run directory " + runDir);
            }
            if (!tmpDir.isDirectory() && !tmpDir.mkdirs()) {
                throw new IOException("Cannot create temp directory " + tmpDir);
            }
            EngineAssets.ensureData(this);

            // Remove stale sockets and serial log from a previous run.
            //noinspection ResultOfMethodCallIgnored
            ImageStore.vncSocket(this).delete();
            //noinspection ResultOfMethodCallIgnored
            ImageStore.qmpSocket(this).delete();
            //noinspection ResultOfMethodCallIgnored
            new File(runDir, "serial.log").delete();

            if (stopRequested) {
                Vm.appendLog("Start cancelled before QEMU launched.\n");
                return;
            }

            int idx = VmSettings.resolutionIndex(this);
            int[] res = VmSettings.RESOLUTIONS[idx];
            int memoryMb = VmSettings.memoryMb(this);
            int cpus = VmSettings.cpus(this);
            List<String> cmd = QemuCommand.build(bin, root, ImageStore.shareDir(this),
                    runDir, res[0], res[1], memoryMb, cpus);

            Vm.appendLog("Launching OpenHarmony " + AmityConfig.OHOS_RELEASE
                    + " with QEMU " + AmityConfig.QEMU_VERSION + " (TCG multi-thread, TB cache "
                    + QemuCommand.TCG_TB_SIZE_MB + " MB, " + res[0] + "x" + res[1] + ", "
                    + memoryMb + " MB, " + cpus + " vCPU)\n");
            Vm.appendLog("$ " + describe(cmd) + "\n\n");

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(runDir);
            pb.redirectErrorStream(true);
            Map<String, String> env = pb.environment();
            env.put("TMPDIR", tmpDir.getAbsolutePath());
            env.put("HOME", getFilesDir().getAbsolutePath());
            env.put("SLIRP_RESOLV_CONF", EngineAssets.writeResolvConf(this).getAbsolutePath());

            Process p = pb.start();
            process = p;
            started = true;
            Vm.started(pidOf(p));
            notify("OpenHarmony is running", "QEMU VM · TCG emulation · tap to open display", true);
            if (stopRequested) p.destroy();

            try (InputStream in = p.getInputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) {
                    Vm.appendLog(new String(buf, 0, n, StandardCharsets.UTF_8));
                }
            }
            exit = p.waitFor();
            Vm.exited(exit);
            if (exit != 0) Vm.appendLog(exitHint(exit));
        } catch (Throwable t) {
            fatal = t.getMessage();
            if (fatal == null || fatal.trim().isEmpty()) fatal = t.getClass().getSimpleName();
            Vm.appendLog("\nAmity could not start QEMU: " + fatal + "\n");
            if (started) Vm.exited(-1);
        } finally {
            process = null;
            if (worker == Thread.currentThread()) worker = null;
            releaseWakeLock();
            // Remove the sockets so nothing mistakes a stale socket for a live VM.
            //noinspection ResultOfMethodCallIgnored
            ImageStore.vncSocket(this).delete();
            //noinspection ResultOfMethodCallIgnored
            ImageStore.qmpSocket(this).delete();
            final int code = exit;
            final String error = fatal;
            main.post(() -> {
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
                if (error != null || code != 0) {
                    // Log tail is shown inside VmActivity; nothing else to notify here.
                    Vm.appendLog("VM service stopped.\n");
                }
            });
        }
    }

    /**
     * Android's Process implementation has a public pid() method, but java.lang.Process
     * in the Android SDK stubs does not declare it, so read it reflectively.
     */
    private static int pidOf(Process p) {
        try {
            Object v = p.getClass().getMethod("pid").invoke(p);
            return v instanceof Number ? ((Number) v).intValue() : -1;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static String exitHint(int code) {
        if (code == 137) {
            return "QEMU was killed (SIGKILL / exit 137). Android may be low on memory or its "
                    + "phantom-process killer may have stopped it. Try a smaller VM memory setting.\n";
        }
        if (code == 126 || code == 127) {
            return "QEMU could not be executed (exit " + code + "). The bundled binary may be "
                    + "missing or blocked by the device.\n";
        }
        if (code > 128 && code < 160) {
            return "QEMU was terminated by signal " + (code - 128) + ".\n";
        }
        return "QEMU exited unexpectedly (exit " + code + "). See the log above.\n";
    }

    private static String describe(List<String> cmd) {
        StringBuilder sb = new StringBuilder();
        for (String s : cmd) {
            if (sb.length() > 0) sb.append(' ');
            if (s.length() > 260) {
                sb.append(s, 0, 150).append(" … ").append(s.substring(s.length() - 80));
            } else {
                sb.append(s);
            }
        }
        return sb.toString();
    }

    @Override
    public void onDestroy() {
        stopRequested = true;
        Process p = process;
        if (p != null) p.destroy();
        Thread t = worker;
        if (t != null) t.interrupt();
        releaseWakeLock();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
