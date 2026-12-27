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
import com.amity.app.core.DeviceReport;
import com.amity.app.core.Downloader;
import com.amity.app.core.ImageStore;
import com.amity.app.core.QemuCommand;
import com.amity.app.core.Setup;
import com.amity.app.core.TarExtractor;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Locale;

/**
 * Foreground dataSync service that downloads, verifies and unpacks the pinned
 * OpenHarmony image. Work happens on a worker thread; the UI polls {@link Setup}.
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
                    "OpenHarmony setup", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Download and unpack progress for the OpenHarmony image");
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
                "Checking storage and checksum list…", 0, true));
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
        File staging = ImageStore.stagingDir(this);
        try {
            if (ImageStore.isInstalled(this)) {
                Setup.done("OpenHarmony image is already installed.");
                return;
            }
            if (!DeviceReport.collect(this).arm64) {
                throw new SetupException("This APK only supports arm64-v8a phones.");
            }

            Setup.begin("prepare", "Checking download and storage…");
            notifyProgress("Preparing setup", "Checking storage and checksum list…", 0, true, true);

            File part = ImageStore.archivePart(this);
            File downloads = ImageStore.downloadsDir(this);
            if (!downloads.isDirectory() && !downloads.mkdirs()) {
                throw new IOException("Cannot create app download directory");
            }
            long have = part.isFile() ? part.length() : 0L;
            StatFs fs = new StatFs(getFilesDir().getAbsolutePath());
            long free = fs.getAvailableBytes();
            if (free + have < AmityConfig.MIN_FREE_BYTES) {
                throw new SetupException("Not enough free storage. Setup needs about 6 GB free "
                        + "(counting any partial download). Free up space, then tap Retry setup.");
            }

            // 1. Ask GitHub for the release checksum list and make sure it still names
            //    the exact hash this build of Amity was pinned to.
            Setup.begin("verify", "Checking GitHub's SHA256SUMS…");
            notifyProgress("Verifying release", "Fetching SHA256SUMS from GitHub…", 0, true, true);
            String sums = fetchChecksumText();
            String listed = Downloader.checksumFor(sums, AmityConfig.OHOS_ASSET);
            if (listed == null) {
                throw new SetupException("GitHub's SHA256SUMS does not list " + AmityConfig.OHOS_ASSET
                        + ". The upstream release may have changed.");
            }
            if (!listed.equals(AmityConfig.OHOS_ASSET_SHA256)) {
                throw new SetupException("The upstream checksum for this image no longer matches "
                        + "the one pinned in this version of Amity. For your safety the download "
                        + "was not started. Install a newer Amity build.");
            }

            // 2. Download (or resume) the archive.
            Setup.progress("download", "Starting download…", have, AmityConfig.OHOS_ASSET_SIZE);
            Downloader.downloadResumable(AmityConfig.OHOS_ASSET_URL, part,
                    AmityConfig.OHOS_ASSET_SIZE, (done, total, note) -> {
                        long t = total > 0 ? total : AmityConfig.OHOS_ASSET_SIZE;
                        Setup.progress("download", note, done, t);
                        int permille = (int) Math.max(0, Math.min(1000,
                                done * 1000L / Math.max(1L, t)));
                        String text = fmtBytes(done) + " of " + fmtBytes(t)
                                + "  ·  " + Math.min(100, done * 100L / Math.max(1L, t)) + "%";
                        notifyProgress("Downloading OpenHarmony", text, permille, false, false);
                    });

            // 3. Verify the complete archive on-device.
            Setup.begin("verify", "Verifying SHA-256 of the downloaded image…");
            notifyProgress("Verifying download", "Computing SHA-256…", 0, true, true);
            String actual = Downloader.sha256(part);
            if (!actual.equalsIgnoreCase(AmityConfig.OHOS_ASSET_SHA256)) {
                // A corrupt partial file would only poison every future resume.
                //noinspection ResultOfMethodCallIgnored
                part.delete();
                throw new SetupException("The downloaded image failed its SHA-256 check and was "
                        + "removed. Tap Retry setup to download it again.");
            }

            // 4. Unpack and move the image root into its final location.
            Setup.begin("extract", "Unpacking OpenHarmony (about 4.8 GB)…");
            notifyProgress("Unpacking OpenHarmony", "Starting extraction…", 0, true, true);
            TarExtractor.Result result = TarExtractor.extract(part, staging,
                    (bytes, files, entry) -> {
                        Setup.progress("extract", "Unpacked " + files + " files  ·  "
                                + fmtBytes(bytes) + " written", bytes, 0);
                        notifyProgress("Unpacking OpenHarmony",
                                files + " files  ·  " + fmtBytes(bytes) + " written", 0, true, false);
                    });
            for (String rel : QemuCommand.REQUIRED_IMAGE_FILES) {
                if (!new File(result.root, rel).isFile()) {
                    throw new IOException("Unpacked image is missing " + rel);
                }
            }

            Setup.begin("extract", "Finishing installation…");
            notifyProgress("Finishing installation", "Moving unpacked image into place…", 0, true, true);
            File imageDir = ImageStore.imageDir(this);
            ImageStore.deleteRecursively(imageDir);
            if (!imageDir.mkdirs() && !imageDir.isDirectory()) {
                throw new IOException("Cannot create image directory");
            }
            File finalRoot = new File(imageDir, result.root.getName());
            if (!result.root.renameTo(finalRoot)) {
                throw new IOException("Could not move the unpacked image into place");
            }
            ImageStore.writeMarker(this, finalRoot, result.files, result.bytes);

            // 5. Clean up temporary data. The marker is already valid, so cleanup
            //    failures must not turn a successful install into an error.
            ImageStore.deleteRecursively(staging);
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            Setup.done("OpenHarmony is installed and ready to boot.");
        } catch (InterruptedIOException e) {
            Setup.fail("Setup was interrupted. Tap Retry setup to continue; the partial download "
                    + "is kept when possible.");
        } catch (Throwable t) {
            ImageStore.deleteRecursively(staging);
            String msg = t.getMessage();
            if (msg == null || msg.trim().isEmpty()) msg = t.getClass().getSimpleName();
            Setup.fail(msg);
        } finally {
            working = false;
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
    }

    private String fetchChecksumText() throws IOException {
        IOException last = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                return Downloader.fetchText(AmityConfig.OHOS_SUMS_URL, 256 * 1024);
            } catch (IOException e) {
                last = e;
                if (attempt < 2) {
                    try {
                        Thread.sleep(1500L * (attempt + 1));
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new InterruptedIOException("Cancelled while fetching SHA256SUMS");
                    }
                }
            }
        }
        throw last == null ? new IOException("Could not fetch SHA256SUMS") : last;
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
