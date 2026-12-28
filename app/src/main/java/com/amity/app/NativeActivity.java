package com.amity.app;

import android.app.Activity;
import android.graphics.Insets;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.amity.app.core.AmityConfig;
import com.amity.app.core.NativeBackend;
import com.amity.app.ui.Ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Native console (M2 groundwork): run one OpenHarmony program at a time from the installed
 * image through the native backend — no QEMU. Honest about the limits: this is not OpenHarmony
 * booting; it is the shell and other image binaries executing natively inside Amity's sandbox.
 */
public class NativeActivity extends Activity {
    private final List<Button> runButtons = new ArrayList<>();
    private EditText commandInput;
    private Button runCustomButton;
    private TextView status;
    private TextView transcript;
    private boolean running;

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
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return insets;
            });
        }

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(Ui.dp(this, 20), Ui.dp(this, 14), Ui.dp(this, 20), Ui.dp(this, 36));
        scroll.addView(content, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));

        content.addView(buildTopBar());
        content.addView(buildHero(), Ui.lpMatchTop(16, this));
        content.addView(buildPresets(), Ui.lpMatchTop(16, this));
        content.addView(buildCustom(), Ui.lpMatchTop(16, this));
        content.addView(buildOutput(), Ui.lpMatchTop(16, this));

        setContentView(root);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController ctl = getWindow().getInsetsController();
            if (ctl != null) ctl.setSystemBarsAppearance(0,
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
        }
        Ui.animateIn(content);
    }

    private View buildTopBar() {
        LinearLayout row = Ui.horizontal(this);
        Button back = Ui.button(this, "←  Back", false);
        back.setMinHeight(Ui.dp(this, 44));
        back.setMinimumHeight(Ui.dp(this, 44));
        back.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8));
        back.setTextSize(13);
        back.setOnClickListener(v -> finish());
        row.addView(back);
        TextView label = Ui.eyebrow(this, "Amity  /  " + AmityConfig.APP_VERSION, Ui.MUTED);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = Ui.dp(this, 12);
        label.setGravity(Gravity.END);
        row.addView(label, lp);
        return row;
    }

    private View buildHero() {
        LinearLayout hero = Ui.hero(this);
        hero.addView(Ui.eyebrow(this, "Native engine  ·  no QEMU  ·  M2 groundwork", Ui.ON_HERO_MUTED));
        hero.addView(Ui.display(this, "Native\nconsole", Ui.ON_HERO), Ui.lpMatchTop(10, this));
        TextView body = Ui.text(this,
                "Runs unmodified OpenHarmony programs from your installed system.img directly on the "
                        + "phone's CPU inside Amity's sandbox. The shim maps the program and musl loader into "
                        + "memory and answers its system calls through a seccomp trap; shared libraries are "
                        + "read out of the image on demand.",
                14, Ui.ON_HERO_MUTED, false);
        hero.addView(body, Ui.lpMatchTop(12, this));
        TextView pill = Ui.pill(this, "ONE GUEST PROGRAM PER RUN  ·  NOT OPENHARMONY BOOTING",
                Ui.ON_HERO, Ui.withAlpha(0xFF000000, 0x40), 0);
        LinearLayout row = Ui.horizontal(this);
        row.addView(pill);
        hero.addView(row, Ui.lpMatchTop(14, this));
        return hero;
    }

    private View buildPresets() {
        LinearLayout card = Ui.card(this);
        card.addView(Ui.eyebrow(this, "Ready-made", Ui.TEAL));
        card.addView(Ui.headline(this, "Try a program", Ui.TEXT), Ui.lpMatchTop(8, this));
        TextView intro = Ui.text(this,
                "Each button starts one program as a direct child of Amity and shows everything it printed. "
                        + "iptables and resize2fs are real image binaries; their shared libraries are extracted from "
                        + "system.img first. (The image's toybox is left out: its crypto/SELinux libraries are not in system.img.)",
                13.5f, Ui.MUTED, false);
        card.addView(intro, Ui.lpMatchTop(8, this));
        boolean first = true;
        for (NativeBackend.Command cmd : NativeBackend.presets()) {
            Button b = Ui.button(this, cmd.label, false);
            b.setOnClickListener(v -> run(cmd));
            card.addView(b, Ui.lpMatchTop(first ? 14 : 8, this));
            first = false;
            runButtons.add(b);
            TextView note = Ui.text(this, cmd.note, 12, Ui.FAINT, false);
            card.addView(note, Ui.lpMatchTop(5, this));
        }
        return card;
    }

    private View buildCustom() {
        LinearLayout card = Ui.card(this);
        card.addView(Ui.eyebrow(this, "Your command", Ui.TEAL));
        card.addView(Ui.headline(this, "Run a /system/bin program", Ui.TEXT), Ui.lpMatchTop(8, this));

        commandInput = new EditText(this);
        commandInput.setHint("/system/bin/iptables --version");
        commandInput.setHintTextColor(Ui.FAINT);
        commandInput.setTextColor(Ui.CODE_TEXT);
        commandInput.setTextSize(14);
        commandInput.setTypeface(android.graphics.Typeface.MONOSPACE);
        commandInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        commandInput.setSingleLine(true);
        commandInput.setPadding(Ui.dp(this, 14), Ui.dp(this, 13), Ui.dp(this, 14), Ui.dp(this, 13));
        commandInput.setBackground(Ui.stroke(Ui.CODE_BG, Ui.CODE_BORDER, this, 18));
        card.addView(commandInput, Ui.lpMatchTop(12, this));

        runCustomButton = Ui.button(this, "Run command", true);
        runCustomButton.setOnClickListener(v -> {
            NativeBackend.Command cmd = NativeBackend.parse(commandInput.getText().toString());
            if (cmd == null) {
                Toast.makeText(this, "Start with /system/bin/ — up to " + NativeBackend.MAX_COMMAND_CHARS + " characters.",
                        Toast.LENGTH_SHORT).show();
                return;
            }
            run(cmd);
        });
        card.addView(runCustomButton, Ui.lpMatchTop(12, this));

        TextView limit = Ui.text(this,
                "Quotes work; pipes, redirection and && are not interpreted. Each run is one guest program: "
                        + "the shell's own builtins work, but a guest program cannot start another guest program yet "
                        + "(execve emulation is planned for M2).",
                12, Ui.FAINT, false);
        card.addView(limit, Ui.lpMatchTop(10, this));
        return card;
    }

    private View buildOutput() {
        LinearLayout card = Ui.card(this);
        card.addView(Ui.eyebrow(this, "Output", Ui.TEAL));
        status = Ui.headline(this, "Nothing run yet", Ui.TEXT);
        card.addView(status, Ui.lpMatchTop(8, this));
        transcript = Ui.code(this, "Choose a program above. Output appears here and stays on screen so you can "
                + "copy it into a bug report.");
        card.addView(transcript, Ui.lpMatchTop(12, this));
        return card;
    }

    private void run(NativeBackend.Command cmd) {
        if (running) return;
        running = true;
        for (Button b : runButtons) b.setEnabled(false);
        runCustomButton.setEnabled(false);
        status.setTextColor(Ui.MUTED);
        status.setText("Running " + cmd.program + " …");
        transcript.setText("$ " + cmd.line() + "\n\n(working… one guest program, up to "
                + NativeBackend.TIMEOUT_SECONDS + " s)");

        Thread t = new Thread(() -> {
            NativeBackend.Outcome out = NativeBackend.run(this, cmd);
            runOnUiThread(() -> show(cmd, out));
        }, "native-console");
        t.setDaemon(true);
        t.start();
    }

    private void show(NativeBackend.Command cmd, NativeBackend.Outcome out) {
        if (isFinishing() || isDestroyed()) return;
        running = false;
        for (Button b : runButtons) b.setEnabled(true);
        runCustomButton.setEnabled(true);
        status.setText(out.headline() + (out.ok ? "  ·  native, no QEMU" : "  ·  see output"));
        status.setTextColor(out.ok ? Ui.OK : (out.started ? Ui.WARN : Ui.ERR));

        StringBuilder sb = new StringBuilder();
        sb.append("$ ").append(cmd.line()).append("\n\n");
        if (!out.note.isEmpty()) sb.append("amity: ").append(out.note).append("\n\n");
        String text = out.output.trim();
        if (text.isEmpty()) sb.append("(no output)");
        else sb.append(text);
        if (out.timedOut) sb.append("\n\namity: stopped after ").append(NativeBackend.TIMEOUT_SECONDS).append(" seconds");
        sb.append("\n\n— ").append(out.started
                ? String.format(Locale.US, "guest exit status %d", out.exitCode)
                : "guest program was not started");
        transcript.setText(sb.toString());
    }
}