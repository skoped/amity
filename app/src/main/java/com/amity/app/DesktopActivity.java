package com.amity.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.amity.app.core.ArchRootfs;
import com.amity.app.core.Desktop;
import com.amity.app.ui.Ui;
import com.amity.app.ui.VncView;
import com.amity.app.vnc.Keysyms;
import com.amity.app.vnc.Modifiers;
import com.amity.app.vnc.RfbClient;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * Full-screen display for the Phosh desktop. The session (Xvfb, x11vnc, phoc, squeekboard and
 * phosh) lives in {@link DesktopService}; this activity only attaches to its local VNC socket, so
 * pressing Back or leaving the activity does not stop the desktop.
 */
public class DesktopActivity extends Activity {

    private static final int MODE_CONNECTING = 0;
    private static final int MODE_RUNNING = 1;
    private static final int MODE_STOPPING = 2;
    private static final int MODE_ERROR = 3;
    private static final int MODE_STOPPED = 4;

    private static final int ACT_NONE = 0;
    private static final int ACT_STOP = 1;
    private static final int ACT_START = 2;
    private static final int ACT_RETRY = 3;
    private static final int ACT_CLOSE = 4;

    /** How long the first Phosh start may take before the viewer gives up waiting. */
    private static final long CONNECT_TIMEOUT_MS = 180_000L;
    /** How long the service may take to report that the session process was launched. */
    private static final long SERVICE_START_TIMEOUT_MS = 15_000L;

    private ArchRootfs fs;
    private VncView vnc;
    private LinearLayout topContainer;
    private LinearLayout topBar;
    private HorizontalScrollView extraBar;
    private final TextView[] modButtons = new TextView[4];
    private TextView statusLabel;
    private TextView handleButton;
    private TextView touchpadButton;
    private LinearLayout panel;
    private LinearLayout panelButtons;
    private ProgressBar spinner;
    private TextView panelTitle;
    private TextView panelDetail;
    private ScrollView logScroll;
    private TextView logView;
    private Button panelPrimary;
    private Button panelSecondary;

    private final Modifiers mods = new Modifiers();
    private final Handler handler = new Handler(Looper.getMainLooper());

    private volatile RfbClient rfb;
    private Thread connectThread;
    private volatile int generation = 0;
    private volatile boolean destroyed = false;
    private volatile boolean resumed = false;

    private int mode = MODE_CONNECTING;
    private boolean touchpad = false;
    private boolean controlsShown = true;
    private boolean extraShown = false;
    private int primaryAction = ACT_NONE;
    private int secondaryAction = ACT_NONE;
    private String lastLogShown = null;
    private boolean toastShown = false;

    private int topPadBase;
    private int handleMarginBase;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!resumed) return;
            if (panel.getVisibility() == View.VISIBLE) {
                if (mode == MODE_CONNECTING && !Desktop.snapshot().running) {
                    panelDetail.setText("Waiting for the desktop service to start…");
                }
                updateLogView();
            }
            if (mode == MODE_STOPPING && !Desktop.snapshot().running) {
                showStoppedPanel("The desktop session has stopped.");
            }
            handler.postDelayed(this, 500L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.init(this);
        fs = new ArchRootfs(getFilesDir());
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
        } else {
            getWindow().getDecorView().setSystemUiVisibility(immersiveFlags());
        }

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);

        vnc = new VncView(this);
        vnc.setContentDescription("Phosh desktop display");
        vnc.setModifiers(mods);
        mods.setSink((keysym, qnum, down) -> {
            RfbClient c = rfb;
            if (c != null) c.sendScancode(keysym, qnum, down);
        });
        root.addView(vnc, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        buildTopBar(root);
        buildHandle(root);
        buildPanel(root);
        mods.addListener(this::refreshModButtons);
        applyControlVisibility();

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            // In immersive mode the only persistent top inset is usually the display cutout.
            // systemWindowInset* is deprecated on 30+ but still reports cutout-safe insets on
            // every API level this app supports and avoids branching on inset types.
            //noinspection deprecation
            int l = insets.getSystemWindowInsetLeft();
            //noinspection deprecation
            int t = insets.getSystemWindowInsetTop();
            //noinspection deprecation
            int r = insets.getSystemWindowInsetRight();
            topBar.setPadding(topPadBase + l, topPadBase + t, topPadBase + r, topPadBase);
            extraBar.setPadding(topPadBase + l, 0, topPadBase + r, topPadBase);
            FrameLayout.LayoutParams hl = (FrameLayout.LayoutParams) handleButton.getLayoutParams();
            int m = handleMarginBase;
            if (hl.topMargin != m + t || hl.rightMargin != m + r) {
                hl.topMargin = m + t;
                hl.rightMargin = m + r;
                handleButton.setLayoutParams(hl);
            }
            return insets;
        });

        setContentView(root);
        mode = MODE_CONNECTING;
        showConnectingPanel("Starting Phosh…",
                "Launching the Phosh desktop. Rendering is in software, so the first start can "
                        + "take a minute or two.");
    }

    private static int immersiveFlags() {
        return View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
    }

    private void hideSystemBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController ctl = getWindow().getInsetsController();
            if (ctl != null) {
                ctl.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                ctl.hide(WindowInsets.Type.systemBars());
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(immersiveFlags());
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
    }

    // ---- Programmatic UI ----------------------------------------------------

    private void buildTopBar(FrameLayout root) {
        topContainer = new LinearLayout(this);
        topContainer.setOrientation(LinearLayout.VERTICAL);
        topContainer.setBackgroundColor(Ui.withAlpha(Ui.BG, 0xE6));

        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topPadBase = Ui.dp(this, 8);
        topBar.setPadding(topPadBase, topPadBase, topPadBase, topPadBase);

        statusLabel = Ui.text(this, "Connecting…", 13, Ui.TEXT, true);
        statusLabel.setSingleLine(true);
        statusLabel.setEllipsize(TextUtils.TruncateAt.END);
        topBar.addView(statusLabel, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        // Back leaves the viewer; the desktop session keeps running in the background.
        TextView back = control("Back", false);
        back.setContentDescription("Close the desktop viewer");
        back.setOnClickListener(v -> finish());
        addControl(back);

        TextView keys = control("Keys", false);
        keys.setOnClickListener(v -> {
            extraShown = true;
            applyControlVisibility();
            showKeyboard();
        });
        addControl(keys);

        touchpadButton = control("Pad off", false);
        touchpadButton.setOnClickListener(v -> toggleTouchpad());
        addControl(touchpadButton);

        TextView hide = control("Hide", false);
        hide.setOnClickListener(v -> {
            controlsShown = false;
            extraShown = false;
            applyControlVisibility();
        });
        addControl(hide);

        TextView stop = control("Stop", true);
        stop.setOnClickListener(v -> stopDesktop());
        addControl(stop);

        topContainer.addView(topBar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // Extra desktop keys sit under the top bar, above the virtual display. They are
        // shown when "Keys" is tapped (together with the Android soft keyboard), so
        // Esc / Tab / Ctrl / Alt / Shift / Super / arrows stay reachable even while typing.
        extraBar = new HorizontalScrollView(this);
        extraBar.setHorizontalScrollBarEnabled(false);
        extraBar.setFillViewport(false);
        extraBar.setBackgroundColor(0xCC0B1020);
        extraBar.setPadding(topPadBase, 0, topPadBase, topPadBase);
        LinearLayout keysRow = new LinearLayout(this);
        keysRow.setOrientation(LinearLayout.HORIZONTAL);
        keysRow.setGravity(Gravity.CENTER_VERTICAL);
        extraBar.addView(keysRow, new HorizontalScrollView.LayoutParams(
                HorizontalScrollView.LayoutParams.WRAP_CONTENT,
                HorizontalScrollView.LayoutParams.WRAP_CONTENT));

        addExtraKey(keysRow, "Esc", Keysyms.ESCAPE, -1);
        addExtraKey(keysRow, "Tab", Keysyms.TAB, -1);
        addExtraKey(keysRow, "Ctrl", 0, Modifiers.CTRL);
        addExtraKey(keysRow, "Alt", 0, Modifiers.ALT);
        addExtraKey(keysRow, "Shift", 0, Modifiers.SHIFT);
        addExtraKey(keysRow, "Super", 0, Modifiers.WIN);
        addExtraKey(keysRow, "Del", Keysyms.DELETE, -1);
        addExtraKey(keysRow, "Enter", Keysyms.RETURN, -1);
        addExtraKey(keysRow, "←", Keysyms.LEFT, -1);
        addExtraKey(keysRow, "↑", Keysyms.UP, -1);
        addExtraKey(keysRow, "↓", Keysyms.DOWN, -1);
        addExtraKey(keysRow, "→", Keysyms.RIGHT, -1);
        addExtraKey(keysRow, "Home", Keysyms.HOME, -1);
        addExtraKey(keysRow, "End", Keysyms.END, -1);
        addExtraKey(keysRow, "PgUp", Keysyms.PAGE_UP, -1);
        addExtraKey(keysRow, "PgDn", Keysyms.PAGE_DOWN, -1);
        extraBar.setVisibility(View.GONE);
        topContainer.addView(extraBar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.TOP;
        root.addView(topContainer, lp);
        refreshModButtons();
    }

    /** Adds one button to the extra-keys row. modifier &lt; 0 means a one-shot tap key. */
    private void addExtraKey(LinearLayout row, String label, int keysym, int modifier) {
        TextView t = Ui.text(this, label, 12.5f, Ui.TEXT, true);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setPadding(Ui.dp(this, 11), Ui.dp(this, 8), Ui.dp(this, 11), Ui.dp(this, 8));
        t.setMinWidth(Ui.dp(this, 40));
        t.setMinHeight(Ui.dp(this, 38));
        t.setBackground(Ui.stroke(Ui.withAlpha(Ui.SURFACE_2, 0xE6), Ui.BORDER, this, 14));
        t.setClickable(true);
        t.setFocusable(true);
        Ui.pressable(t);
        if (modifier >= 0) {
            modButtons[modifier] = t;
            t.setOnClickListener(v -> {
                mods.press(modifier);
                mods.release(modifier);
                refreshModButtons();
            });
        } else {
            t.setOnClickListener(v -> vnc.tapKey(keysym));
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = Ui.dp(this, 3);
        lp.rightMargin = Ui.dp(this, 3);
        row.addView(t, lp);
    }

    /** Recolors Ctrl / Alt / Shift / Super to show which ones are armed or locked in the desktop. */
    private void refreshModButtons() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            runOnUiThread(this::refreshModButtons);
            return;
        }
        if (topContainer == null) return;
        for (int i = 0; i < modButtons.length; i++) {
            TextView t = modButtons[i];
            if (t == null) continue;
            int state = mods.state(i);
            boolean on = state != Modifiers.OFF;
            boolean locked = state == Modifiers.LOCKED;
            t.setTextColor(on ? Ui.TEAL : Ui.TEXT);
            t.setBackground(Ui.stroke(locked ? Ui.withAlpha(Ui.TEAL, 0x3D) : (on ? Ui.withAlpha(Ui.TEAL, 0x26)
                            : Ui.withAlpha(Ui.SURFACE_2, 0xE6)), on ? Ui.TEAL : Ui.BORDER, this, 14));
        }
    }

    private void addControl(TextView v) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = Ui.dp(this, 4);
        topBar.addView(v, lp);
    }

    private TextView control(String label, boolean danger) {
        TextView t = Ui.text(this, label, 13, danger ? Ui.ERR : Ui.TEXT, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(this, 9), Ui.dp(this, 9), Ui.dp(this, 9), Ui.dp(this, 9));
        t.setBackground(Ui.stroke(danger ? Ui.ERR_BG : Ui.SURFACE_2,
                danger ? Ui.ERR_BORDER : Ui.BORDER, this, 100));
        t.setMinHeight(Ui.dp(this, 40));
        t.setClickable(true);
        t.setFocusable(true);
        Ui.pressable(t);
        return t;
    }

    private void buildHandle(FrameLayout root) {
        handleButton = Ui.text(this, "Controls", 12, Ui.TEXT, true);
        handleButton.setGravity(Gravity.CENTER);
        handleButton.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
        handleButton.setBackground(Ui.stroke(Ui.withAlpha(Ui.SURFACE_2, 0xF2), Ui.BORDER, this, 100));
        Ui.pressable(handleButton);
        handleButton.setOnClickListener(v -> {
            controlsShown = true;
            applyControlVisibility();
        });
        handleMarginBase = Ui.dp(this, 8);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.TOP | Gravity.END;
        lp.topMargin = handleMarginBase;
        lp.rightMargin = handleMarginBase;
        root.addView(handleButton, lp);
    }

    private void buildPanel(FrameLayout root) {
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(Ui.dp(this, 18), Ui.dp(this, 16), Ui.dp(this, 18), Ui.dp(this, 16));
        panel.setBackground(Ui.stroke(Ui.withAlpha(Ui.BG, 0xF5), Ui.BORDER, this, 28));

        LinearLayout titleRow = Ui.horizontal(this);
        spinner = new ProgressBar(this);
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(Ui.dp(this, 26), Ui.dp(this, 26));
        spLp.rightMargin = Ui.dp(this, 12);
        titleRow.addView(spinner, spLp);
        spinner.setIndeterminateTintList(ColorStateList.valueOf(Ui.ACCENT));

        panelTitle = Ui.headline(this, "", Ui.TEXT);
        titleRow.addView(panelTitle, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        panel.addView(titleRow, Ui.lpMatch());

        panelDetail = Ui.text(this, "", 13.5f, Ui.MUTED, false);
        panel.addView(panelDetail, Ui.lpMatchTop(10, this));

        logScroll = new ScrollView(this);
        logScroll.setBackground(Ui.stroke(Ui.CODE_BG, Ui.CODE_BORDER, this, 16));
        logScroll.setVerticalScrollBarEnabled(true);
        logView = new TextView(this);
        logView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        logView.setTextColor(Ui.CODE_TEXT);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setLineSpacing(Ui.dp(this, 1.5f), 1.1f);
        logView.setPadding(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8));
        logScroll.addView(logView, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams logLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 150));
        logLp.topMargin = Ui.dp(this, 12);
        panel.addView(logScroll, logLp);

        panelButtons = Ui.horizontal(this);
        panelPrimary = Ui.button(this, "", true);
        panelPrimary.setOnClickListener(v -> runPanelAction(primaryAction));
        panelButtons.addView(panelPrimary, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        panelSecondary = Ui.button(this, "", false);
        panelSecondary.setOnClickListener(v -> runPanelAction(secondaryAction));
        LinearLayout.LayoutParams secLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        secLp.leftMargin = Ui.dp(this, 8);
        panelButtons.addView(panelSecondary, secLp);
        panel.addView(panelButtons, Ui.lpMatchTop(14, this));

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER;
        int m = Ui.dp(this, 18);
        lp.setMargins(m, m, m, m);
        root.addView(panel, lp);
    }

    private void configureButtons(int primary, String primaryLabel, int secondary, String secondaryLabel) {
        primaryAction = primary;
        secondaryAction = secondary;
        if (primary != ACT_NONE) {
            panelPrimary.setText(primaryLabel);
            panelPrimary.setVisibility(View.VISIBLE);
        } else {
            panelPrimary.setVisibility(View.GONE);
        }
        if (secondary != ACT_NONE) {
            panelSecondary.setText(secondaryLabel);
            panelSecondary.setVisibility(View.VISIBLE);
        } else {
            panelSecondary.setVisibility(View.GONE);
        }
        panelButtons.setVisibility(primary != ACT_NONE || secondary != ACT_NONE
                ? View.VISIBLE : View.GONE);
    }

    private void applyControlVisibility() {
        boolean overlay = panel != null && panel.getVisibility() == View.VISIBLE;
        boolean showTop = !overlay && controlsShown;
        topContainer.setVisibility(showTop ? View.VISIBLE : View.GONE);
        extraBar.setVisibility(showTop && extraShown ? View.VISIBLE : View.GONE);
        handleButton.setVisibility(!overlay && !controlsShown ? View.VISIBLE : View.GONE);
    }

    // ---- Panel states -------------------------------------------------------

    private void showConnectingPanel(String title, String detail) {
        mode = MODE_CONNECTING;
        spinner.setVisibility(View.VISIBLE);
        panelTitle.setText(title);
        panelDetail.setText(detail);
        logScroll.setVisibility(View.VISIBLE);
        configureButtons(ACT_NONE, null, ACT_STOP, "Stop desktop");
        statusLabel.setText("Connecting…");
        panel.setVisibility(View.VISIBLE);
        applyControlVisibility();
        updateLogView();
    }

    private void showRunningUi() {
        mode = MODE_RUNNING;
        panel.setVisibility(View.GONE);
        spinner.setVisibility(View.GONE);
        controlsShown = true;
        extraShown = false;
        statusLabel.setText("Phosh · software");
        applyControlVisibility();
        vnc.requestFocus();
        if (!toastShown) {
            toastShown = true;
            Toast.makeText(this,
                    "Connected to Phosh. Rendering is in software, so the desktop is slow.",
                    Toast.LENGTH_LONG).show();
        }
    }

    private void showStoppingPanel() {
        mode = MODE_STOPPING;
        spinner.setVisibility(View.VISIBLE);
        panelTitle.setText("Stopping Phosh…");
        panelDetail.setText("Closing the Phosh desktop session.");
        logScroll.setVisibility(View.VISIBLE);
        configureButtons(ACT_NONE, null, ACT_CLOSE, "Hide");
        panel.setVisibility(View.VISIBLE);
        applyControlVisibility();
        updateLogView();
    }

    private void showErrorPanel(String title, String detail) {
        mode = MODE_ERROR;
        spinner.setVisibility(View.GONE);
        panelTitle.setText(title);
        panelDetail.setText(detail);
        logScroll.setVisibility(View.VISIBLE);
        boolean running = Desktop.snapshot().running;
        boolean installed = Desktop.isInstalled(fs);
        if (running) {
            configureButtons(ACT_RETRY, "Retry connection", ACT_STOP, "Stop desktop");
        } else if (installed) {
            configureButtons(ACT_START, "Start Phosh", ACT_CLOSE, "Close");
        } else {
            configureButtons(ACT_CLOSE, "Close", ACT_NONE, null);
        }
        panel.setVisibility(View.VISIBLE);
        applyControlVisibility();
        updateLogView();
    }

    private void showStoppedPanel(String detail) {
        mode = MODE_STOPPED;
        spinner.setVisibility(View.GONE);
        panelTitle.setText("Phosh desktop stopped");
        panelDetail.setText(detail);
        logScroll.setVisibility(View.VISIBLE);
        if (Desktop.isInstalled(fs)) {
            configureButtons(ACT_START, "Start Phosh", ACT_CLOSE, "Close");
        } else {
            configureButtons(ACT_CLOSE, "Close", ACT_NONE, null);
        }
        panel.setVisibility(View.VISIBLE);
        applyControlVisibility();
        updateLogView();
    }

    private void runPanelAction(int action) {
        switch (action) {
            case ACT_STOP:
                stopDesktop();
                break;
            case ACT_START:
                startDesktopAndConnect();
                break;
            case ACT_RETRY:
                if (Desktop.snapshot().running) {
                    beginConnect();
                } else {
                    startDesktopAndConnect();
                }
                break;
            case ACT_CLOSE:
                finish();
                break;
            default:
                break;
        }
    }

    private void updateLogView() {
        String tail = Desktop.sessionLogTail();
        if (tail.length() > 1800) tail = "…\n" + tail.substring(tail.length() - 1800);
        if (tail.trim().isEmpty()) tail = "Waiting for the desktop log…";
        if (tail.equals(lastLogShown)) return;
        lastLogShown = tail;
        logView.setText(tail);
        logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
    }

    // ---- Actions ------------------------------------------------------------

    private void showKeyboard() {
        vnc.requestFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.showSoftInput(vnc, InputMethodManager.SHOW_IMPLICIT);
    }

    private void toggleTouchpad() {
        touchpad = !touchpad;
        vnc.setTouchpad(touchpad);
        touchpadButton.setText(touchpad ? "Pad on" : "Pad off");
        Toast.makeText(this, touchpad
                        ? "Touchpad mode: drag to move the pointer, tap to click, two-finger tap = right click"
                        : "Touch mode: tap where you want to click, drag to drag, long-press = right click",
                Toast.LENGTH_SHORT).show();
    }

    private boolean startDesktopService() {
        try {
            Intent i = new Intent(this, DesktopService.class).setAction(DesktopService.ACTION_START);
            startForegroundService(i);
            return true;
        } catch (RuntimeException e) {
            showErrorPanel("Could not start the desktop", safeMessage(e));
            return false;
        }
    }

    private void startDesktopAndConnect() {
        if (!Desktop.isInstalled(fs)) {
            showErrorPanel("Phosh desktop is not installed",
                    "Go back to Amity, install the Phosh desktop, then open it again.");
            return;
        }
        if (startDesktopService()) beginConnect();
    }

    private void stopDesktop() {
        cancelConnection();
        try {
            Intent i = new Intent(this, DesktopService.class).setAction(DesktopService.ACTION_STOP);
            startService(i);
        } catch (RuntimeException e) {
            showErrorPanel("Could not stop the desktop", safeMessage(e));
            return;
        }
        if (Desktop.snapshot().running) {
            showStoppingPanel();
        } else {
            showStoppedPanel("The desktop session has stopped.");
        }
    }

    // ---- VNC connection -----------------------------------------------------

    private boolean isCurrent(int gen) {
        return !destroyed && resumed && gen == generation;
    }

    private void cancelConnection() {
        generation++;
        RfbClient c = rfb;
        rfb = null;
        if (c != null) c.close();
        Thread t = connectThread;
        connectThread = null;
        if (t != null) t.interrupt();
        mods.reset(false);
        if (vnc != null) vnc.setClient(null);
    }

    private void beginConnect() {
        boolean wasRunning = mode == MODE_RUNNING;
        cancelConnection();
        if (wasRunning && !Desktop.snapshot().running) {
            // Returning to the activity after the desktop stopped in the background: no
            // point waiting for a VNC socket that will never appear.
            showStoppedPanel("The desktop session has stopped. Check the log below, then start it again.");
            return;
        }
        showConnectingPanel(Desktop.snapshot().running ? "Connecting to the desktop…" : "Starting Phosh…",
                "Phosh is starting in software. The first start can take a minute or two.");
        final int gen = generation;
        Thread t = new Thread(() -> connectLoop(gen), "amity-vnc-connect");
        connectThread = t;
        t.start();
    }

    private void connectLoop(int gen) {
        try {
            long start = SystemClock.elapsedRealtime();
            // Give DesktopService a moment to report that the session process was launched.
            long serviceDeadline = start + SERVICE_START_TIMEOUT_MS;
            while (isCurrent(gen) && !Desktop.snapshot().running
                    && SystemClock.elapsedRealtime() < serviceDeadline) {
                Thread.sleep(150L);
            }
            if (!isCurrent(gen)) return;
            if (!Desktop.snapshot().running) {
                handler.post(() -> {
                    if (isCurrent(gen)) {
                        showErrorPanel("The desktop isn't running",
                                "The desktop service did not start. Check the log below, then try again.");
                    }
                });
                return;
            }
            handler.post(() -> {
                if (isCurrent(gen) && mode == MODE_CONNECTING) {
                    panelTitle.setText("Connecting to the desktop…");
                    panelDetail.setText("Phosh is starting. Waiting for its local VNC socket.");
                }
            });

            LocalConn conn = null;
            IOException last = null;
            long deadline = start + CONNECT_TIMEOUT_MS;
            int lastShownSec = -1;
            while (isCurrent(gen) && SystemClock.elapsedRealtime() < deadline) {
                if (!Desktop.snapshot().running) break;
                Socket s = new Socket();
                try {
                    s.connect(new InetSocketAddress("127.0.0.1", Desktop.VNC_PORT), 1000);
                    s.setTcpNoDelay(true);
                    conn = new LocalConn(s);
                    break;
                } catch (IOException e) {
                    last = e;
                    try {
                        s.close();
                    } catch (IOException ignored) {
                    }
                }
                int elapsedSec = (int) ((SystemClock.elapsedRealtime() - start) / 1000L);
                if (elapsedSec / 15 != lastShownSec / 15) {
                    lastShownSec = elapsedSec;
                    final int sec = elapsedSec;
                    handler.post(() -> {
                        if (isCurrent(gen) && mode == MODE_CONNECTING) {
                            panelDetail.setText("Waiting for Phosh to open its display… " + sec + " s");
                        }
                    });
                }
                Thread.sleep(400L);
            }
            if (!isCurrent(gen)) {
                if (conn != null) conn.close();
                return;
            }
            if (conn == null) {
                final boolean running = Desktop.snapshot().running;
                final String msg = last == null ? "no connection" : safeMessage(last);
                handler.post(() -> {
                    if (!isCurrent(gen)) return;
                    if (running) {
                        showErrorPanel("Could not open the desktop display",
                                "Phosh is running, but Amity could not connect to its local VNC socket ("
                                        + msg + ").");
                    } else {
                        showStoppedPanel("The desktop stopped before its display became ready. "
                                + "Check the log below.");
                    }
                });
                return;
            }

            final RfbClient[] ref = new RfbClient[1];
            RfbClient client = new RfbClient(conn.in, conn.out, conn, new RfbClient.Listener() {
                private boolean active() {
                    return isCurrent(gen) && ref[0] != null && rfb == ref[0];
                }

                @Override
                public void onConnected(String desktopName, int width, int height) {
                    handler.post(() -> {
                        if (active()) showRunningUi();
                    });
                }

                @Override
                public void onResize(int width, int height) {
                    if (active()) vnc.onResize(width, height);
                }

                @Override
                public void onUpdate(int[] fb, int fbWidth, int x, int y, int w, int h) {
                    if (active()) vnc.onUpdate(fb, fbWidth, x, y, w, h);
                }

                @Override
                public void onFrameComplete() {
                    if (active()) vnc.onFrameComplete();
                }

                @Override
                public void onBell() {
                }

                @Override
                public void onDisconnected(Exception cause) {
                    handler.post(() -> {
                        if (!active()) return;
                        rfb = null;
                        vnc.setClient(null);
                        mods.reset(false);
                        if (mode != MODE_RUNNING && mode != MODE_CONNECTING) return;
                        if (cause == null) {
                            if (!Desktop.snapshot().running) {
                                showStoppedPanel("The desktop session has ended. Check the log below.");
                            } else {
                                showErrorPanel("Desktop display disconnected",
                                        "The VNC connection closed unexpectedly.");
                            }
                            return;
                        }
                        // The session usually closes the VNC socket as it exits, a moment before
                        // DesktopService has reaped proot. Wait briefly so a normal stop is shown as
                        // "stopped" instead of a VNC/EOF error.
                        handler.postDelayed(() -> {
                            if (!isCurrent(gen) || rfb != null) return;
                            if (mode != MODE_RUNNING && mode != MODE_CONNECTING) return;
                            if (!Desktop.snapshot().running) {
                                showStoppedPanel("The desktop session has ended. Check the log below.");
                            } else {
                                showErrorPanel("Desktop display disconnected",
                                        "The VNC connection ended: " + safeMessage(cause));
                            }
                        }, 900L);
                    });
                }
            });
            ref[0] = client;
            rfb = client;
            vnc.setClient(client);
            client.run();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable t) {
            if (isCurrent(gen)) {
                final String msg = safeMessage(t);
                handler.post(() -> {
                    if (isCurrent(gen)) {
                        showErrorPanel("Desktop connection failed", msg);
                    }
                });
            }
        } finally {
            if (connectThread == Thread.currentThread()) connectThread = null;
        }
    }

    private static String safeMessage(Throwable t) {
        if (t == null) return "unknown error";
        String m = t.getMessage();
        if (m == null || m.trim().isEmpty()) m = t.getClass().getSimpleName();
        return m;
    }

    /** Loopback socket to x11vnc. Closing it also ends the RFB client's blocking read. */
    private static final class LocalConn implements Closeable {
        final Socket socket;
        final InputStream in;
        final OutputStream out;

        LocalConn(Socket socket) throws IOException {
            this.socket = socket;
            this.in = socket.getInputStream();
            this.out = socket.getOutputStream();
        }

        @Override
        public void close() {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    // ---- Lifecycle ----------------------------------------------------------

    @Override
    protected void onStart() {
        super.onStart();
        resumed = true;
        handler.removeCallbacks(tick);
        handler.post(tick);
        if (mode == MODE_CONNECTING) {
            if (startDesktopService()) beginConnect();
        } else if (mode == MODE_RUNNING) {
            beginConnect();
        }
    }

    @Override
    protected void onStop() {
        resumed = false;
        handler.removeCallbacks(tick);
        cancelConnection();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        handler.removeCallbacks(tick);
        cancelConnection();
        super.onDestroy();
    }
}
