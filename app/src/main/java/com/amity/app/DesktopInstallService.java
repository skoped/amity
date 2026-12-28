package com.amity.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.StatFs;
import android.os.SystemClock;

import com.amity.app.core.ArchRootfs;
import com.amity.app.core.Desktop;
import com.amity.app.core.DeviceReport;
import com.amity.app.core.Proot;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Foreground dataSync service that installs the Phosh desktop packages into the Arch rootfs with
 * pacman. There is no overall timeout: the first run upgrades Arch and downloads roughly 500 MB,
 * which can take a long time through proot. Progress is exposed through {@link Desktop.Install}.
 */
public class DesktopInstallService extends Service {

    public static final String ACTION_INSTALL = "com.amity.app.action.DESKTOP_INSTALL";

    private static final String CHANNEL_ID = "amity_desktop_install";
    private static final int NOTIFICATION_ID = 1003;
    private static final long NOTIFY_INTERVAL_MS = 500L;

    private NotificationManager notifications;
    private volatile boolean working;
    private volatile Thread worker;
    private volatile Process process;
    private volatile boolean stopRequested;
    private long lastNotify;

    @Override
    public void onCreate() {
        super.onCreate();
        notifications = getSystemService(NotificationManager.class);
        if (notifications != null && notifications.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                    "Phosh desktop install", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Package download and install progress for the Phosh desktop");
            ch.setShowBadge(false);
            notifications.createNotificationChannel(ch);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (!ACTION_INSTALL.equals(action)) return START_NOT_STICKY;

        // startForegroundService() expects a notification for every start request, including
        // repeats while an install is already running.
        startForegroundCompat(buildNotification("Installing Phosh desktop",
                working ? currentMessage() : "Preparing the desktop install…"));
        if (working) return START_NOT_STICKY;

        working = true;
        stopRequested = false;
        lastNotify = 0L;
        Desktop.Install.begin("prepare", "Checking storage and rootfs…");
        Thread t = new Thread(this::runInstall, "amity-desktop-install");
        worker = t;
        t.start();
        return START_NOT_STICKY;
    }

    private String currentMessage() {
        String m = Desktop.Install.snapshot().message;
        return m == null || m.isEmpty() ? "Installing packages…" : m;
    }

    private void startForegroundCompat(Notification n) {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIFICATION_ID, n);
        }
    }

    private Notification buildNotification(String title, String text) {
        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(pi)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setProgress(0, 0, true)
                .build();
    }

    private void notifyProgress(String title, String text, boolean force) {
        long now = SystemClock.elapsedRealtime();
        if (!force && now - lastNotify < NOTIFY_INTERVAL_MS) return;
        lastNotify = now;
        if (notifications != null) {
            notifications.notify(NOTIFICATION_ID, buildNotification(title, text));
        }
    }

    private static String cleanLine(String raw) {
        String s = raw == null ? "" : raw.trim();
        // pacman writes long package lists and escape sequences; keep notifications readable.
        s = s.replaceAll("\\x1b\\[[0-9;]*[A-Za-z]", "");
        if (s.length() > 180) s = s.substring(0, 177) + "…";
        return s;
    }

    private void onLine(String raw, String[] lastLine) {
        String msg = cleanLine(raw);
        if (msg.isEmpty() || msg.equals(lastLine[0])) return;
        lastLine[0] = msg;
        Desktop.Install.progress("packages", msg);
        notifyProgress("Installing Phosh desktop", msg, false);
    }

    private void runInstall() {
        ArchRootfs fs = new ArchRootfs(getFilesDir());
        int exit = -1;
        try {
            if (stopRequested) throw new IOException("Desktop install was cancelled.");
            if (!fs.isInstalled()) {
                throw new IOException("Arch Linux ARM is not installed yet. Run setup before installing "
                        + "the desktop.");
            }
            DeviceReport report = DeviceReport.collect(this);
            if (!report.arm64) {
                throw new IOException("This APK only supports arm64-v8a phones.");
            }
            File nativeDir = new File(getApplicationInfo().nativeLibraryDir);
            File prootBinary = new File(nativeDir, Proot.PROOT_LIB);
            if (!prootBinary.isFile()) {
                throw new IOException("Bundled proot is missing. Reinstall the APK and try again.");
            }
            long free = new StatFs(getFilesDir().getAbsolutePath()).getAvailableBytes();
            if (free < Desktop.MIN_FREE_BYTES) {
                throw new IOException("Not enough free storage. The Phosh desktop install needs about "
                        + "5 GB free for packages, cache and unpacked files. Free up space, then tap "
                        + "Retry install.");
            }

            fs.stageProotFiles(nativeDir);
            Desktop.prepareInstallFiles(fs);

            List<String> argv = Proot.argv(fs, prootBinary, "/root", Desktop.installCommand());
            ProcessBuilder pb = new ProcessBuilder(argv);
            pb.directory(fs.linuxDir());
            pb.redirectErrorStream(true);
            pb.environment().clear();
            pb.environment().putAll(Proot.environment(fs));

            Desktop.appendInstallLog("$ " + Desktop.installCommand() + "\n\n");
            Desktop.Install.progress("keyring", "Initialising keys and updating Arch Linux ARM…");
            notifyProgress("Installing Phosh desktop", "Updating Arch Linux ARM packages…", true);

            Process p = pb.start();
            process = p;
            try {
                p.getOutputStream().close();
            } catch (IOException ignored) {
            }

            final String[] lastLine = {""};
            StringBuilder line = new StringBuilder();
            try (Reader reader = new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8)) {
                char[] buf = new char[2048];
                int n;
                while ((n = reader.read(buf)) > 0) {
                    Desktop.appendInstallLog(new String(buf, 0, n));
                    for (int i = 0; i < n; i++) {
                        char c = buf[i];
                        if (c == '\n' || c == '\r') {
                            if (line.length() > 0) {
                                onLine(line.toString(), lastLine);
                                line.setLength(0);
                            }
                        } else if (line.length() < 500) {
                            line.append(c);
                        }
                    }
                }
            }
            if (line.length() > 0) onLine(line.toString(), lastLine);

            exit = p.waitFor();
            Desktop.appendInstallLog("\nInstall script exited with code " + exit + "\n");

            if (exit == 0 && Desktop.requiredPresent(fs)) {
                Desktop.writeMarker(fs);
                Desktop.Install.done("Phosh desktop is installed and ready.");
            } else if (exit == 0) {
                throw new IOException("The install command finished, but the Phosh programs are missing. "
                        + "See the desktop log in the saved log file.");
            } else {
                throw new IOException("The desktop install failed (exit code " + exit + "). Packages "
                        + "already downloaded stay in pacman's cache, so retrying continues from there.");
            }
        } catch (Throwable t) {
            String msg = t.getMessage();
            if (msg == null || msg.trim().isEmpty()) msg = t.getClass().getSimpleName();
            Desktop.appendInstallLog("\nAmity could not finish the desktop install: " + msg + "\n");
            Desktop.Install.fail(msg);
        } finally {
            process = null;
            if (worker == Thread.currentThread()) worker = null;
            working = false;
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
    }

    @Override
    public void onDestroy() {
        stopRequested = true;
        Process p = process;
        if (p != null) p.destroy();
        Thread t = worker;
        if (t != null) t.interrupt();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
