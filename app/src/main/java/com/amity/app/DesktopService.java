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

import com.amity.app.core.ArchRootfs;
import com.amity.app.core.Desktop;
import com.amity.app.core.DeviceReport;
import com.amity.app.core.Proot;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Foreground specialUse service that owns the Phosh session. It runs one proot process whose
 * script starts Xvfb, x11vnc, phoc (Wayland on the X11 backend with the pixman renderer),
 * squeekboard and finally the phosh shell. Nothing leaves the app sandbox. A partial wakelock is
 * held for the whole session, because software rendering stops making progress as soon as the CPU
 * sleeps; it is released when the session ends or the service is destroyed.
 */
public class DesktopService extends Service {

    public static final String ACTION_START = "com.amity.app.action.DESKTOP_START";
    public static final String ACTION_STOP = "com.amity.app.action.DESKTOP_STOP";

    private static final String CHANNEL_ID = "amity_desktop";
    private static final int NOTIFICATION_ID = 1002;

    private final Handler main = new Handler(Looper.getMainLooper());
    private NotificationManager notifications;
    private PowerManager.WakeLock wakeLock;

    private volatile Process process;
    private volatile Thread worker;
    private volatile boolean stopRequested;
    /** Set on the main thread when a start arrives while the previous session is still stopping. */
    private boolean restartRequested;
    private volatile boolean started;

    @Override
    public void onCreate() {
        super.onCreate();
        notifications = getSystemService(NotificationManager.class);
        if (notifications != null && notifications.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                    "Phosh desktop", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Shows while the Phosh desktop session is starting or running");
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
        if (!ACTION_START.equals(action)) return START_NOT_STICKY;

        // startForegroundService() gives us five seconds to post a notification for every start
        // request, even when a session is already running or a preflight check fails.
        startForegroundCompat(buildNotification("Starting Phosh desktop…",
                "Preparing the desktop session", true));

        Thread existing = worker;
        if (existing != null && existing.isAlive()) {
            if (!stopRequested) {
                notify("Phosh desktop is running", "Tap to open the desktop", true);
            } else {
                // The previous session is still shutting down; start again as soon as it ends.
                restartRequested = true;
                notify("Restarting Phosh desktop…", "Waiting for the previous session to close",
                        true);
            }
            return START_NOT_STICKY;
        }

        launchSession();
        return START_NOT_STICKY;
    }

    /** Main thread only: starts the worker that runs one proot session. */
    private void launchSession() {
        stopRequested = false;
        restartRequested = false;
        started = false;
        Desktop.starting();
        acquireWakeLock();
        Thread t = new Thread(this::runSession, "amity-desktop");
        worker = t;
        t.start();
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
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Amity:Phosh");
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
        Intent open = new Intent(this, DesktopActivity.class)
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
            Intent stop = new Intent(this, DesktopService.class).setAction(ACTION_STOP);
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
        restartRequested = false;
        if (p == null) {
            if (t == null || !t.isAlive()) {
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
            } else {
                notify("Stopping Phosh desktop…", "Cancelling the desktop start", true);
            }
            return;
        }
        notify("Stopping Phosh desktop…", "Closing the desktop session", true);
        Thread stopper = new Thread(() -> {
            // proot runs with --kill-on-exit (PTRACE_O_EXITKILL), so ending proot also ends
            // Xvfb, x11vnc, phoc, squeekboard and phosh.
            p.destroy();
            try {
                if (!p.waitFor(6, TimeUnit.SECONDS)) p.destroyForcibly();
            } catch (InterruptedException e) {
                p.destroyForcibly();
                Thread.currentThread().interrupt();
            }
        }, "amity-desktop-stop");
        stopper.setDaemon(true);
        stopper.start();
    }

    /** Worker thread: validates the install, launches the session and pumps its output into the log tail. */
    private void runSession() {
        ArchRootfs fs = new ArchRootfs(getFilesDir());
        int exit = -1;
        String fatal = null;
        try {
            if (stopRequested) {
                Desktop.appendSessionLog("Start cancelled before the desktop launched.\n");
                exit = 0;
                return;
            }
            DeviceReport report = DeviceReport.collect(this);
            if (!report.arm64) {
                throw new IOException("This APK only supports arm64-v8a phones. Detected primary ABI: "
                        + report.primaryAbi + ".");
            }
            if (!Desktop.isInstalled(fs)) {
                throw new IOException("Phosh desktop is not installed. Install the desktop on "
                        + "Amity's home screen first.");
            }
            File nativeDir = new File(getApplicationInfo().nativeLibraryDir);
            File prootBinary = new File(nativeDir, Proot.PROOT_LIB);
            if (!prootBinary.isFile()) {
                throw new IOException("Bundled proot is missing. Reinstall the APK and try again.");
            }
            fs.stageProotFiles(nativeDir);
            fs.writeResolvConf();
            Desktop.prepareSessionFiles(fs);

            List<String> argv = Proot.argv(fs, prootBinary, "/root", Desktop.sessionCommand());
            ProcessBuilder pb = new ProcessBuilder(argv);
            pb.directory(fs.linuxDir());
            pb.redirectErrorStream(true);
            Map<String, String> env = pb.environment();
            env.clear();
            env.putAll(Proot.environment(fs));

            Desktop.appendSessionLog("$ " + Desktop.sessionCommand() + "\n\n");
            Process p = pb.start();
            process = p;
            started = true;
            try {
                p.getOutputStream().close();
            } catch (IOException ignored) {
            }
            Desktop.started(pidOf(p));
            notify("Phosh desktop is running", "Software-rendered desktop · tap to open", true);
            if (stopRequested) p.destroy();

            try (InputStream in = p.getInputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) {
                    Desktop.appendSessionLog(new String(buf, 0, n, StandardCharsets.UTF_8));
                }
            }
            exit = p.waitFor();
            if (exit != 0 && !stopRequested) Desktop.appendSessionLog(exitHint(exit));
        } catch (Throwable t) {
            fatal = t.getMessage();
            if (fatal == null || fatal.trim().isEmpty()) fatal = t.getClass().getSimpleName();
            Desktop.appendSessionLog("\nAmity could not start the Phosh desktop: " + fatal + "\n");
        } finally {
            process = null;
            if (worker == Thread.currentThread()) worker = null;
            releaseWakeLock();
            final int code = exit;
            final String error = fatal;
            main.post(() -> finishSession(code, error));
        }
    }

    /**
     * Main thread: settles the session state once the worker has ended. Keeping {@link Desktop}'s
     * running flag set until here means the viewer never sees a gap between one session ending
     * and the next one starting.
     */
    private void finishSession(int code, String error) {
        if (restartRequested) {
            // A start request arrived while this session was stopping: go straight to the next
            // session without marking the desktop as stopped in between.
            launchSession();
            return;
        }
        Thread t = worker;
        if (t != null && t.isAlive()) return; // a newer start already took over
        // A session the user stopped on purpose is not a failure, whatever signal ended proot.
        Desktop.exited(stopRequested ? 0 : code);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
        if (error != null || code != 0) {
            // The desktop log is shown in DesktopActivity and the saved log file.
            Desktop.appendSessionLog("Desktop service stopped.\n");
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
            return "The desktop session was killed (SIGKILL / exit 137). Android may be low on memory "
                    + "or stopped it in the background.\n";
        }
        if (code == 126 || code == 127) {
            return "proot could not be executed (exit " + code + "). The bundled binary may be missing "
                    + "or blocked by the device.\n";
        }
        if (code > 128 && code < 160) {
            return "The desktop session ended after signal " + (code - 128) + ".\n";
        }
        return "The desktop session ended unexpectedly (exit " + code + "). See the log above.\n";
    }

    @Override
    public void onDestroy() {
        stopRequested = true;
        restartRequested = false;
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
