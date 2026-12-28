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
import com.amity.app.core.NativeBackend;
import com.amity.app.core.NativeGuest;
import com.amity.app.core.Setup;
import com.amity.app.core.TroubleshootingLog;
import com.amity.app.core.Vm;
import com.amity.app.core.VmSettings;
import com.amity.app.ui.Ui;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;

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
    private Button cpuButton;
    private LinearLayout deviceRows;
    private TextView deviceSummary;
    private TextView deviceWarnings;
    private Button gateButton;
    private TextView gateStatus;
    private TextView gateDetail;
    private TextView gateOutput;
    private boolean gateRunning;
    private Button nativeButton;
    private Button consoleButton;
    private TextView nativeStatus;
    private TextView nativeDetail;
    private TextView nativeOutput;
    private boolean nativeRunning;
    private Button logButton;
    private TextView logStatus;
    /** Log text waiting for the user to pick a destination in the system file picker. */
    private String pendingLog;
    private TextView footer;

    private static final int REQ_SAVE_LOG = 4107;
    private static final String PREFS = "amity_troubleshooting";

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
        content.addView(buildDeviceCard(), Ui.lpMatchTop(16, this));
        content.addView(buildNativeCard(), Ui.lpMatchTop(16, this));
        content.addView(buildVmCard(), Ui.lpMatchTop(16, this));
        content.addView(buildGateCard(), Ui.lpMatchTop(16, this));
        content.addView(buildRealityCard(), Ui.lpMatchTop(16, this));
        content.addView(buildLogCard(), Ui.lpMatchTop(16, this));
        content.addView(buildLinksCard(), Ui.lpMatchTop(16, this));

        footer = Ui.text(this,
                "Amity " + AmityConfig.APP_VERSION + " · open source under GPL-2.0\n"
                        + "OpenHarmony image: " + AmityConfig.OHOS_REPO + " " + AmityConfig.OHOS_RELEASE + "\n"
                        + "QEMU engine: " + AmityConfig.ENGINE_REPO + " " + AmityConfig.ENGINE_TAG,
                11.5f, Ui.FAINT, false);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(0, Ui.dp(this, 20), 0, 0);
        content.addView(footer, Ui.lpMatch());

        setContentView(root);
        Ui.animateIn(content);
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
        TextView alpha = Ui.pill(this, "ALPHA", Ui.ON_ACCENT_CONTAINER, Ui.ACCENT_CONTAINER, 0);
        top.addView(alpha);
        h.addView(top);

        TextView title = Ui.display(this, "OpenHarmony\non Android", Ui.TEXT);
        h.addView(title, Ui.lpMatchTop(18, this));

        TextView sub = Ui.text(this,
                "A native shell engine running OpenHarmony programs straight from the image on your phone's CPU — "
                        + "and a QEMU virtual machine for the full OpenHarmony desktop.",
                15, Ui.MUTED, false);
        h.addView(sub, Ui.lpMatchTop(12, this));

        // Two separate engine chips: what is native today, and what still needs the VM.
        LinearLayout nativeChip = Ui.horizontal(this);
        nativeChip.addView(Ui.pill(this, "NATIVE ENGINE  ·  CONSOLE  ·  M2 GROUNDWORK",
                Ui.ACCENT, Ui.ACCENT_SOFT, 0));
        h.addView(nativeChip, Ui.lpMatchTop(16, this));

        LinearLayout vmChip = Ui.horizontal(this);
        vmChip.addView(Ui.pill(this, "FULL DESKTOP  ·  QEMU VM / TCG  ·  NOT NATIVE",
                Ui.WARN, Ui.WARN_BG, Ui.WARN_BORDER));
        h.addView(vmChip, Ui.lpMatchTop(8, this));
        return h;
    }

    private View buildSetupCard() {
        LinearLayout card = Ui.hero(this);
        card.addView(Ui.eyebrow(this, "OpenHarmony 7.0  ·  arm64  ·  phone image", Ui.ON_HERO_MUTED));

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
        card.addView(progress, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 8)) {{
            topMargin = Ui.dp(MainActivity.this, 14);
        }});

        setupError = Ui.text(this, "", 13, Ui.ERR, false);
        setupError.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
        setupError.setBackground(Ui.stroke(Ui.ERR_BG, Ui.ERR_BORDER, this, 18));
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
                12, Ui.ON_HERO_MUTED, false);
        card.addView(note, Ui.lpMatchTop(12, this));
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

    private View buildGateCard() {
        LinearLayout card = Ui.card(this);
        card.addView(Ui.eyebrow(this, "Native route  ·  M0 gate probe", Ui.TEAL));
        card.addView(Ui.headline(this, "Syscall gate check", Ui.TEXT), Ui.lpMatchTop(8, this));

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
        gateOutput.setTextColor(Ui.CODE_TEXT);
        gateOutput.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12));
        gateOutput.setBackground(Ui.stroke(Ui.CODE_BG, Ui.CODE_BORDER, this, 16));
        gateOutput.setVisibility(View.GONE);
        card.addView(gateOutput, Ui.lpMatchTop(10, this));
        return card;
    }

    private View buildNativeCard() {
        LinearLayout card = Ui.card(this);
        card.addView(Ui.eyebrow(this, "Native engine  ·  M1 test + M2 groundwork", Ui.TEAL));
        card.addView(Ui.headline(this, "Run OpenHarmony programs\nwithout the VM", Ui.TEXT), Ui.lpMatchTop(8, this));

        TextView body = Ui.text(this,
                "The native backend starts unmodified OpenHarmony programs from system.img directly on the phone's "
                        + "CPU. A shim maps the program and musl loader into memory and answers system calls through a "
                        + "seccomp trap; missing shared libraries are read out of the image recursively (ELF DT_NEEDED).\n\n"
                        + "Open the console to run the shell, iptables or resize2fs and see their output. It runs one guest program per "
                        + "invocation: OpenHarmony's init, services, desktop and apps do not run natively yet — those still "
                        + "need the virtual machine below.",
                13.5f, Ui.MUTED, false);
        card.addView(body, Ui.lpMatchTop(10, this));

        consoleButton = Ui.button(this, "Open native console", true);
        consoleButton.setOnClickListener(v -> {
            try {
                startActivity(new Intent(MainActivity.this, NativeActivity.class));
            } catch (ActivityNotFoundException e) {
                Toast.makeText(this, "Native console is missing from this build.", Toast.LENGTH_SHORT).show();
            }
        });
        card.addView(consoleButton, Ui.lpMatchTop(16, this));

        nativeButton = Ui.button(this, "Run the M1 acceptance test", false);
        nativeButton.setOnClickListener(v -> runNativeCheck());
        card.addView(nativeButton, Ui.lpMatchTop(9, this));

        nativeStatus = Ui.text(this, "", 15, Ui.TEXT, true);
        nativeStatus.setVisibility(View.GONE);
        card.addView(nativeStatus, Ui.lpMatchTop(14, this));

        nativeDetail = Ui.text(this, "", 12.5f, Ui.MUTED, false);
        nativeDetail.setVisibility(View.GONE);
        card.addView(nativeDetail, Ui.lpMatchTop(4, this));

        nativeOutput = Ui.text(this, "", 11.5f, Ui.CODE_TEXT, false);
        nativeOutput.setTypeface(Typeface.MONOSPACE);
        nativeOutput.setLineSpacing(Ui.dp(this, 2), 1.08f);
        nativeOutput.setTextIsSelectable(true);
        nativeOutput.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12));
        nativeOutput.setBackground(Ui.stroke(Ui.CODE_BG, Ui.CODE_BORDER, this, 16));
        nativeOutput.setVisibility(View.GONE);
        card.addView(nativeOutput, Ui.lpMatchTop(10, this));
        return card;
    }

    private View buildVmCard() {
        LinearLayout card = Ui.card(this);
        card.addView(Ui.eyebrow(this, "Fallback engine  ·  Virtual machine  ·  QEMU / TCG", Ui.ACCENT));
        card.addView(Ui.headline(this, "Desktop VM resources", Ui.TEXT), Ui.lpMatchTop(8, this));

        memoryButton = Ui.button(this, "Memory", false);
        memoryButton.setOnClickListener(v -> cycleMemory());
        card.addView(memoryButton, Ui.lpMatchTop(12, this));

        displayButton = Ui.button(this, "Display", false);
        displayButton.setOnClickListener(v -> cycleResolution());
        card.addView(displayButton, Ui.lpMatchTop(9, this));

        cpuButton = Ui.button(this, "CPU cores", false);
        cpuButton.setOnClickListener(v -> cycleCpu());
        card.addView(cpuButton, Ui.lpMatchTop(9, this));

        // Honest status of GPU acceleration: this engine cannot use the phone's GPU at all.
        TextView gpu = Ui.text(this,
                "Graphics  ·  GPU acceleration is not available. QEMU " + AmityConfig.QEMU_VERSION
                        + " here is built without OpenGL/virgl, so the phone's GPU (e.g. Adreno) is not used by the VM; "
                        + "OpenHarmony renders in software inside the emulated CPU.",
                12, Ui.MUTED, false);
        card.addView(gpu, Ui.lpMatchTop(12, this));

        TextView note = Ui.text(this,
                "Changes apply on the next boot. Every boot uses multi-threaded TCG with a 512 MB translation cache "
                        + "and write-back disk caching. More vCPUs help OpenHarmony's many services; a smaller display "
                        + "means fewer pixels for the software renderer. Use 3 GB or less on 8 GB phones; pick 4 GB "
                        + "only if Android has plenty of free RAM.",
                12, Ui.FAINT, false);
        card.addView(note, Ui.lpMatchTop(10, this));
        return card;
    }

    private View buildRealityCard() {
        LinearLayout card = Ui.card(this);
        card.addView(Ui.eyebrow(this, "What this is — and isn't", Ui.WARN));
        TextView body = Ui.text(this,
                "• Two engines live in this app. The native engine runs single OpenHarmony programs directly on "
                        + "the phone's CPU inside Amity's sandbox (no QEMU, no emulation): the shell, and image binaries such "
                        + "as iptables or resize2fs once their libraries are extracted. The VM engine boots the whole OpenHarmony desktop "
                        + "inside QEMU with TCG software emulation.\n\n"
                        + "• Native is at M2 groundwork, not M4: there is no native OpenHarmony boot. init, system services, "
                        + "graphics, apps and starting a guest program from another guest program still need the VM or "
                        + "future work (docs/NATIVE-RUNTIME.md).\n\n"
                        + "• No root, flashing or Android changes. The image and guest root live in Amity's private storage.\n\n"
                        + "• The VM is slow, and the phone's GPU cannot help: the bundled QEMU has no OpenGL/virgl backend, "
                        + "so the Adreno GPU is never used by the VM and there is no GPU switch. Audio, camera, sensors and "
                        + "Wi-Fi bridging are not implemented in this alpha.",
                13.5f, Ui.MUTED, false);
        card.addView(body, Ui.lpMatchTop(9, this));
        return card;
    }

    private View buildLogCard() {
        LinearLayout card = Ui.card(this);
        card.addView(Ui.eyebrow(this, "Troubleshooting", Ui.ACCENT));
        card.addView(Ui.headline(this, "Save a log for a bug report", Ui.TEXT), Ui.lpMatchTop(8, this));

        TextView body = Ui.text(this,
                "Collects the app version, device details, the last gate check and native test (verdict, exit "
                        + "code and full output) and the QEMU log tail into one text file. Nothing is uploaded: "
                        + "you choose where the file goes, and a copy is also kept in Amity's own app folder "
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

    private void cycleCpu() {
        if (Vm.snapshot().running) {
            Toast.makeText(this, "Stop the VM before changing resources.", Toast.LENGTH_SHORT).show();
            return;
        }
        int cur = VmSettings.cpusPref(this);
        int[] choices = VmSettings.CPU_CHOICES;
        int next = choices[0];
        for (int i = 0; i < choices.length; i++) {
            if (choices[i] == cur) {
                next = choices[(i + 1) % choices.length];
                break;
            }
        }
        VmSettings.setCpusPref(this, next);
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
        rememberResult("gate", result.verdict.name(), result.exitCode, result.output);
    }

    private void runNativeCheck() {
        if (nativeRunning) return;
        nativeRunning = true;
        nativeButton.setEnabled(false);
        nativeButton.setText("Running native test…");
        nativeStatus.setVisibility(View.GONE);
        nativeDetail.setVisibility(View.GONE);
        nativeOutput.setVisibility(View.GONE);

        final File shim = NativeGuest.shimBinary(new File(getApplicationInfo().nativeLibraryDir));
        final File root = NativeGuest.guestRoot(this);
        final File image = NativeGuest.systemImage(this);
        final boolean installed = ImageStore.isInstalled(this);
        Thread t = new Thread(() -> {
            NativeGuest.Result result;
            if (!shim.isFile()) {
                result = new NativeGuest.Result(NativeGuest.Verdict.MISSING, -1, "", "");
            } else if (!installed || image == null || !image.isFile()) {
                result = new NativeGuest.Result(NativeGuest.Verdict.NO_GUEST_ROOT, -1, "",
                        installed ? "images/system.img was not found in the installed image"
                                : "OpenHarmony is not installed yet — run Set up OpenHarmony first");
            } else {
                // Reading the guest shell and musl loader out of system.img: a few MB, background only.
                String err = NativeGuest.materialise(image, root, AmityConfig.OHOS_ASSET_SHA256);
                result = err == null ? NativeGuest.run(shim, root)
                        : new NativeGuest.Result(NativeGuest.Verdict.NO_GUEST_ROOT, -1, "", err);
            }
            handler.post(() -> showNativeResult(result));
        }, "ohshim");
        t.setDaemon(true);
        t.start();
    }

    private void showNativeResult(NativeGuest.Result result) {
        if (isFinishing() || isDestroyed()) return;
        nativeRunning = false;
        nativeButton.setEnabled(true);
        nativeButton.setText("Run native test again");

        int color;
        String detail;
        switch (result.verdict) {
            case WORKS:
                color = Ui.OK;
                detail = "Exit code 0  ·  the unmodified OpenHarmony shell printed the line from the shim's guest; "
                        + "no QEMU, no emulation. One guest binary only — not OpenHarmony's services.";
                break;
            case REFUSED:
                color = Ui.ERR;
                detail = result.exitCode == NativeGuest.EXIT_GATE_REFUSED
                        ? "Exit code 4  ·  the sandbox refused seccomp, or the guest root could not be entered"
                        : "Exit code " + result.exitCode + "  ·  the shim was killed by SIGSYS (signal 31): a trapped syscall could not be handled";
                break;
            case NO_GUEST_ROOT:
                color = Ui.WARN;
                detail = result.note.isEmpty()
                        ? "The OpenHarmony image is not installed, or its system.img has no /system/bin/sh."
                        : result.note;
                break;
            case MISSING:
                color = Ui.WARN;
                detail = NativeGuest.SHIM_LIB + " was not found in " + getApplicationInfo().nativeLibraryDir
                        + ". This build was packaged without the shim.";
                break;
            case TIMEOUT:
                color = Ui.WARN;
                detail = "No result after " + NativeGuest.TIMEOUT_SECONDS + " seconds; the shim was stopped.";
                break;
            default:
                color = Ui.ERR;
                detail = result.exitCode >= 0
                        ? "Exit code " + result.exitCode + "  ·  the shim ran but the guest did not print \"" + NativeGuest.HELLO_LINE + "\""
                        : "The shim process could not be started";
                break;
        }
        nativeStatus.setText(result.headline());
        nativeStatus.setTextColor(color);
        nativeStatus.setVisibility(View.VISIBLE);
        nativeDetail.setText(detail);
        nativeDetail.setVisibility(View.VISIBLE);

        String out = result.output == null ? "" : result.output.trim();
        if (out.isEmpty()) {
            nativeOutput.setVisibility(View.GONE);
        } else {
            nativeOutput.setText(out);
            nativeOutput.setVisibility(View.VISIBLE);
        }
        rememberResult("native", result.verdict.name(), result.exitCode, result.output);
    }

    // ---- Troubleshooting log -------------------------------------------------------------

    private void rememberResult(String prefix, String verdict, int exitCode, String output) {
        try {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString(prefix + "_verdict", verdict)
                    .putInt(prefix + "_exit", exitCode)
                    .putString(prefix + "_output", output == null ? "" : output)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    private String savedResultSection(String title, String prefix) {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        return TroubleshootingLog.section(title, TroubleshootingLog.result(
                p.getString(prefix + "_verdict", ""), p.getInt(prefix + "_exit", -1),
                p.getString(prefix + "_output", "")));
    }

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
        sb.append("KVM device accessible: ").append(r.kvmAccessible).append('\n');
        sb.append("Phantom killer: ").append(r.phantomLabel()).append('\n');
        for (String b : r.blockers()) sb.append("Blocker: ").append(b).append('\n');
        for (String w : r.warnings()) sb.append("Warning: ").append(w).append('\n');
        return sb.toString();
    }

    private String imageSection() {
        StringBuilder sb = new StringBuilder();
        sb.append("Installed: ").append(ImageStore.isInstalled(this)).append('\n');
        sb.append("Pinned release: ").append(AmityConfig.OHOS_RELEASE).append(" / ").append(AmityConfig.OHOS_ASSET).append('\n');
        sb.append("Pinned SHA-256: ").append(AmityConfig.OHOS_ASSET_SHA256).append('\n');
        Map<String, String> m = ImageStore.readMarker(this);
        for (Map.Entry<String, String> e : m.entrySet()) {
            sb.append("marker.").append(e.getKey()).append(" = ").append(e.getValue()).append('\n');
        }
        File shim = NativeGuest.shimBinary(new File(getApplicationInfo().nativeLibraryDir));
        sb.append("Shim: ").append(shim.isFile() ? shim.length() + " bytes" : "missing").append('\n');
        File root = NativeGuest.guestRoot(this);
        sb.append("Native guest root: ").append(root.getAbsolutePath()).append('\n');
        String[] rels = {"system/bin/sh", "system/lib/ld-musl-aarch64.so.1", "system/lib64/libc.so",
                "lib/ld-musl-aarch64.so.1", "lib/libc.so", "lib64/libc.so",
                "etc/ld-musl-aarch64.path", "etc/ld-musl-namespace-aarch64.ini", ".amity-native-root"};
        for (String rel : rels) {
            File f = new File(root, rel);
            sb.append("  ").append(rel).append(": ").append(f.isFile() ? f.length() + " bytes" : "missing").append('\n');
        }
        return sb.toString();
    }

    private String vmSection() {
        Vm.State vm = Vm.snapshot();
        Setup.State s = Setup.snapshot();
        StringBuilder sb = new StringBuilder();
        sb.append("running: ").append(vm.running).append("  pid: ").append(vm.pid)
                .append("  last exit code: ").append(vm.exitCode).append('\n');
        sb.append("setup: status=").append(s.status).append(" phase=").append(s.phase)
                .append(" message=").append(s.message).append('\n');
        String log = Vm.logTail();
        sb.append("--- QEMU log tail (").append(log.length()).append(" chars) ---\n");
        sb.append(log.trim().isEmpty() ? "(no QEMU output captured this session)" : log.trim());
        return sb.toString();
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
                TroubleshootingLog.section("Image and native files", imageSection()),
                savedResultSection("Gate check (M0 probe)", "gate"),
                savedResultSection("Native route (M1, ohshim)", "native"),
                TroubleshootingLog.section("QEMU virtual machine", vmSection()));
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
        displayButton.setText("Display  ·  " + VmSettings.resolutionLabel(this));
        cpuButton.setText("CPU cores  ·  " + VmSettings.cpusLabel(this) + " vCPU");
        memoryButton.setEnabled(!running);
        displayButton.setEnabled(!running);
        cpuButton.setEnabled(!running);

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
