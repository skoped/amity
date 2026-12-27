package com.amity.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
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
import com.amity.app.core.DeviceReport;
import com.amity.app.core.GateCheck;
import com.amity.app.core.ImageStore;
import com.amity.app.core.Setup;
import com.amity.app.core.Vm;
import com.amity.app.core.VmSettings;
import com.amity.app.ui.Ui;

import java.io.File;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {

    private TextView statusDot;
    private TextView statusTitle;
    private TextView statusDetail;
    private TextView setupError;
    private ProgressBar progress;
    private Button primaryButton;
    private Button secondaryButton;
    private Button memoryButton;
    private Button displayButton;
    private LinearLayout deviceRows;
    private TextView deviceSummary;
    private TextView deviceWarnings;
    private Button gateButton;
    private TextView gateStatus;
    private TextView gateDetail;
    private TextView gateOutput;
    private boolean gateRunning;
    private TextView footer;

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
        content.setPadding(Ui.dp(this, 20), Ui.dp(this, 18), Ui.dp(this, 20), Ui.dp(this, 34));
        scroll.addView(content, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));

        content.addView(buildHeader());
        content.addView(buildSetupCard(), Ui.lpMatchTop(18, this));
        content.addView(buildDeviceCard(), Ui.lpMatchTop(14, this));
        content.addView(buildGateCard(), Ui.lpMatchTop(14, this));
        content.addView(buildVmCard(), Ui.lpMatchTop(14, this));
        content.addView(buildRealityCard(), Ui.lpMatchTop(14, this));
        content.addView(buildLinksCard(), Ui.lpMatchTop(14, this));

        footer = Ui.text(this,
                "Amity " + AmityConfig.APP_VERSION + " · open source under GPL-2.0\n"
                        + "OpenHarmony image: " + AmityConfig.OHOS_REPO + " " + AmityConfig.OHOS_RELEASE + "\n"
                        + "QEMU engine: " + AmityConfig.ENGINE_REPO + " " + AmityConfig.ENGINE_TAG,
                11.5f, Ui.FAINT, false);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(0, Ui.dp(this, 20), 0, 0);
        content.addView(footer, Ui.lpMatch());

        setContentView(root);
        if (Build.VERSION.SDK_INT >= 30) {
            // Must come after setContentView(): the controller belongs to the window's decor
            // view, which does not exist before the content is set. Calling it earlier threw
            // a NullPointerException in PhoneWindow.getInsetsController() and killed the app
            // on launch (API 30+), which is why 0.1.0-alpha.1 and 0.2.0-alpha.1 never opened.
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
        TextView alpha = Ui.pill(this, "ALPHA", Ui.WARN, 0xFF2B2418, 0xFF5B4526);
        top.addView(alpha);
        h.addView(top);

        TextView title = Ui.text(this, "OpenHarmony\non Android", 35, Ui.TEXT, true);
        title.setLetterSpacing(-0.02f);
        title.setLineSpacing(Ui.dp(this, -1), 0.95f);
        h.addView(title, Ui.lpMatchTop(14, this));

        TextView sub = Ui.text(this,
                "A virtual OpenHarmony phone inside an ordinary Android app. "
                        + "The system image is pulled from GitHub and verified on your device.",
                14.5f, Ui.MUTED, false);
        h.addView(sub, Ui.lpMatchTop(10, this));

        TextView badge = Ui.pill(this, "DEVELOPER PREVIEW  ·  QEMU VM / TCG  ·  NOT NATIVE", Ui.WARN,
                0xFF2B2418, 0xFF5B4526);
        LinearLayout badgeRow = Ui.horizontal(this);
        badgeRow.addView(badge);
        h.addView(badgeRow, Ui.lpMatchTop(14, this));
        return h;
    }

    private View buildSetupCard() {
        LinearLayout card = Ui.card(this);
        card.addView(Ui.eyebrow(this, "OpenHarmony 7.0  ·  arm64  ·  phone image", Ui.ACCENT));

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
        statusTitle = Ui.text(this, "Checking…", 19, Ui.TEXT, true);
        statusDetail = Ui.text(this, "", 13.5f, Ui.MUTED, false);
        statusText.addView(statusTitle);
        statusText.addView(statusDetail, Ui.lpMatchTop(3, this));
        statusRow.addView(statusText, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(statusRow, Ui.lpMatchTop(10, this));

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        progress.setProgressTintList(ColorStateList.valueOf(Ui.TEAL));
        progress.setProgressBackgroundTintList(ColorStateList.valueOf(Ui.BORDER));
        progress.setVisibility(View.GONE);
        card.addView(progress, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 8)) {{
            topMargin = Ui.dp(MainActivity.this, 14);
        }});

        setupError = Ui.text(this, "", 13, Ui.ERR, false);
        setupError.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
        setupError.setBackground(Ui.stroke(Ui.ERR_BG, 0xFF643044, this, 12));
        setupError.setVisibility(View.GONE);
        card.addView(setupError, Ui.lpMatchTop(12, this));

        primaryButton = Ui.button(this, "Set up OpenHarmony", true);
        primaryButton.setOnClickListener(v -> onPrimary());
        card.addView(primaryButton, Ui.lpMatchTop(14, this));

        secondaryButton = Ui.button(this, "Reinstall image", false);
        secondaryButton.setOnClickListener(v -> confirmReinstall());
        secondaryButton.setVisibility(View.GONE);
        card.addView(secondaryButton, Ui.lpMatchTop(9, this));

        TextView note = Ui.text(this,
                "First setup downloads 1.06 GB from GitHub and checks it against a pinned SHA-256. "
                        + "Keep at least 6 GB free. The partial download resumes if you lose connection.",
                12, Ui.FAINT, false);
        card.addView(note, Ui.lpMatchTop(11, this));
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
        deviceWarnings.setBackground(Ui.stroke(0xFF2B2418, 0xFF5B4526, this, 12));
        deviceWarnings.setVisibility(View.GONE);
        card.addView(deviceWarnings, Ui.lpMatchTop(10, this));
        return card;
    }

    private View buildGateCard() {
        LinearLayout card = Ui.card(this);
        card.addView(Ui.eyebrow(this, "Native route  ·  M0 gate probe", Ui.TEAL));
        card.addView(Ui.text(this, "Syscall gate check", 19, Ui.TEXT, true), Ui.lpMatchTop(8, this));

        TextView body = Ui.text(this,
                "Tests the mechanism behind the native-execution research (the iDroid / Droidmony approach): "
                        + "Amity starts a tiny arm64 probe as its own child process. The probe installs a seccomp "
                        + "filter that traps its own syscalls, catches the trap, and passes each call on. If that "
                        + "works here, an ordinary app sandbox can host a syscall shim.\n\n"
                        + "This does not run OpenHarmony and does not change the virtual machine.",
                13.5f, Ui.MUTED, false);
        card.addView(body, Ui.lpMatchTop(9, this));

        gateButton = Ui.button(this, "Run gate check", true);
        gateButton.setOnClickListener(v -> runGateCheck());
        card.addView(gateButton, Ui.lpMatchTop(14, this));

        gateStatus = Ui.text(this, "", 15, Ui.TEXT, true);
        gateStatus.setVisibility(View.GONE);
        card.addView(gateStatus, Ui.lpMatchTop(12, this));

        gateDetail = Ui.text(this, "", 12.5f, Ui.MUTED, false);
        gateDetail.setVisibility(View.GONE);
        card.addView(gateDetail, Ui.lpMatchTop(4, this));

        gateOutput = Ui.text(this, "", 11.5f, Ui.MUTED, false);
        gateOutput.setTypeface(Typeface.MONOSPACE);
        gateOutput.setLineSpacing(Ui.dp(this, 2), 1.08f);
        gateOutput.setTextIsSelectable(true);
        gateOutput.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
        gateOutput.setBackground(Ui.stroke(Ui.BG_DEEP, Ui.BORDER, this, 12));
        gateOutput.setVisibility(View.GONE);
        card.addView(gateOutput, Ui.lpMatchTop(10, this));
        return card;
    }

    private View buildVmCard() {
        LinearLayout card = Ui.card(this);
        card.addView(Ui.eyebrow(this, "Virtual machine", Ui.ACCENT));
        card.addView(Ui.text(this, "Resources", 19, Ui.TEXT, true), Ui.lpMatchTop(8, this));

        memoryButton = Ui.button(this, "Memory", false);
        memoryButton.setOnClickListener(v -> cycleMemory());
        card.addView(memoryButton, Ui.lpMatchTop(12, this));

        displayButton = Ui.button(this, "Display", false);
        displayButton.setOnClickListener(v -> cycleResolution());
        card.addView(displayButton, Ui.lpMatchTop(9, this));

        TextView note = Ui.text(this,
                "QEMU " + AmityConfig.QEMU_VERSION + " is bundled in the APK. Changes apply on the next boot. "
                        + "Use 3 GB or less on 8 GB phones; pick 4 GB only if Android has plenty of free RAM.",
                12, Ui.FAINT, false);
        card.addView(note, Ui.lpMatchTop(10, this));
        return card;
    }

    private View buildRealityCard() {
        LinearLayout card = Ui.card(this);
        card.addView(Ui.eyebrow(this, "What this is — and isn't", Ui.WARN));
        TextView body = Ui.text(this,
                "• OpenHarmony boots inside a QEMU virtual machine using TCG software emulation. "
                        + "It does not run on your phone's kernel or hardware directly.\n\n"
                        + "• No root, flashing or Android changes. The image lives in Amity's private storage.\n\n"
                        + "• TCG is slow: expect a long first boot and a laggy desktop. Audio, GPU acceleration, "
                        + "camera, sensors and Wi-Fi bridging are not implemented in this alpha.\n\n"
                        + "• Native execution is researched but not implemented. The gate check above only tests the "
                        + "syscall-shim mechanism (the iDroid / Droidmony approach) inside Amity's own sandbox; it "
                        + "does not run OpenHarmony natively.",
                13.5f, Ui.MUTED, false);
        card.addView(body, Ui.lpMatchTop(9, this));
        return card;
    }

    private View buildLinksCard() {
        LinearLayout card = Ui.card(this);
        card.addView(Ui.eyebrow(this, "Upstream", Ui.ACCENT));

        LinearLayout row = Ui.horizontal(this);
        Button ohos = Ui.button(this, "Image releases", false);
        ohos.setOnClickListener(v -> openUrl(AmityConfig.OHOS_RELEASE_PAGE));
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp1.rightMargin = Ui.dp(this, 5);
        row.addView(ohos, lp1);
        Button qemu = Ui.button(this, "QEMU engine", false);
        qemu.setOnClickListener(v -> openUrl("https://github.com/" + AmityConfig.ENGINE_REPO + "/releases/tag/" + AmityConfig.ENGINE_TAG));
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp2.leftMargin = Ui.dp(this, 5);
        row.addView(qemu, lp2);
        card.addView(row, Ui.lpMatchTop(10, this));

        TextView lic = Ui.text(this,
                "Amity is free software under GPL-2.0. The bundled QEMU engine is GPL-2.0 software by its "
                        + "respective authors; source and build scripts are linked in NOTICE.md.",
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

    private void onPrimary() {
        Setup.State s = Setup.snapshot();
        Vm.State vm = Vm.snapshot();
        if (s.status == Setup.RUNNING) return;
        if (vm.running) {
            startActivity(new Intent(this, VmActivity.class));
            return;
        }
        if (!report.arm64) {
            Toast.makeText(this, "This APK only supports arm64-v8a phones.", Toast.LENGTH_LONG).show();
            return;
        }
        requestNotificationOnce();
        if (ImageStore.isInstalled(this)) {
            Intent i = new Intent(this, VmService.class).setAction(VmService.ACTION_START);
            startForegroundService(i);
            startActivity(new Intent(this, VmActivity.class));
        } else {
            startSetup();
        }
    }

    private void startSetup() {
        Intent i = new Intent(this, SetupService.class).setAction(SetupService.ACTION_SETUP);
        startForegroundService(i);
    }

    private void confirmReinstall() {
        if (Vm.snapshot().running || Setup.snapshot().status == Setup.RUNNING) return;
        new AlertDialog.Builder(this)
                .setTitle("Reinstall OpenHarmony image?")
                .setMessage("This removes the unpacked OpenHarmony image and anything stored inside OpenHarmony. "
                        + "Your Android apps and files are untouched. The 1.06 GB image is downloaded again. "
                        + "If a VM is still shutting down, stop it first.")
                .setPositiveButton("Reinstall", (d, w) -> {
                    Setup.reset();
                    ImageStore.deleteRecursively(ImageStore.imageDir(this));
                    ImageStore.deleteRecursively(ImageStore.stagingDir(this));
                    ImageStore.deleteRecursively(ImageStore.archivePart(this));
                    startSetup();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void cycleMemory() {
        if (Vm.snapshot().running) {
            Toast.makeText(this, "Stop the VM before changing resources.", Toast.LENGTH_SHORT).show();
            return;
        }
        int cur = VmSettings.memoryPref(this);
        int next;
        if (cur == 0) next = 2048;
        else if (cur == 2048) next = 3072;
        else if (cur == 3072) next = 4096;
        else next = 0;
        VmSettings.setMemoryPref(this, next);
        refreshUi();
    }

    private void cycleResolution() {
        if (Vm.snapshot().running) {
            Toast.makeText(this, "Stop the VM before changing resources.", Toast.LENGTH_SHORT).show();
            return;
        }
        VmSettings.setResolutionIndex(this, (VmSettings.resolutionIndex(this) + 1) % VmSettings.RESOLUTIONS.length);
        refreshUi();
    }

    private void runGateCheck() {
        if (gateRunning) return;
        gateRunning = true;
        gateButton.setEnabled(false);
        gateButton.setText("Running gate check…");
        gateStatus.setVisibility(View.GONE);
        gateDetail.setVisibility(View.GONE);
        gateOutput.setVisibility(View.GONE);

        final File binary = GateCheck.probeBinary(new File(getApplicationInfo().nativeLibraryDir));
        final File workDir = getCacheDir();
        final int parentPid = android.os.Process.myPid();
        Thread t = new Thread(() -> {
            final GateCheck.Result result = GateCheck.run(binary, workDir);
            handler.post(() -> showGateResult(result, parentPid));
        }, "ohgate");
        t.setDaemon(true);
        t.start();
    }

    private void showGateResult(GateCheck.Result result, int parentPid) {
        if (isFinishing() || isDestroyed()) return;
        gateRunning = false;
        gateButton.setEnabled(true);
        gateButton.setText("Run gate check again");

        int color;
        String detail;
        switch (result.verdict) {
            case WORKS:
                color = Ui.OK;
                detail = "Exit code 0  ·  ran as a child of Amity (pid " + parentPid
                        + "), inside the same sandbox as the app";
                break;
            case REFUSED:
                color = Ui.ERR;
                detail = result.exitCode == GateCheck.EXIT_GATE_REFUSED
                        ? "Exit code 2  ·  the sandbox refused the probe's seccomp filter, or the probe could not install its SIGSYS handler"
                        : "Exit code " + result.exitCode + "  ·  the child was killed by SIGSYS (signal 31): the trap could not be handled";
                break;
            case MISSING:
                color = Ui.WARN;
                detail = GateCheck.PROBE_LIB + " was not found in " + getApplicationInfo().nativeLibraryDir
                        + ". This build was packaged without the probe.";
                break;
            case TIMEOUT:
                color = Ui.WARN;
                detail = "No result after " + GateCheck.TIMEOUT_SECONDS + " seconds; the probe was stopped.";
                break;
            default:
                color = Ui.ERR;
                detail = result.exitCode >= 0
                        ? "Exit code " + result.exitCode + "  ·  the probe ran but a check failed"
                        : "The probe process could not be started";
                break;
        }
        gateStatus.setText(result.headline());
        gateStatus.setTextColor(color);
        gateStatus.setVisibility(View.VISIBLE);
        gateDetail.setText(detail);
        gateDetail.setVisibility(View.VISIBLE);

        String out = result.output == null ? "" : result.output.trim();
        if (out.isEmpty()) {
            gateOutput.setVisibility(View.GONE);
        } else {
            gateOutput.setText(out);
            gateOutput.setVisibility(View.VISIBLE);
        }
    }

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
        deviceRows.addView(Ui.kv(this, "Memory", report.ramLabel(), report.totalRamMb >= 5600 ? Ui.TEXT : Ui.WARN));
        deviceRows.addView(Ui.kv(this, "App storage", report.storageLabel(),
                (!report.installed && report.freeStorageBytes < AmityConfig.MIN_FREE_BYTES) ? Ui.WARN : Ui.TEXT));
        deviceRows.addView(Ui.kv(this, "CPU", report.cores + " logical cores", Ui.TEXT));
        deviceRows.addView(Ui.kv(this, "Acceleration", "None · QEMU TCG software emulation", Ui.TEXT));
        deviceRows.addView(Ui.kv(this, "Page size", report.pageSizeKb + " KB", Ui.TEXT));
        deviceRows.addView(Ui.kv(this, "Phantom killer", report.phantomLabel(),
                (report.phantomKill != null && report.phantomKill == 1) ? Ui.WARN : Ui.TEXT));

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

    private void refreshUi() {
        Setup.State s = Setup.snapshot();
        Vm.State vm = Vm.snapshot();
        boolean installed = ImageStore.isInstalled(this);
        boolean running = vm.running;
        boolean settingUp = s.status == Setup.RUNNING;

        // Setup card state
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
                title = "Downloading OpenHarmony";
                int pct = (int) Math.min(100, Math.round(s.done * 100.0 / s.total));
                detail = fmtBytes(s.done) + " of " + fmtBytes(s.total) + "  ·  " + pct + "%";
                permille = (int) Math.min(1000, s.done * 1000 / s.total);
                showProgress = true;
            } else if ("extract".equals(s.phase)) {
                title = "Unpacking OpenHarmony";
                detail = s.message;
                showProgress = true;
                indeterminate = true;
            } else {
                title = "verify".equals(s.phase) ? "Verifying download" : "Preparing setup";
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
            title = "OpenHarmony is installed";
            String bytes = ImageStore.readMarker(this).get("uncompressedBytes");
            String sizeText = bytes == null ? "" : "  ·  " + fmtBytes(safeLong(bytes)) + " unpacked";
            detail = AmityConfig.OHOS_RELEASE + "  ·  arm64  ·  phone" + sizeText;
        } else {
            dotColor = Ui.FAINT;
            title = "Not installed yet";
            detail = "1.06 GB download from GitHub  ·  SHA-256 verified on device";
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

        // Primary / secondary buttons
        if (settingUp) {
            primaryButton.setText("Setting up…");
            primaryButton.setEnabled(false);
        } else {
            primaryButton.setEnabled(true);
            if (running) primaryButton.setText("Open OpenHarmony display");
            else if (installed) primaryButton.setText("Boot OpenHarmony");
            else primaryButton.setText(s.status == Setup.ERROR ? "Retry setup" : "Set up OpenHarmony");
        }
        boolean showSecondary = installed && !running && !settingUp && s.status != Setup.ERROR;
        secondaryButton.setVisibility(showSecondary ? View.VISIBLE : View.GONE);

        // VM settings buttons
        memoryButton.setText("Memory  ·  " + VmSettings.memoryLabel(this));
        displayButton.setText("Display  ·  " + VmSettings.resolutionLabel(this) + "  (" + VmSettings.cpus() + " vCPU)");
        memoryButton.setEnabled(!running);
        displayButton.setEnabled(!running);

        if (running) {
            statusDot.setTextColor(Ui.OK);
            statusTitle.setText("OpenHarmony is running");
            statusDetail.setText("PID " + vm.pid + "  ·  QEMU foreground service active");
            progress.setVisibility(View.GONE);
        }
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
