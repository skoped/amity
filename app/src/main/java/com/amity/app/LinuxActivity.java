package com.amity.app;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.amity.app.core.AmityConfig;
import com.amity.app.core.ArchRootfs;
import com.amity.app.core.CommandRunner;
import com.amity.app.core.Proot;
import com.amity.app.core.ShellSession;
import com.amity.app.ui.Ui;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Terminal-style console: runs one command at a time inside the installed Arch Linux ARM rootfs
 * through proot, on the phone's CPU. Every command is a fresh proot session; Amity only remembers
 * the working directory changed with cd. There is no persistent shell, no systemd and no desktop.
 */
public class LinuxActivity extends Activity {
    private static final int MAX_TRANSCRIPT_CHARS = 120_000;

    /** Commands offered as one-tap buttons; the label is the command itself. */
    private static final String[] PRESETS = {
            "cat /etc/os-release",
            "uname -a",
            "ls -la /",
            "pacman -Sy",
            "pacman -Syu",
            "pacman -S fastfetch",
    };

    private ArchRootfs fs;
    private File prootBinary;
    private String cwd = ShellSession.HOME;
    private boolean running;
    private boolean installed;

    private final SpannableStringBuilder transcript = new SpannableStringBuilder();
    private final List<Button> presetButtons = new ArrayList<>();
    private ScrollView scroll;
    private TextView transcriptView;
    private TextView promptView;
    private EditText commandInput;
    private Button runButton;
    private TextView statusView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.init(this);
        fs = new ArchRootfs(getFilesDir());
        prootBinary = new File(getApplicationInfo().nativeLibraryDir, Proot.PROOT_LIB);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout());
                Insets ime = insets.getInsets(WindowInsets.Type.ime());
                v.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom, ime.bottom));
                return insets;
            });
        } else {
            getWindow().setStatusBarColor(Ui.BG);
            getWindow().setNavigationBarColor(Ui.BG);
        }

        root.addView(buildTopBar());
        root.addView(buildTerminal());
        root.addView(buildPresets(), Ui.lpMatchTop(10, this));
        root.addView(buildInput(), Ui.lpMatchTop(10, this));
        root.setPadding(Ui.dp(this, 0), Ui.dp(this, 0), Ui.dp(this, 0), Ui.dp(this, 8));

        setContentView(root);
        if (Build.VERSION.SDK_INT >= 30) {
            // Must come after setContentView(): the controller belongs to the window decor view.
            WindowInsetsController ctl = getWindow().getInsetsController();
            if (ctl != null) {
                ctl.setSystemBarsAppearance(0,
                        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
            }
        }
        append("Arch Linux ARM console\n", Ui.TEXT, true);
        append("Arch userland on the phone's CPU, sharing Android's kernel through proot (no VM, no root, "
                + "no systemd). Each command runs in its own session; Amity remembers cd.\n\n", Ui.MUTED, false);
        updatePrompt();
        publish();
        refreshInstalled();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshInstalled();
    }

    private View buildTopBar() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 16), 0);

        LinearLayout row = Ui.horizontal(this);
        Button back = Ui.button(this, "←  Back", false);
        back.setMinHeight(Ui.dp(this, 42));
        back.setMinimumHeight(Ui.dp(this, 42));
        back.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8));
        back.setTextSize(13);
        back.setOnClickListener(v -> finish());
        row.addView(back);
        TextView label = Ui.eyebrow(this, "Amity  /  Arch  /  " + AmityConfig.APP_VERSION, Ui.MUTED);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = Ui.dp(this, 12);
        label.setGravity(Gravity.END);
        row.addView(label, lp);
        col.addView(row);

        statusView = Ui.text(this, "", 12.5f, Ui.MUTED, false);
        statusView.setPadding(Ui.dp(this, 4), Ui.dp(this, 8), Ui.dp(this, 4), 0);
        col.addView(statusView, Ui.lpMatchTop(2, this));
        return col;
    }

    private View buildTerminal() {
        scroll = new ScrollView(this);
        scroll.setBackground(Ui.stroke(Ui.CODE_BG, Ui.CODE_BORDER, this, 22));
        scroll.setFillViewport(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        int margin = Ui.dp(this, 14);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        lp.setMargins(margin, Ui.dp(this, 10), margin, 0);
        scroll.setLayoutParams(lp);

        transcriptView = new TextView(this);
        transcriptView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        transcriptView.setTypeface(Typeface.MONOSPACE);
        transcriptView.setTextColor(Ui.CODE_TEXT);
        transcriptView.setLineSpacing(Ui.dp(this, 2), 1.12f);
        transcriptView.setTextIsSelectable(true);
        transcriptView.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10));
        scroll.addView(transcriptView, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    private View buildPresets() {
        HorizontalScrollView h = new HorizontalScrollView(this);
        h.setHorizontalScrollBarEnabled(false);
        h.setOverScrollMode(View.OVER_SCROLL_NEVER);
        h.setClipToPadding(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 14), 0);
        for (String cmd : PRESETS) {
            Button b = Ui.button(this, cmd, false);
            b.setAllCaps(false);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            b.setLetterSpacing(0f);
            b.setTypeface(Typeface.MONOSPACE);
            b.setMinHeight(Ui.dp(this, 38));
            b.setMinimumHeight(Ui.dp(this, 38));
            b.setPadding(Ui.dp(this, 14), Ui.dp(this, 8), Ui.dp(this, 14), Ui.dp(this, 8));
            b.setSingleLine(true);
            b.setOnClickListener(v -> submitLine(cmd));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = Ui.dp(this, 8);
            row.addView(b, lp);
            presetButtons.add(b);
        }
        h.addView(row, new HorizontalScrollView.LayoutParams(
                HorizontalScrollView.LayoutParams.WRAP_CONTENT,
                HorizontalScrollView.LayoutParams.WRAP_CONTENT));
        return h;
    }

    private View buildInput() {
        LinearLayout box = Ui.horizontal(this);
        box.setBackground(Ui.stroke(Ui.SURFACE, Ui.BORDER, this, 28));
        box.setPadding(Ui.dp(this, 14), Ui.dp(this, 6), Ui.dp(this, 8), Ui.dp(this, 6));
        LinearLayout.LayoutParams boxLp = Ui.lpMatch();
        int side = Ui.dp(this, 14);
        boxLp.setMargins(side, 0, side, 0);
        box.setLayoutParams(boxLp);

        promptView = Ui.text(this, "", 13f, Ui.TEAL, true);
        promptView.setTypeface(Typeface.MONOSPACE);
        promptView.setSingleLine(true);
        box.addView(promptView);

        commandInput = new EditText(this);
        commandInput.setBackground(null);
        commandInput.setTextColor(Ui.TEXT);
        commandInput.setHintTextColor(Ui.FAINT);
        commandInput.setHint("Type a command…");
        commandInput.setTypeface(Typeface.MONOSPACE);
        commandInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        commandInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        commandInput.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        commandInput.setSingleLine(true);
        commandInput.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        commandInput.setPadding(Ui.dp(this, 6), Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 10));
        LinearLayout.LayoutParams inLp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        inLp.leftMargin = Ui.dp(this, 6);
        box.addView(commandInput, inLp);
        commandInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE
                    || actionId == EditorInfo.IME_ACTION_SEND) {
                submit();
                return true;
            }
            return false;
        });

        runButton = Ui.button(this, "Run", true);
        runButton.setMinHeight(Ui.dp(this, 44));
        runButton.setMinimumHeight(Ui.dp(this, 44));
        runButton.setPadding(Ui.dp(this, 18), Ui.dp(this, 8), Ui.dp(this, 18), Ui.dp(this, 8));
        runButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        runButton.setOnClickListener(v -> submit());
        box.addView(runButton);
        return box;
    }

    // ---- Transcript ---------------------------------------------------------------------

    private void append(String text, int color, boolean bold) {
        if (text == null || text.isEmpty()) return;
        int start = transcript.length();
        transcript.append(text);
        transcript.setSpan(new ForegroundColorSpan(color), start, transcript.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (bold) {
            transcript.setSpan(new StyleSpan(Typeface.BOLD), start, transcript.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        trimTranscript();
    }

    private void trimTranscript() {
        if (transcript.length() <= MAX_TRANSCRIPT_CHARS) return;
        int cut = transcript.length() - MAX_TRANSCRIPT_CHARS;
        // Prefer to cut at a line boundary so no escape sequence is left half-way.
        int nl = 0;
        while (cut + nl < transcript.length() && transcript.charAt(cut + nl) != '\n' && nl < 400) nl++;
        if (cut + nl < transcript.length()) cut += nl + 1;
        transcript.delete(0, cut);
    }

    /** Echoes the prompt and the command line that is about to run. */
    private void appendCommand(String line) {
        append(ShellSession.prompt(cwd), Ui.TEAL, true);
        append(line + "\n", Ui.TEXT, false);
    }

    /** Pushes the transcript to the view and scrolls to the bottom. */
    private void publish() {
        transcriptView.setText(transcript, TextView.BufferType.SPANNABLE);
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    // ---- Input --------------------------------------------------------------------------

    private void updatePrompt() {
        if (promptView != null) promptView.setText(ShellSession.prompt(cwd));
    }

    private void submit() {
        submitLine(commandInput.getText().toString());
    }

    private void submitLine(String raw) {
        if (running) return;
        String line = raw == null ? "" : raw.trim();
        if (line.isEmpty()) {
            if (commandInput != null) commandInput.setText("");
            return;
        }
        if (commandInput != null) commandInput.setText("");
        if (ShellSession.isClear(line)) {
            transcript.clear();
            publish();
            return;
        }
        if (ShellSession.isCd(line)) {
            handleCd(line);
            return;
        }
        if (!installed) {
            append(ShellSession.prompt(cwd), Ui.TEAL, true);
            append(line + "\n", Ui.TEXT, false);
            append("Arch Linux ARM is not installed yet. Go back to Amity and tap "
                    + "\"Set up Arch Linux ARM\".\n\n", Ui.WARN, false);
            publish();
            return;
        }
        startCommand(line);
    }

    private void handleCd(String line) {
        appendCommand(line);
        String arg = ShellSession.cdArgument(line);
        String target = ShellSession.resolveCd(cwd, arg);
        if (target == null || !ShellSession.cwdExists(fs.rootfsDir(), target)) {
            String shown = arg.isEmpty() ? "~" : arg;
            append("cd: " + shown + ": No such file or directory\n", Ui.WARN, false);
        } else {
            cwd = target;
        }
        updatePrompt();
        publish();
    }

    // ---- Running a command --------------------------------------------------------------

    private void startCommand(String line) {
        appendCommand(line);
        publish();
        setBusy(true);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        final String commandCwd = cwd;
        final int timeoutSec = Proot.timeoutSeconds(line);
        new Thread(() -> {
            CommandRunner.Result result;
            try {
                List<String> argv = Proot.argv(fs, prootBinary, commandCwd, line);
                Map<String, String> env = Proot.environment(fs);
                result = CommandRunner.run(argv, env, fs.linuxDir(), timeoutSec * 1000L);
            } catch (RuntimeException e) {
                String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                result = new CommandRunner.Result(CommandRunner.NOT_STARTED,
                        "Could not start proot: " + msg, false, 0L);
            }
            final CommandRunner.Result r = result;
            saveLastCommand(line, r);
            runOnUiThread(() -> showResult(r, timeoutSec));
        }, "amity-console").start();
    }

    private void showResult(CommandRunner.Result r, int timeoutSec) {
        if (!isFinishing() && !isDestroyed()) {
            String out = r.output == null ? "" : r.output;
            if (!out.isEmpty()) {
                append(out, Ui.CODE_TEXT, false);
                if (!out.endsWith("\n")) append("\n", Ui.CODE_TEXT, false);
            } else if (r.exitCode != CommandRunner.NOT_STARTED) {
                append("(no output)\n", Ui.FAINT, false);
            }
            if (r.timedOut) {
                append("[stopped after " + timeoutSec + " s: the command was taking too long]\n\n",
                        Ui.WARN, false);
            } else if (r.exitCode == CommandRunner.NOT_STARTED) {
                append("[exit: could not start]\n\n", Ui.WARN, false);
            } else {
                append(String.format(Locale.US, "[exit code %d · %.1f s]\n\n",
                        r.exitCode, r.durationMs / 1000.0), Ui.TEAL, false);
            }
            publish();
        }
        setBusy(false);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void setBusy(boolean busy) {
        running = busy;
        boolean canType = !busy && installed;
        if (runButton != null) runButton.setEnabled(canType);
        if (commandInput != null) commandInput.setEnabled(canType);
        for (Button b : presetButtons) b.setEnabled(canType);
    }

    private void refreshInstalled() {
        boolean now = fs.isInstalled();
        boolean changed = now != installed;
        installed = now;
        if (statusView != null) {
            if (installed) {
                statusView.setText("ready · Arch Linux ARM installed · commands run on the phone's CPU via proot");
                statusView.setTextColor(Ui.OK);
            } else {
                statusView.setText("not installed · go back and tap \"Set up Arch Linux ARM\" first");
                statusView.setTextColor(Ui.WARN);
            }
        }
        if (changed || !running) setBusy(running);
        updatePrompt();
    }

    /** Keeps a short record of the last command for the troubleshooting log on the main screen. */
    private void saveLastCommand(String line, CommandRunner.Result r) {
        try {
            SharedPreferences prefs = getSharedPreferences("amity_troubleshooting", MODE_PRIVATE);
            String out = r.output == null ? "" : r.output;
            if (out.length() > 8000) out = out.substring(0, 8000) + "\n[... truncated ...]";
            prefs.edit()
                    .putString("console_command", line)
                    .putInt("console_exit", r.exitCode)
                    .putBoolean("console_timeout", r.timedOut)
                    .putLong("console_ms", r.durationMs)
                    .putString("console_output", out)
                    .apply();
        } catch (RuntimeException ignored) {
        }
    }
}
