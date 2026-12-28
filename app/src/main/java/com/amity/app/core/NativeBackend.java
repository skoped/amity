package com.amity.app.core;

import android.content.Context;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Native runtime backend (docs/NATIVE-RUNTIME.md, M1/M2 groundwork).
 *
 * <p>The native engine runs unmodified OpenHarmony musl programs from the installed
 * {@code system.img} directly as children of the app, with no QEMU and no CPU emulation.
 * A guest root is materialised in private storage and {@code ohshim} (libohshim.so) loads the
 * program plus the musl interpreter and answers trapped system calls.
 *
 * <p>What it can do today: run <b>one program per invocation</b> — the OpenHarmony shell (its
 * builtins) and other image binaries whose shared-library chain can be read out of the image,
 * such as {@code iptables} or {@code resize2fs}. ({@code toybox} is not runnable from this
 * image because its libcrypto_openssl/libselinux dependencies are absent.) What it cannot do
 * yet: boot OpenHarmony's init, services, graphics
 * or desktop; run pipelines; or execute a second guest program from inside a running guest
 * (guest {@code execve} needs the process/fork emulation planned for M2). The VM remains the
 * only engine that boots OpenHarmony.
 */
public final class NativeBackend {
    private NativeBackend() {}

    public static final String ENGINE_NAME = "Native shell runtime";
    /** Guest programs run by the backend must live in the image's system binary directory. */
    public static final String GUEST_BIN_PREFIX = "/system/bin/";
    public static final int MAX_COMMAND_CHARS = 512;
    public static final int TIMEOUT_SECONDS = NativeGuest.TIMEOUT_SECONDS;

    /** One program plus its fixed arguments. */
    public static final class Command {
        public final String label;
        public final String program;
        public final List<String> args;
        public final String note;

        public Command(String label, String program, List<String> args, String note) {
            this.label = label;
            this.program = program;
            this.args = Collections.unmodifiableList(new ArrayList<>(args));
            this.note = note == null ? "" : note;
        }

        /** The argv as one readable line (quoted where needed). */
        public String line() {
            StringBuilder sb = new StringBuilder(program);
            for (String a : args) {
                sb.append(' ').append(quote(a));
            }
            return sb.toString();
        }

        private static String quote(String a) {
            if (a.isEmpty()) return "''";
            boolean plain = true;
            for (int i = 0; i < a.length(); i++) {
                char ch = a.charAt(i);
                if (Character.isWhitespace(ch) || ch == '\'' || ch == '"' || ch == '\\') { plain = false; break; }
            }
            if (plain) return a;
            if (a.indexOf('\'') < 0) return "'" + a + "'";
            return "\"" + a.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
        }
    }

    /** Result of one native console command; always carries a human-readable headline. */
    public static final class Outcome {
        public final boolean ok;
        public final boolean started;
        public final boolean timedOut;
        public final int exitCode;
        public final String output;
        public final String note;
        public final String commandLine;

        Outcome(boolean ok, boolean started, boolean timedOut, int exitCode,
                String output, String note, String commandLine) {
            this.ok = ok;
            this.started = started;
            this.timedOut = timedOut;
            this.exitCode = exitCode;
            this.output = output == null ? "" : output;
            this.note = note == null ? "" : note;
            this.commandLine = commandLine == null ? "" : commandLine;
        }

        public String headline() {
            if (!ok && !started && !note.isEmpty()) return note;
            if (timedOut) return "Timed out after " + TIMEOUT_SECONDS + " s";
            if (ok) return "Exited 0";
            return "Exited " + exitCode;
        }
    }

    private static final List<Command> PRESETS = Collections.unmodifiableList(Arrays.asList(
            new Command("Shell hello", NativeGuest.GUEST_PROGRAM,
                    Arrays.asList("-c", "echo " + NativeGuest.HELLO_LINE),
                    "The M1 test, run in the console"),
            new Command("Shell builtins", NativeGuest.GUEST_PROGRAM,
                    Arrays.asList("-c", "echo amity; pwd; echo $((6*7))"),
                    "cd, echo and arithmetic are shell builtins — no child program is started"),
            // The pinned image's toybox needs libcrypto_openssl/libselinux, which are not in
            // system.img, so the presets use binaries whose whole library chain is present.
            new Command("iptables: version", "/system/bin/iptables",
                    Arrays.asList("--version"),
                    "A real image binary that needs only libc — executed natively, no VM"),
            new Command("resize2fs: version", "/system/bin/resize2fs",
                    Arrays.asList("-V"),
                    "Its libext2fs dependencies are extracted from system.img automatically")
    ));

    public static List<Command> presets() {
        return PRESETS;
    }

    /**
     * Parses a typed console command into a {@link Command}. Returns null when the text is
     * empty, too long, or does not name a program under {@code /system/bin/}. No shell
     * operators are interpreted on the host: everything after the program is an argument.
     */
    public static Command parse(String text) {
        if (text == null || text.length() > MAX_COMMAND_CHARS) return null;
        List<String> parts = CommandLine.split(text.trim());
        if (parts.isEmpty()) return null;
        String program = parts.get(0);
        if (!program.startsWith(GUEST_BIN_PREFIX) || program.length() == GUEST_BIN_PREFIX.length()) return null;
        if (program.contains("..") || program.indexOf('\0') >= 0) return null;
        return new Command("Custom", program, parts.subList(1, parts.size()), "Typed command");
    }

    /** Context-free execution: materialise the program's libraries, then run it through the shim. */
    public static Outcome execute(File image, File guestRoot, File shim, String imageStamp,
                                  String program, List<String> args) {
        String line = program;
        for (String a : args) line += " " + a;
        if (shim == null || !shim.isFile()) {
            return new Outcome(false, false, false, -1, "", "Shim is not in this build", line);
        }
        if (!program.startsWith(GUEST_BIN_PREFIX) || program.contains("..")) {
            return new Outcome(false, false, false, -1, "", "Only programs under " + GUEST_BIN_PREFIX + " can run", line);
        }
        String err = NativeGuest.materialise(image, guestRoot, imageStamp, program);
        if (err != null) {
            return new Outcome(false, false, false, -1, "", err, line);
        }
        NativeGuest.Exec ex = NativeGuest.exec(shim, guestRoot, program, args, TIMEOUT_SECONDS);
        if (!ex.started) {
            return new Outcome(false, false, false, -1, ex.output,
                    "The shim could not be started" + (ex.error.isEmpty() ? "" : ": " + ex.error), line);
        }
        boolean ok = !ex.timedOut && ex.exitCode == 0;
        return new Outcome(ok, true, ex.timedOut, ex.exitCode, ex.output, "", line);
    }

    /** Runs a command against the installed image; returns an honest failure Outcome if not installed. */
    public static Outcome run(Context c, Command cmd) {
        File shim = NativeGuest.shimBinary(new File(c.getApplicationInfo().nativeLibraryDir));
        File root = NativeGuest.guestRoot(c);
        File image = NativeGuest.systemImage(c);
        if (!ImageStore.isInstalled(c) || image == null || !image.isFile()) {
            return new Outcome(false, false, false, -1, "",
                    "OpenHarmony is not installed yet — run Set up OpenHarmony first", cmd.line());
        }
        return execute(image, root, shim, AmityConfig.OHOS_ASSET_SHA256, cmd.program, cmd.args);
    }
}