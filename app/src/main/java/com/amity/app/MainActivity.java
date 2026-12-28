package com.amity.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.amity.app.core.AmityConfig;
import com.amity.app.core.ArchRootfs;
import com.amity.app.core.Desktop;
import com.amity.app.core.DeviceReport;
import com.amity.app.core.Proot;
import com.amity.app.core.Setup;
import com.amity.app.core.TroubleshootingLog;
import com.amity.app.ui.Ui;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Main screen of Amity: sets up (downloads, verifies, unpacks) the pinned Arch Linux ARM rootfs,
 * opens the proot console and installs the optional software-rendered Phosh desktop. There is no
 * virtual machine and no OpenHarmony anymore.
 */
public class MainActivity extends Activity {

    private TextView statusDot;
    private TextView statusTitle;
    private TextView statusDetail;
    private TextView setupError;
    private ProgressBar progress;
    private Button primaryButton;
    private Button secondaryButton;
    private Button consoleButton;
    private TextView desktopDot;
    private TextView desktopTitle;
    private TextView desktopDetail;
    private ProgressBar desktopProgress;
    private TextView desktopError;
    private Button desktopButton;
    private Button desktopStopButton;
    private LinearLayout deviceRows;
    private TextView deviceSummary;
    private TextView deviceWarnings;
    private Button logButton;
    private TextView logStatus;
    /** Log text waiting for the user to pick a destination in the system file picker. */
    private String pendingLog;

    private static final int REQ_SAVE_LOG = 4107;
    private static final String PREFS = "amity_troubleshooting";

    private ArchRootfs fs;
    private DeviceReport report;
    private boolean askedNotification;
    private long lastDeviceRefresh;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            refreshUi();
            if (System.currentTimeMillis() - lastDeviceRefresh > 2500) refreshDevice();
            handler.postDelayed(this, 350);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.init(this);
        fs = new ArchRootfs(getFilesDir());
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);

        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout());
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return insets;
            });
        } else {
            getWindow().setStatusBarColor(Ui.BG);
            getWindow().setNavigationBarColor(Ui.BG);
        }

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(Ui.dp(this, 20), Ui.dp(this, 16), Ui.dp(this, 20), Ui.dp(this, 36));
        scroll.addView(content, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));

        content.addView(buildHeader());
        content.addView(buildSetupCard(), Ui.lpMatchTop(20, this));
        content.addView(buildConsoleCard(), Ui.lpMatchTop(16, this));
        content.addView(buildDesktopCard(), Ui.lpMatchTop(16, this));
        content.addView(buildDeviceCard(), Ui.lpMatchTop(16, this));
        content.addView(buildRealityCard(), Ui.lpMatchTop(16, this));
        content.addView(buildLogCard(), Ui.lpMatchTop(16, this));
        content.addView(buildLinksCard(), Ui.lpMatchTop(16, this));

        TextView footer = Ui.text(this,
                "Amity " + AmityConfig.APP_VERSION + " · open source under GPL-2.0\n"
                        + "Arch Linux ARM rootfs: archlinuxarm.org\n"
                        + "proot: Termux proot " + AmityConfig.PROOT_VERSION + " (GPL-2.0)",
                11.5f, Ui.FAINT, false);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(0, Ui.dp(this, 20), 0, 0);
        content.addView(footer, Ui.lpMatch());

        setContentView(root);
        Ui.animateIn(content);
        if (Build.VERSION.SDK_INT >= 30) {
            // Must come after setContentView(): the controller belongs to the window's decor
            // view, which does not exist before the content is set.
            WindowInsetsController ctl = getWindow().getInsetsController();
            if (ctl != null) {
                ctl.setSystemBarsAppearance(0,
                        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
            }
        }
        refreshDevice();
        refreshUi();
    }

    private View buildHeader() {
        LinearLayout h = new LinearLayout(this);
        h.setOrientation(LinearLayout.VERTICAL);

        LinearLayout top = Ui.horizontal(this);
        TextView brand = Ui.eyebrow(this, "Amity  /  Open source", Ui.TEAL);
        top.addView(brand, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView alpha = Ui.pill(this, "ALPHA", Ui.ON_ACCENT_CONTAINER, Ui.ACCENT_CONTAINER, 0);
        top.addView(alpha);
        h.addView(top);

        TextView title = Ui.display(this, "Arch Linux\non Android", Ui.TEXT);
        h.addView(title, Ui.lpMatchTop(18, this));

        TextView sub = Ui.text(this,
                "A real Arch Linux ARM userland, with bash, pacman and the packages from the Arch Linux ARM "
                        + "repositories, running directly on your phone's CPU inside the app sandbox. No virtual "
                        + "machine, no emulation, no root.",
                15, Ui.MUTED, false);
        h.addView(sub, Ui.lpMatchTop(12, this));

        LinearLayout chip = Ui.horizontal(this);
        chip.addView(Ui.pill(this, "ARCH LINUX ARM  ·  PROOT  ·  NATIVE CPU", Ui.ACCENT, Ui.ACCENT_SOFT, 0));
        h.addView(chip, Ui.lpMatchTop(16, this));
        return h;
    }

    private View buildSetupCard() {
        LinearLayout card = Ui.hero(this);
        card.addView(Ui.eyebrow(this, "Arch Linux ARM  ·  aarch64  ·  rootfs", Ui.ON_HERO_MUTED));

        LinearLayout statusRow = Ui.horizontal(this);
        statusDot = Ui.text(this, "●", 18, Ui.FAINT, true);
        statusDot.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dotLp.rightMargin = Ui.dp(this, 10);
        dotLp.topMargin = Ui.dp(this, -1);
        statusRow.addView(statusDot, dotLp);

        LinearLayout statusText = new LinearLayout(this);
        statusText.setOrientation(LinearLayout.VERTICAL);
        statusTitle = Ui.headline(this, "Checking…", Ui.ON_HERO);
        statusDetail = Ui.text(this, "", 13.5f, Ui.ON_HERO_MUTED, false);
        statusText.addView(statusTitle);
        statusText.addView(statusDetail, Ui.lpMatchTop(3, this));
        statusRow.addView(statusText, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(statusRow, Ui.lpMatchTop(10, this));

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        progress.setProgressTintList(ColorStateList.valueOf(Ui.ACCENT));
        progress.setProgressBackgroundTintList(ColorStateList.valueOf(Ui.withAlpha(0xFF000000, 0x38)));
        progress.setVisibility(View.GONE);
        LinearLayout.LayoutParams progLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 8));
        progLp.topMargin = Ui.dp(this, 14);
        card.addView(progress, progLp);

        setupError = Ui.text(this, "", 13, Ui.ERR, false);
        setupError.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
        setupError.setBackground(Ui.stroke(Ui.ERR_BG, Ui.ERR_BORDER, this, 18));
        setupError.setVisibility(View.GONE);
        card.addView(setupError, Ui.lpMatchTop(12, this));

        primaryButton = Ui.button(this, "Set up Arch Linux ARM", true);
        primaryButton.setOnClickListener(v -> onPrimary());
        card.addView(primaryButton, Ui.lpMatchTop(14, this));

        secondaryButton = Ui.button(this, "Reinstall rootfs", false);
        secondaryButton.setOnClickListener(v -> confirmReinstall());
        secondaryButton.setVisibility(View.GONE);
        card.addView(secondaryButton, Ui.lpMatchTop(9, this));

        TextView note = Ui.text(this,
                "First setup downloads 829 MB (about 0.8 GB) from an Arch Linux ARM mirror and checks it against "
                        + "a pinned SHA-256. Keep at least 6 GB free. The partial download resumes if you lose "
                        + "connection.",
                12, Ui.ON_HERO_MUTED, false);
        card.addView(note, Ui.lpMatchTop(12, this));
        return card;
    }

    private View buildConsoleCard() {
        LinearLayout card = Ui.card(this);
        card.addView(Ui.eyebrow(this, "Console  ·  one command at a time", Ui.TEAL));
        card.addView(Ui.headline(this, "Arch terminal", Ui.TEXT), Ui.lpMatchTop(8, this));

        TextView body = Ui.text(this,
                "The console runs commands from /bin/bash inside the Arch rootfs: pacman, git, python, compilers, "
                        + "anything in the Arch Linux ARM repositories. Programs execute on the phone's CPU and share "
                        + "Android's kernel through proot.\n\n"
                        + "Each command starts a fresh session, and Amity remembers the folder you cd into. "
                        + "This is not a booted Linux system: there is no systemd, no boot and no drivers, and /proc "
                        + "shows Android's view of the phone. For a graphical shell, see the experimental Phosh "
                        + "desktop below.",
                13.5f, Ui.MUTED, false);
        card.addView(body, Ui.lpMatchTop(10, this));

        consoleButton = Ui.button(this, "Open Arch console", true);
        consoleButton.setOnClickListener(v -> openConsole());
        card.addView(consoleButton, Ui.lpMatchTop(16, this));
        return card;
    }

    private View buildDesktopCard() {
        LinearLayout card = Ui.card(this);
        card.addView(Ui.eyebrow(this, "GNOME phone shell  ·  Phosh  ·  experimental", Ui.TEAL));
        card.addView(Ui.headline(this, "Phosh phone desktop", Ui.TEXT), Ui.lpMatchTop(8, this));

        TextView body = Ui.text(this,
                "Adds Phosh, the GNOME-based phone shell for mobile Linux, on top of the Arch rootfs. Phosh, its "
                        + "compositor Phoc, the Squeekboard keyboard and GNOME Console run inside proot; the shell is "
                        + "drawn on a virtual X display and streamed into an in-app viewer, so it stays inside "
                        + "Amity.\n\n"
                        + "Experimental and software-only: expect slow animations, and there is no GPU acceleration, "
                        + "no audio and no systemd. The first install upgrades Arch and downloads about 525 packages "
                        + "(about 520 MB, roughly 2.7 GB on disk), needs at least 5 GB free and can take a long time. "
                        + "Phosh is not a booted OS, and GNOME Shell's own mobile mode is not packaged for Arch Linux "
                        + "ARM.",
                13.5f, Ui.MUTED, false);
        card.addView(body, Ui.lpMatchTop(10, this));

        LinearLayout statusRow = Ui.horizontal(this);
        desktopDot = Ui.text(this, "●", 18, Ui.FAINT, true);
        desktopDot.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dotLp.rightMargin = Ui.dp(this, 10);
        dotLp.topMargin = Ui.dp(this, -1);
        statusRow.addView(desktopDot, dotLp);

        LinearLayout statusText = new LinearLayout(this);
        statusText.setOrientation(LinearLayout.VERTICAL);
        desktopTitle = Ui.headline(this, "Checking…", Ui.TEXT);
        desktopDetail = Ui.text(this, "", 13.5f, Ui.MUTED, false);
        statusText.addView(desktopTitle);
        statusText.addView(desktopDetail, Ui.lpMatchTop(3, this));
        statusRow.addView(statusText, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(statusRow, Ui.lpMatchTop(14, this));

        desktopProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        desktopProgress.setMax(1000);
        desktopProgress.setIndeterminate(true);
        desktopProgress.setProgressTintList(ColorStateList.valueOf(Ui.TEAL));
        desktopProgress.setProgressBackgroundTintList(ColorStateList.valueOf(Ui.withAlpha(Ui.BORDER, 0x80)));
        desktopProgress.setVisibility(View.GONE);
        LinearLayout.LayoutParams progLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 8));
        progLp.topMargin = Ui.dp(this, 14);
        card.addView(desktopProgress, progLp);

        desktopError = Ui.text(this, "", 13, Ui.ERR, false);
        desktopError.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
        desktopError.setBackground(Ui.stroke(Ui.ERR_BG, Ui.ERR_BORDER, this, 18));
        desktopError.setVisibility(View.GONE);
        card.addView(desktopError, Ui.lpMatchTop(12, this));

        desktopButton = Ui.button(this, "Install Phosh desktop", true);
        desktopButton.setOnClickListener(v -> onDesktopPrimary());
        card.addView(desktopButton, Ui.lpMatchTop(14, this));

        desktopStopButton = Ui.button(this, "Stop Phosh desktop", false);
        desktopStopButton.setOnClickListener(v -> stopDesktopService());
        desktopStopButton.setVisibility(View.GONE);
        card.addView(desktopStopButton, Ui.lpMatchTop(9, this));

        return card;
    }

    private View buildDeviceCard() {
        LinearLayout card = Ui.card(this);
        LinearLayout head = Ui.horizontal(this);
        head.addView(Ui.eyebrow(this, "This device", Ui.ACCENT),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        deviceSummary = Ui.text(this, "", 12, Ui.MUTED, true);
        head.addView(deviceSummary);
        card.addView(head);

        deviceRows = new LinearLayout(this);
        deviceRows.setOrientation(LinearLayout.VERTICAL);
        card.addView(deviceRows, Ui.lpMatchTop(6, this));

        deviceWarnings = Ui.text(this, "", 13, Ui.WARN, false);
        deviceWarnings.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
        deviceWarnings.setBackground(Ui.stroke(Ui.WARN_BG, Ui.WARN_BORDER, this, 18));
        deviceWarnings.setVisibility(View.GONE);
        card.addView(deviceWarnings, Ui.lpMatchTop(10, this));
        return card;
    }

    private View buildRealityCard() {
        LinearLayout card = Ui.card(this);
        card.addView(Ui.eyebrow(this, "What this is — and isn't", Ui.WARN));
        TextView body = Ui.text(this,
                "• What runs: the Arch Linux ARM userland — bash, pacman, glibc and the packages you install — as "
                        + "ordinary arm64 programs on the phone's CPU. proot only redirects file paths and fakes "
                        + "root, so no emulation is involved and nothing is virtualised except the filesystem view.\n\n"
                        + "• What does not run: a booted Linux operating system. Android's kernel stays in charge; "
                        + "there is no systemd, no kernel modules and no boot. The optional Phosh desktop is a "
                        + "software-rendered phone shell drawn through Xvfb and x11vnc inside proot, not a booted "
                        + "system: it has no GPU acceleration and no audio, and only one command runs at a time "
                        + "from the console.\n\n"
                        + "• Speed: proot traces every file-related system call, so heavy builds and package installs "
                        + "are noticeably slower than on a PC. The Phosh desktop adds software rendering on top, so "
                        + "it is slow even by proot standards.\n\n"
                        + "• Network: name resolution uses the public resolvers 8.8.8.8 and 8.8.4.4 (written to "
                        + "/etc/resolv.conf at setup).\n\n"
                        + "• Nothing is rooted or flashed. The rootfs lives in Amity's private app storage and is "
                        + "removed when you uninstall the app or tap Reinstall rootfs.",
                13.5f, Ui.MUTED, false);
        card.addView(body, Ui.lpMatchTop(9, this));
        return card;
    }

    private View buildLogCard() {
        LinearLayout card = Ui.card(this);
        card.addView(Ui.eyebrow(this, "Troubleshooting", Ui.ACCENT));
        card.addView(Ui.headline(this, "Save a log for a bug report", Ui.TEXT), Ui.lpMatchTop(8, this));

        TextView body = Ui.text(this,
                "Collects the app version, device details, the state of the Arch rootfs and proot files, the "
                        + "last console command with its output and the Phosh desktop state with its log into one "
                        + "text file. Nothing is uploaded: you choose "
                        + "where the file goes, and a copy is also kept in Amity's own app folder "
                        + "(Android/data/com.amity.app/files/logs/amity-log.txt).",
                13.5f, Ui.MUTED, false);
        card.addView(body, Ui.lpMatchTop(9, this));

        logButton = Ui.button(this, "Save log file…", false);
        logButton.setOnClickListener(v -> saveLog());
        card.addView(logButton, Ui.lpMatchTop(14, this));

        logStatus = Ui.text(this, "", 12, Ui.FAINT, false);
        logStatus.setVisibility(View.GONE);
        card.addView(logStatus, Ui.lpMatchTop(10, this));
        return card;
    }

    private View buildLinksCard() {
        LinearLayout card = Ui.card(this);
        card.addView(Ui.eyebrow(this, "Upstream", Ui.ACCENT));

        LinearLayout row = Ui.horizontal(this);
        Button arch = Ui.button(this, "Arch Linux ARM", false);
        arch.setOnClickListener(v -> openUrl(AmityConfig.ROOTFS_PAGE));
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp1.rightMargin = Ui.dp(this, 5);
        row.addView(arch, lp1);
        Button proot = Ui.button(this, "Termux proot", false);
        proot.setOnClickListener(v -> openUrl("https://github.com/termux/proot"));
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp2.leftMargin = Ui.dp(this, 5);
        row.addView(proot, lp2);
        card.addView(row, Ui.lpMatchTop(10, this));

        TextView lic = Ui.text(this,
                "Amity is free software under GPL-2.0. The rootfs is the official Arch Linux ARM aarch64 tarball. "
                        + "proot is GPL-2.0 software from the Termux project; libtalloc (LGPL-3.0) and "
                        + "libandroid-shmem come from the same repository. Sources and checksums are listed in "
                        + "NOTICE.md.",
                12, Ui.FAINT, false);
        card.addView(lic, Ui.lpMatchTop(10, this));
        return card;
    }

    @Override
    protected void onResume() {
        super.onResume();
        lastDeviceRefresh = 0;
        refreshDevice();
        handler.removeCallbacks(tick);
        handler.post(tick);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(tick);
        super.onPause();
    }

    private void requestNotificationOnce() {
        if (Build.VERSION.SDK_INT >= 33 && !askedNotification
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            askedNotification = true;
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 41);
        }
    }

    private void openConsole() {
        try {
            startActivity(new Intent(MainActivity.this, LinuxActivity.class));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "The console is missing from this build.", Toast.LENGTH_SHORT).show();
        }
    }

    private void onPrimary() {
        Setup.State s = Setup.snapshot();
        if (s.status == Setup.RUNNING) return;
        if (fs.isInstalled()) {
            openConsole();
            return;
        }
        if (report == null) report = DeviceReport.collect(this);
        if (!report.arm64) {
            Toast.makeText(this, "This APK only supports arm64-v8a phones.", Toast.LENGTH_LONG).show();
            return;
        }
        requestNotificationOnce();
        startSetup();
    }

    private void startSetup() {
        Intent i = new Intent(this, SetupService.class).setAction(SetupService.ACTION_SETUP);
        startForegroundService(i);
    }

    private void openDesktop() {
        try {
            startActivity(new Intent(MainActivity.this, DesktopActivity.class));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "The desktop viewer is missing from this build.", Toast.LENGTH_SHORT).show();
        }
    }

    private static String messageOf(Throwable t) {
        if (t == null) return "unknown error";
        String m = t.getMessage();
        return m == null || m.trim().isEmpty() ? t.getClass().getSimpleName() : m;
    }

    private boolean startDesktopService() {
        try {
            Intent i = new Intent(this, DesktopService.class).setAction(DesktopService.ACTION_START);
            startForegroundService(i);
            return true;
        } catch (RuntimeException e) {
            Toast.makeText(this, "Could not start the desktop: " + messageOf(e), Toast.LENGTH_LONG).show();
            return false;
        }
    }

    private void stopDesktopService() {
        try {
            Intent i = new Intent(this, DesktopService.class).setAction(DesktopService.ACTION_STOP);
            startService(i);
        } catch (RuntimeException e) {
            Toast.makeText(this, "Could not stop the desktop: " + messageOf(e), Toast.LENGTH_LONG).show();
        }
    }

    private void onDesktopPrimary() {
        Desktop.Install.Snapshot d = Desktop.Install.snapshot();
        if (d.status == Desktop.Install.RUNNING) return;
        if (!fs.isInstalled()) {
            Toast.makeText(this, "Set up Arch Linux ARM first, then install the Phosh desktop.",
                    Toast.LENGTH_LONG).show();
            return;
        }
        if (Desktop.isInstalled(fs)) {
            if (!Desktop.snapshot().running && !startDesktopService()) return;
            openDesktop();
            return;
        }
        if (report == null) report = DeviceReport.collect(this);
        if (!report.arm64) {
            Toast.makeText(this, "This APK only supports arm64-v8a phones.", Toast.LENGTH_LONG).show();
            return;
        }
        requestNotificationOnce();
        try {
            Intent i = new Intent(this, DesktopInstallService.class)
                    .setAction(DesktopInstallService.ACTION_INSTALL);
            startForegroundService(i);
        } catch (RuntimeException e) {
            Toast.makeText(this, "Could not start the Phosh install: " + messageOf(e),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void confirmReinstall() {
        if (Setup.snapshot().status == Setup.RUNNING) return;
        if (Desktop.Install.snapshot().status == Desktop.Install.RUNNING) {
            Toast.makeText(this, "Wait for the Phosh desktop install to finish before reinstalling.",
                    Toast.LENGTH_LONG).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Reinstall Arch Linux ARM?")
                .setMessage("This deletes the installed Arch rootfs, including every package and file you "
                        + "installed inside it and the Phosh desktop, and downloads the 829 MB tarball again. "
                        + "A running desktop session is stopped. Your Android apps and files are untouched.")
                .setPositiveButton("Reinstall", (d, w) -> {
                    stopDesktopService();
                    Setup.reset();
                    Desktop.Install.reset();
                    ArchRootfs.deleteRecursively(fs.rootfsDir());
                    ArchRootfs.deleteRecursively(fs.stagingDir());
                    ArchRootfs.deleteRecursively(fs.archivePart());
                    //noinspection ResultOfMethodCallIgnored
                    Desktop.markerFile(fs).delete();
                    refreshUi();
                    startSetup();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // ---- Troubleshooting log -------------------------------------------------------------

    private String deviceSection() {
        DeviceReport r = report != null ? report : DeviceReport.collect(this);
        StringBuilder sb = new StringBuilder();
        sb.append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" (").append(Build.DEVICE).append(")\n");
        sb.append("Android: ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("Build display: ").append(Build.DISPLAY).append('\n');
        sb.append("Supported ABIs: ")
                .append(Build.SUPPORTED_ABIS == null ? "unknown" : TextUtils.join(", ", Build.SUPPORTED_ABIS)).append('\n');
        sb.append("RAM: ").append(r.ramLabel()).append('\n');
        sb.append("App storage: ").append(r.storageLabel()).append('\n');
        sb.append("CPU cores: ").append(r.cores).append('\n');
        sb.append("Page size: ").append(r.pageSizeKb).append(" KB\n");
        for (String b : r.blockers()) sb.append("Blocker: ").append(b).append('\n');
        for (String w : r.warnings()) sb.append("Warning: ").append(w).append('\n');
        return sb.toString();
    }

    private static String fileLine(String label, File f) {
        return label + ": " + (f.isFile() ? f.length() + " bytes" : "missing")
                + "  (" + f.getAbsolutePath() + ")\n";
    }

    private String rootfsSection() {
        StringBuilder sb = new StringBuilder();
        sb.append("Installed: ").append(fs.isInstalled()).append('\n');
        sb.append("Pinned asset: ").append(AmityConfig.ROOTFS_ASSET).append("  ")
                .append(AmityConfig.ROOTFS_SIZE).append(" bytes\n");
        sb.append("Pinned SHA-256: ").append(AmityConfig.ROOTFS_SHA256).append('\n');
        Map<String, String> m = readMarker();
        for (Map.Entry<String, String> e : m.entrySet()) {
            sb.append("marker.").append(e.getKey()).append(" = ").append(e.getValue()).append('\n');
        }
        if (m.isEmpty()) sb.append("marker: (no marker file)\n");
        File nativeDir = new File(getApplicationInfo().nativeLibraryDir);
        sb.append(fileLine("apk " + Proot.PROOT_LIB, new File(nativeDir, Proot.PROOT_LIB)));
        sb.append(fileLine("apk " + Proot.LOADER_LIB, new File(nativeDir, Proot.LOADER_LIB)));
        sb.append(fileLine("apk " + Proot.TALLOC_LIB, new File(nativeDir, Proot.TALLOC_LIB)));
        sb.append(fileLine("apk " + Proot.SHMEM_LIB, new File(nativeDir, Proot.SHMEM_LIB)));
        sb.append(fileLine("staged loader", fs.loaderFile()));
        sb.append(fileLine("staged libtalloc.so.2", new File(fs.libDir(), "libtalloc.so.2")));
        sb.append(fileLine("staged libandroid-shmem.so", new File(fs.libDir(), "libandroid-shmem.so")));
        sb.append("tmp dir writable: ").append(fs.tmpDir().isDirectory() && fs.tmpDir().canWrite()).append('\n');
        sb.append("l2s dir writable: ").append(fs.l2sDir().isDirectory() && fs.l2sDir().canWrite()).append('\n');
        File part = fs.archivePart();
        sb.append("partial download: ").append(part.isFile() ? part.length() + " bytes" : "none").append('\n');
        File resolv = new File(fs.rootfsDir(), "etc/resolv.conf");
        sb.append("etc/resolv.conf regular file: ").append(resolv.isFile()).append('\n');
        File[] required = new File[ArchRootfs.REQUIRED.length];
        for (int i = 0; i < required.length; i++) {
            required[i] = new File(fs.rootfsDir(), ArchRootfs.REQUIRED[i]);
            sb.append("rootfs ").append(ArchRootfs.REQUIRED[i]).append(": ")
                    .append(required[i].isFile() ? required[i].length() + " bytes" : "missing").append('\n');
        }
        return sb.toString();
    }

    private String installSection() {
        Setup.State s = Setup.snapshot();
        StringBuilder sb = new StringBuilder();
        sb.append("setup status: ").append(statusName(s.status)).append("  phase: ").append(s.phase).append('\n');
        sb.append("setup message: ").append(s.message == null || s.message.isEmpty() ? "(none)" : s.message).append('\n');
        sb.append("setup progress: ").append(s.done).append(" / ").append(s.total).append('\n');
        sb.append("free storage: ").append(report != null ? report.storageLabel() : "(not collected)").append('\n');
        File rootfs = fs.rootfsDir();
        sb.append("rootfs dir exists: ").append(rootfs.isDirectory()).append('\n');
        File staging = fs.stagingDir();
        sb.append("staging dir exists: ").append(staging.isDirectory()).append('\n');
        return sb.toString();
    }

    private String consoleSection() {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        String cmd = p.getString("console_command", "");
        if (cmd.isEmpty()) return "No console command has been run yet.";
        StringBuilder sb = new StringBuilder();
        sb.append("command: ").append(cmd).append('\n');
        sb.append("exit code: ").append(p.getInt("console_exit", 0))
                .append(p.getBoolean("console_timeout", false) ? "  (stopped after timeout)" : "").append('\n');
        sb.append(String.format(Locale.US, "duration: %.1f s\n", p.getLong("console_ms", 0L) / 1000.0));
        sb.append("--- output (up to 8000 chars) ---\n");
        sb.append(p.getString("console_output", ""));
        return sb.toString();
    }

    private static String statusName(int status) {
        switch (status) {
            case Setup.RUNNING: return "RUNNING";
            case Setup.DONE: return "DONE";
            case Setup.ERROR: return "ERROR";
            default: return "IDLE";
        }
    }

    private static String desktopInstallStatusName(int status) {
        switch (status) {
            case Desktop.Install.RUNNING: return "RUNNING";
            case Desktop.Install.DONE: return "DONE";
            case Desktop.Install.ERROR: return "ERROR";
            default: return "IDLE";
        }
    }

    private static String tailText(String s, int max) {
        if (s == null) return "";
        if (s.length() <= max) return s;
        return "[... earlier output dropped ...]\n" + s.substring(s.length() - max);
    }

    private String desktopSection() {
        Desktop.Install.Snapshot d = Desktop.Install.snapshot();
        Desktop.State s = Desktop.snapshot();
        StringBuilder sb = new StringBuilder();
        sb.append("installed: ").append(Desktop.isInstalled(fs)).append('\n');
        File marker = Desktop.markerFile(fs);
        sb.append("marker file: ").append(marker.isFile() ? "present" : "missing")
                .append("  (").append(marker.getAbsolutePath()).append(")\n");
        Map<String, String> m = Desktop.readMarker(fs);
        for (Map.Entry<String, String> e : m.entrySet()) {
            sb.append("marker.").append(e.getKey()).append(" = ").append(e.getValue()).append('\n');
        }
        if (m.isEmpty()) sb.append("marker: (no desktop marker file)\n");
        File nativeDir = new File(getApplicationInfo().nativeLibraryDir);
        sb.append(fileLine("apk " + Proot.PROOT_LIB, new File(nativeDir, Proot.PROOT_LIB)));
        sb.append(fileLine("staged loader", fs.loaderFile()));
        sb.append(fileLine("staged libtalloc.so.2", new File(fs.libDir(), "libtalloc.so.2")));
        sb.append(fileLine("staged libandroid-shmem.so", new File(fs.libDir(), "libandroid-shmem.so")));
        for (String rel : Desktop.REQUIRED_PROGRAMS) {
            File f = new File(fs.rootfsDir(), rel);
            sb.append("desktop ").append(rel).append(": ");
            if (!f.isFile()) {
                sb.append("missing\n");
            } else {
                sb.append(f.length()).append(" bytes")
                        .append(f.canExecute() ? " (executable)" : " (not executable)").append('\n');
            }
        }
        sb.append(fileLine("phoc.ini", Desktop.phocIni(fs)));
        sb.append(fileLine("session.sh", Desktop.sessionScript(fs)));
        sb.append(fileLine("install.sh", Desktop.installScript(fs)));
        sb.append("install status: ").append(desktopInstallStatusName(d.status))
                .append("  phase: ").append(d.phase).append('\n');
        sb.append("install message: ")
                .append(d.message == null || d.message.isEmpty() ? "(none)" : d.message).append('\n');
        sb.append("session running: ").append(s.running).append("  pid: ").append(s.pid)
                .append("  last exit: ").append(s.exitCode).append('\n');
        sb.append("--- install log (last 12000 chars) ---\n")
                .append(tailText(Desktop.installLogTail(), 12000)).append('\n');
        sb.append("--- desktop session log (last 12000 chars) ---\n")
                .append(tailText(Desktop.sessionLogTail(), 12000)).append('\n');
        return sb.toString();
    }

    private Map<String, String> readMarker() {
        File f = fs.markerFile();
        if (!f.isFile()) return new java.util.LinkedHashMap<>();
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[(int) Math.min(8192, f.length())];
            int n = in.read(buf);
            if (n <= 0) return new java.util.LinkedHashMap<>();
            return ArchRootfs.parseMarker(new String(buf, 0, n, StandardCharsets.UTF_8));
        } catch (Exception e) {
            return new java.util.LinkedHashMap<>();
        }
    }

    /** Builds the full log text; does file IO, call from a background thread. */
    private String buildLogText() {
        int code = 0;
        try {
            code = getPackageManager().getPackageInfo(getPackageName(), 0).versionCode;
        } catch (Exception ignored) {
        }
        return TroubleshootingLog.render(AmityConfig.APP_VERSION, code, System.currentTimeMillis(),
                TroubleshootingLog.section("Device", deviceSection()),
                TroubleshootingLog.section("Rootfs and proot files", rootfsSection()),
                TroubleshootingLog.section("Install status", installSection()),
                TroubleshootingLog.section("Phosh desktop", desktopSection()),
                TroubleshootingLog.section("Last console command", consoleSection()));
    }

    /** Writes the copy in the app's external files folder; returns the file or null. */
    private File writeLogCopy(String text) {
        try {
            File dir = getExternalFilesDir("logs");
            if (dir == null) return null;
            if (!dir.isDirectory() && !dir.mkdirs()) return null;
            File f = new File(dir, "amity-log.txt");
            try (FileOutputStream out = new FileOutputStream(f)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
            }
            return f;
        } catch (Exception e) {
            return null;
        }
    }

    private void saveLog() {
        logButton.setEnabled(false);
        logButton.setText("Collecting log…");
        Thread t = new Thread(() -> {
            final String text = buildLogText();
            final File copy = writeLogCopy(text);
            handler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                logButton.setEnabled(true);
                logButton.setText("Save log file…");
                pendingLog = text;
                if (copy != null) {
                    logStatus.setText("Copy kept at " + copy.getAbsolutePath());
                    logStatus.setVisibility(View.VISIBLE);
                }
                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("text/plain");
                i.putExtra(Intent.EXTRA_TITLE, "amity-log-" + AmityConfig.APP_VERSION + ".txt");
                try {
                    startActivityForResult(i, REQ_SAVE_LOG);
                } catch (ActivityNotFoundException e) {
                    pendingLog = null;
                    Toast.makeText(MainActivity.this, copy != null
                            ? "No file picker on this device. Log kept at " + copy.getAbsolutePath()
                            : "No file picker on this device.", Toast.LENGTH_LONG).show();
                }
            });
        }, "amity-log");
        t.setDaemon(true);
        t.start();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_SAVE_LOG) return;
        final String text = pendingLog;
        pendingLog = null;
        if (resultCode != RESULT_OK || data == null || data.getData() == null || text == null) return;
        final Uri uri = data.getData();
        Thread t = new Thread(() -> {
            boolean ok = false;
            String err = "";
            try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                if (out == null) throw new java.io.IOException("the file could not be opened for writing");
                out.write(text.getBytes(StandardCharsets.UTF_8));
                ok = true;
            } catch (Exception e) {
                err = String.valueOf(e.getMessage());
            }
            final boolean okf = ok;
            final String errf = err;
            handler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                Toast.makeText(this, okf ? "Log saved" : "Could not save log: " + errf, Toast.LENGTH_LONG).show();
            });
        }, "amity-log-save");
        t.setDaemon(true);
        t.start();
    }

    // ---- Device --------------------------------------------------------------------------

    private void refreshDevice() {
        lastDeviceRefresh = System.currentTimeMillis();
        report = DeviceReport.collect(this);
        deviceRows.removeAllViews();
        List<String> blockers = report.blockers();
        List<String> warnings = report.warnings();
        if (!blockers.isEmpty()) {
            deviceSummary.setText("NOT READY");
            deviceSummary.setTextColor(Ui.ERR);
        } else if (!warnings.isEmpty()) {
            deviceSummary.setText("USABLE WITH WARNINGS");
            deviceSummary.setTextColor(Ui.WARN);
        } else {
            deviceSummary.setText("READY");
            deviceSummary.setTextColor(Ui.OK);
        }
        deviceRows.addView(Ui.kv(this, "ABI", report.primaryAbi, report.arm64 ? Ui.OK : Ui.ERR));
        deviceRows.addView(Ui.kv(this, "Android", report.androidRelease + "  (API " + report.sdk + ")", Ui.TEXT));
        deviceRows.addView(Ui.kv(this, "Memory", report.ramLabel(), Ui.TEXT));
        deviceRows.addView(Ui.kv(this, "App storage", report.storageLabel(),
                (!report.installed && report.freeStorageBytes < AmityConfig.MIN_FREE_BYTES) ? Ui.WARN : Ui.TEXT));
        deviceRows.addView(Ui.kv(this, "CPU", report.cores + " logical cores", Ui.TEXT));
        deviceRows.addView(Ui.kv(this, "Page size", report.pageSizeKb + " KB", Ui.TEXT));

        StringBuilder msg = new StringBuilder();
        for (String b : blockers) msg.append("Blocker: ").append(b).append('\n');
        for (String w : warnings) msg.append("• ").append(w).append('\n');
        if (msg.length() == 0) {
            deviceWarnings.setVisibility(View.GONE);
        } else {
            deviceWarnings.setVisibility(View.VISIBLE);
            deviceWarnings.setText(msg.toString().trim());
        }
    }

    // ---- Setup card state ----------------------------------------------------------------

    private void refreshUi() {
        Setup.State s = Setup.snapshot();
        boolean installed = fs.isInstalled();
        boolean settingUp = s.status == Setup.RUNNING;

        int dotColor;
        String title;
        String detail;
        boolean showProgress = false;
        boolean indeterminate = false;
        int permille = 0;
        String error = null;

        if (settingUp) {
            dotColor = Ui.TEAL;
            if ("download".equals(s.phase) && s.total > 0) {
                title = "Downloading Arch Linux ARM";
                int pct = (int) Math.min(100, Math.round(s.done * 100.0 / s.total));
                detail = fmtBytes(s.done) + " of " + fmtBytes(s.total) + "  ·  " + pct + "%";
                permille = (int) Math.min(1000, s.done * 1000 / s.total);
                showProgress = true;
            } else if ("extract".equals(s.phase)) {
                title = "Unpacking Arch Linux ARM";
                detail = s.message;
                showProgress = true;
                indeterminate = true;
            } else if ("verify".equals(s.phase)) {
                title = "Verifying download";
                detail = s.message;
                showProgress = true;
                indeterminate = true;
            } else {
                title = "Preparing setup";
                detail = s.message;
                showProgress = true;
                indeterminate = true;
            }
        } else if (s.status == Setup.ERROR) {
            dotColor = Ui.ERR;
            title = "Setup needs attention";
            detail = "The partial download is kept when possible, so a retry can resume.";
            error = s.message;
        } else if (installed) {
            dotColor = Ui.OK;
            title = "Arch Linux ARM is installed";
            Map<String, String> m = readMarker();
            String files = m.get("files");
            String bytes = m.get("bytes");
            String sizeText = bytes == null ? "" : "  ·  " + fmtBytes(safeLong(bytes)) + " unpacked";
            detail = "ArchLinuxARM-aarch64  ·  proot ready" + (files == null ? "" : "  ·  " + files + " files")
                    + sizeText;
        } else {
            dotColor = Ui.FAINT;
            title = "Not installed yet";
            detail = "829 MB download from an Arch Linux ARM mirror  ·  SHA-256 verified on device";
        }

        statusDot.setTextColor(dotColor);
        statusTitle.setText(title);
        statusDetail.setText(detail);
        progress.setVisibility(showProgress ? View.VISIBLE : View.GONE);
        progress.setIndeterminate(indeterminate);
        if (showProgress && !indeterminate) progress.setProgress(permille);
        if (error != null) {
            setupError.setVisibility(View.VISIBLE);
            setupError.setText(error);
        } else {
            setupError.setVisibility(View.GONE);
        }

        if (settingUp) {
            primaryButton.setText("Setting up…");
            primaryButton.setEnabled(false);
        } else {
            primaryButton.setEnabled(true);
            if (installed) primaryButton.setText("Open Arch console");
            else primaryButton.setText(s.status == Setup.ERROR ? "Retry setup" : "Set up Arch Linux ARM");
        }
        boolean showSecondary = installed && !settingUp && s.status != Setup.ERROR;
        secondaryButton.setVisibility(showSecondary ? View.VISIBLE : View.GONE);

        refreshDesktop();
    }

    /** Updates the Phosh desktop card from the static install and session state. */
    private void refreshDesktop() {
        Desktop.Install.Snapshot d = Desktop.Install.snapshot();
        Desktop.State s = Desktop.snapshot();
        boolean baseInstalled = fs.isInstalled();
        boolean desktopInstalled = Desktop.isInstalled(fs);
        boolean installing = d.status == Desktop.Install.RUNNING;

        int dotColor;
        String title;
        String detail;
        String error = null;

        if (installing) {
            dotColor = Ui.TEAL;
            title = "Installing Phosh desktop";
            detail = d.message == null || d.message.isEmpty()
                    ? "Updating Arch Linux ARM and installing desktop packages…" : d.message;
        } else if (d.status == Desktop.Install.ERROR) {
            dotColor = Ui.ERR;
            title = "Phosh install needs attention";
            detail = "Retrying resumes from packages already downloaded; they stay in pacman's cache.";
            error = d.message;
        } else if (desktopInstalled) {
            if (s.running) {
                dotColor = Ui.TEAL;
                title = "Phosh desktop is running";
                detail = "Software-rendered in the background. Tap Open desktop to view it, or stop it "
                        + "when you are done to save battery.";
            } else if (s.startedAt > 0 && s.exitCode != 0) {
                dotColor = Ui.WARN;
                title = "Phosh desktop is installed";
                detail = "The last session exited with code " + s.exitCode + ". Open it again to retry; "
                        + "Save log file below shows why it stopped.";
            } else {
                dotColor = Ui.OK;
                title = "Phosh desktop is installed";
                detail = "Open it when you want the GNOME phone shell. It keeps running until you tap "
                        + "Stop or Android ends the app.";
            }
        } else if (!baseInstalled) {
            dotColor = Ui.FAINT;
            title = "Arch Linux ARM is needed first";
            detail = "Set up Arch Linux ARM above, then install the Phosh desktop here.";
        } else {
            dotColor = Ui.FAINT;
            title = "Not installed yet";
            detail = "About 525 packages  ·  ~520 MB download  ·  ~2.7 GB on disk  ·  needs 5 GB free";
        }

        desktopDot.setTextColor(dotColor);
        desktopTitle.setText(title);
        desktopDetail.setText(detail);
        desktopProgress.setVisibility(installing ? View.VISIBLE : View.GONE);
        if (error != null) {
            desktopError.setVisibility(View.VISIBLE);
            desktopError.setText(error);
        } else {
            desktopError.setVisibility(View.GONE);
        }

        if (installing) {
            desktopButton.setText("Installing Phosh…");
            desktopButton.setEnabled(false);
        } else if (!baseInstalled) {
            desktopButton.setText("Set up Arch Linux ARM first");
            desktopButton.setEnabled(false);
        } else if (desktopInstalled) {
            desktopButton.setText("Open Phosh desktop");
            desktopButton.setEnabled(true);
        } else if (d.status == Desktop.Install.ERROR) {
            desktopButton.setText("Retry Phosh install");
            desktopButton.setEnabled(true);
        } else {
            desktopButton.setText("Install Phosh desktop");
            desktopButton.setEnabled(true);
        }

        desktopStopButton.setVisibility(s.running ? View.VISIBLE : View.GONE);
        desktopStopButton.setEnabled(s.running);
    }

    private static long safeLong(String s) {
        try {
            return Long.parseLong(s);
        } catch (Exception e) {
            return 0L;
        }
    }

    private static String fmtBytes(long bytes) {
        if (bytes <= 0) return "0 MB";
        double gb = bytes / (1024.0 * 1024.0 * 1024.0);
        if (gb >= 1.0) return String.format(Locale.US, "%.2f GB", gb);
        return String.format(Locale.US, "%.0f MB", bytes / (1024.0 * 1024.0));
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, url, Toast.LENGTH_LONG).show();
        }
    }
}
