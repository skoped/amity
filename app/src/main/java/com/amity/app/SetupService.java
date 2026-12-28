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

import com.amity.app.core.AmityConfig;
import com.amity.app.core.ArchRootfs;
import com.amity.app.core.DeviceReport;
import com.amity.app.core.Downloader;
import com.amity.app.core.Setup;
import com.amity.app.core.TarExtractor;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Foreground dataSync service that downloads, verifies and unpacks the pinned Arch Linux ARM
 * rootfs and stages proot's runtime files. Work happens on a worker thread; the UI polls
 * {@link Setup}.
 */
public class SetupService extends Service {

    public static final String ACTION_SETUP = "com.amity.app.action.SETUP";

    private static final String CHANNEL_ID = "amity_setup";
    private static final int NOTIFICATION_ID = 1001;
    private static final long NOTIFY_INTERVAL_MS = 500L;

    private NotificationManager notifications;
    private volatile boolean working;
    private volatile Thread worker;
    private long lastNotify;

    private static final class SetupException extends Exception {
        SetupException(String message) {
            super(message);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        notifications = getSystemService(NotificationManager.class);
        if (notifications != null && notifications.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                    "Arch Linux setup", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Download and unpack progress for the Arch Linux ARM rootfs");
            ch.setShowBadge(false);
            notifications.createNotificationChannel(ch);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || !ACTION_SETUP.equals(intent.getAction())) {
            return START_NOT_STICKY;
        }
        if (working) return START_NOT_STICKY;
        working = true;
        lastNotify = 0L;
        startForegroundCompat(buildNotification("Preparing setup",
                "Checking storage and mirror…", 0, true));
        Thread t = new Thread(this::runSetup, "amity-setup");
        worker = t;
        t.start();
        return START_NOT_STICKY;
    }

    private void startForegroundCompat(Notification n) {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIFICATION_ID, n);
        }
    }

    private Notification buildNotification(String title, String text, int permille,
                                           boolean indeterminate) {
        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(pi)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setVisibility(Notification.VISIBILITY_PUBLIC);
        if (indeterminate) {
            b.setProgress(0, 0, true);
        } else {
            b.setProgress(1000, Math.max(0, Math.min(1000, permille)), false);
        }
        return b.build();
    }

    private void notifyProgress(String title, String text, int permille,
                                boolean indeterminate, boolean force) {
        long now = SystemClock.elapsedRealtime();
        if (!force && now - lastNotify < NOTIFY_INTERVAL_MS) return;
        lastNotify = now;
        if (notifications != null) {
            notifications.notify(NOTIFICATION_ID,
                    buildNotification(title, text, permille, indeterminate));
        }
    }

    private void runSetup() {
        ArchRootfs fs = new ArchRootfs(getFilesDir());
        File staging = fs.stagingDir();
        try {
            // proot's own files (loader, talloc, android-shmem) come from the APK. Stage them
            // first: if this build was packaged without them, nothing should be downloaded.
            fs.stageProotFiles(new File(getApplicationInfo().nativeLibraryDir));

            if (fs.isInstalled()) {
                Setup.done("Arch Linux ARM is already installed.");
                return;
            }
            if (!DeviceReport.collect(this).arm64) {
                throw new SetupException("This APK only supports arm64-v8a phones.");
            }

            Setup.begin("prepare", "Checking download and storage…");
            notifyProgress("Preparing setup", "Checking storage and mirror…", 0, true, true);

            File part = fs.archivePart();
            if (!fs.linuxDir().isDirectory() && !fs.linuxDir().mkdirs()) {
                throw new IOException("Cannot create app storage directory");
            }
            long have = part.isFile() ? part.length() : 0L;
            StatFs stat = new StatFs(getFilesDir().getAbsolutePath());
            long free = stat.getAvailableBytes();
            if (free + have < AmityConfig.MIN_FREE_BYTES) {
                throw new SetupException("Not enough free storage. Setup needs about 6 GB free "
                        + "(counting any partial download). Free up space, then tap Retry setup.");
            }

            // 1. Pick a mirror that still serves the exact tarball this build pins.
            Setup.begin("verify", "Checking the Arch Linux ARM mirror…");
            notifyProgress("Checking mirror", "Asking the mirror for the tarball size…", 0, true, true);
            String url = pickMirror();

            // 2. Download (or resume) the archive.
            Setup.progress("download", "Starting download…", have, AmityConfig.ROOTFS_SIZE);
            Downloader.downloadResumable(url, part, AmityConfig.ROOTFS_SIZE, (done, total, note) -> {
                long t = total > 0 ? total : AmityConfig.ROOTFS_SIZE;
                Setup.progress("download", note, done, t);
                int permille = (int) Math.max(0, Math.min(1000, done * 1000L / Math.max(1L, t)));
                String text = fmtBytes(done) + " of " + fmtBytes(t)
                        + "  ·  " + Math.min(100, done * 100L / Math.max(1L, t)) + "%";
                notifyProgress("Downloading Arch Linux ARM", text, permille, false, false);
            });

            // 3. Verify the complete archive on-device.
            Setup.begin("verify", "Verifying SHA-256 of the downloaded rootfs…");
            notifyProgress("Verifying download", "Computing SHA-256…", 0, true, true);
            String actual = Downloader.sha256(part);
            if (!actual.equalsIgnoreCase(AmityConfig.ROOTFS_SHA256)) {
                // A corrupt partial file would only poison every future resume.
                //noinspection ResultOfMethodCallIgnored
                part.delete();
                throw new SetupException("The downloaded rootfs failed its SHA-256 check and was "
                        + "removed. Tap Retry setup to download it again.");
            }

            // 4. Unpack into the staging directory.
            Setup.begin("extract", "Unpacking Arch Linux ARM (about 2 GB of files)…");
            notifyProgress("Unpacking Arch Linux ARM", "Starting extraction…", 0, true, true);
            TarExtractor.Result result = TarExtractor.extract(part, staging,
                    (bytes, files, entry) -> {
                        Setup.progress("extract", "Unpacked " + files + " files  ·  "
                                + fmtBytes(bytes) + " written", bytes, 0);
                        notifyProgress("Unpacking Arch Linux ARM",
                                files + " files  ·  " + fmtBytes(bytes) + " written", 0, true, false);
                    });

            // 5. Move the unpacked root into place, then write the resolver and the marker.
            Setup.begin("extract", "Finishing installation…");
            notifyProgress("Finishing installation", "Moving the unpacked rootfs into place…", 0, true, true);
            File rootfs = fs.rootfsDir();
            ArchRootfs.deleteRecursively(rootfs);
            if (!fs.linuxDir().isDirectory() && !fs.linuxDir().mkdirs()) {
                throw new IOException("Cannot create app storage directory");
            }
            if (!result.root.renameTo(rootfs)) {
                throw new IOException("Could not move the unpacked rootfs into place");
            }
            fs.writeResolvConf();
            fs.writeMarker(result.files, result.bytes);

            // 6. Clean up temporary data. The marker is already valid, so cleanup
            //    failures must not turn a successful install into an error.
            ArchRootfs.deleteRecursively(staging);
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            Setup.done("Arch Linux ARM is installed and ready.");
        } catch (InterruptedIOException e) {
            Setup.fail("Setup was interrupted. Tap Retry setup to continue; the partial download "
                    + "is kept when possible.");
        } catch (Throwable t) {
            ArchRootfs.deleteRecursively(staging);
            String msg = t.getMessage();
            if (msg == null || msg.trim().isEmpty()) msg = t.getClass().getSimpleName();
            Setup.fail(msg);
        } finally {
            working = false;
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
    }

    /**
     * Returns a mirror URL that serves the pinned tarball size. The upstream file is called
     * "latest" and is replaced over time; when every mirror reports a different size the
     * download is not started at all, so nobody spends 800 MB only to fail the SHA-256 check.
     */
    private String pickMirror() throws SetupException {
        List<String> errors = new ArrayList<>();
        long mismatch = -1;
        for (String url : AmityConfig.ROOTFS_URLS) {
            try {
                long size = Downloader.probeSize(url);
                if (size < 0 || size == AmityConfig.ROOTFS_SIZE) return url;
                mismatch = size;
                errors.add(url + ": " + size + " bytes");
            } catch (IOException e) {
                errors.add(url + ": " + e.getMessage());
            }
        }
        if (mismatch > 0) {
            throw new SetupException("The upstream Arch Linux ARM tarball has changed (the mirror "
                    + "reports " + mismatch + " bytes; this build pins " + AmityConfig.ROOTFS_SIZE
                    + "). For your safety the download was not started. Install a newer Amity build.");
        }
        throw new SetupException("Could not reach an Arch Linux ARM mirror: " + errors);
    }

    private static String fmtBytes(long bytes) {
        if (bytes <= 0) return "0 MB";
        double gb = bytes / (1024.0 * 1024.0 * 1024.0);
        if (gb >= 1.0) return String.format(Locale.US, "%.2f GB", gb);
        return String.format(Locale.US, "%.0f MB", bytes / (1024.0 * 1024.0));
    }

    @Override
    public void onDestroy() {
        Thread t = worker;
        if (t != null) t.interrupt();
        worker = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
