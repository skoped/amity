package com.amity.app.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;

/**
 * Constants, generated scripts, marker rules and process-wide state for the optional
 * Phosh desktop. Pure Java so scripts and marker rules are unit-tested on the host.
 *
 * <p>The desktop is not a booted OS: Xvfb provides an X display, phoc (wlroots) runs as a Wayland
 * compositor on X11, phosh attaches as the shell, x11vnc exports the X display to localhost, and
 * the Android app shows it through its own RFB client. Everything runs inside one proot session.
 */
public final class Desktop {
    private Desktop() {}

    public static final int VNC_PORT = 5950;
    public static final int SCREEN_WIDTH = 720;
    public static final int SCREEN_HEIGHT = 1560;
    public static final int SCREEN_DEPTH = 24;
    public static final int SCALE = 2;

    /** Guest-side runtime directory (inside the rootfs /tmp). */
    public static final String GUEST_RUN_DIR = "/tmp/amity-desktop";
    /** Marker in files/linux/ written after a successful desktop package install. */
    public static final String MARKER = "desktop-marker";
    /** Room for downloaded packages, the package cache and the unpacked desktop files. */
    public static final long MIN_FREE_BYTES = 5L * 1024L * 1024L * 1024L;

    /** Packages installed on top of the base rootfs. */
    public static final String[] PACKAGES = {
            "phosh", "phoc", "squeekboard", "phosh-mobile-settings", "gnome-console",
            "xorg-server-xvfb", "x11vnc", "xkeyboard-config", "dbus", "mesa",
            "xdg-desktop-portal-phosh"
    };

    /** Programs that must be executable before the desktop counts as installed. */
    public static final String[] REQUIRED_PROGRAMS = {
            "usr/bin/phoc",
            "usr/lib/phosh/phosh",
            "usr/bin/squeekboard",
            "usr/bin/Xvfb",
            "usr/bin/x11vnc",
            "usr/bin/dbus-run-session",
    };

    public static final String PACKAGE_SUMMARY =
            "Phosh 0.59 shell, Phoc compositor, Squeekboard keyboard, GNOME Console, Xvfb and x11vnc "
                    + "(about 525 packages in total)";

    /** Script the install service runs inside the rootfs. */
    public static final String INSTALL_SCRIPT =
            "#!/bin/bash\n"
            + "set -u\n"
            + "say() { echo \"[amity-desktop-install] $*\"; }\n"
            + "\n"
            + "say \"Initialising the pacman keyring\"\n"
            + "pacman-key --init || { say \"ERROR: pacman-key --init failed\"; exit 10; }\n"
            + "pacman-key --populate archlinuxarm archlinux || { say \"ERROR: pacman-key --populate failed\"; exit 11; }\n"
            + "\n"
            + "say \"Upgrading installed packages (linux-aarch64 and linux-firmware are kept)\"\n"
            + "IGNORE=$(pacman -Qq 2>/dev/null | grep -E '^(linux-aarch64|linux-firmware)' | paste -sd, -)\n"
            + "if [ -n \"$IGNORE\" ]; then\n"
            + "  pacman -Syu --noconfirm --ignore \"$IGNORE\" || { say \"ERROR: pacman -Syu failed\"; exit 12; }\n"
            + "else\n"
            + "  pacman -Syu --noconfirm || { say \"ERROR: pacman -Syu failed\"; exit 12; }\n"
            + "fi\n"
            + "\n"
            + "say \"Installing Phosh and its desktop packages\"\n"
            + "pacman -S --noconfirm --needed " + String.join(" ", PACKAGES) + " \\\n"
            + "  || { say \"ERROR: pacman -S failed\"; exit 13; }\n"
            + "\n"
            + "say \"Cleaning the package cache\"\n"
            + "pacman -Scc --noconfirm >/dev/null 2>&1 || true\n"
            + "\n"
            + "for f in " + String.join(" ", guestPaths(REQUIRED_PROGRAMS)) + "; do\n"
            + "  if [ ! -x \"$f\" ]; then say \"ERROR: expected program is missing: $f\"; exit 14; fi\n"
            + "done\n"
            + "say \"Desktop packages are installed\"\n";

    /** Config for phoc: a 720x1560 phone-shaped output at scale 2 (360x780 logical pixels). */
    public static final String PHOC_INI =
            "[output:X11-1]\n"
            + "mode = " + SCREEN_WIDTH + "x" + SCREEN_HEIGHT + "\n"
            + "scale = " + SCALE + "\n";

    /** Session script run under dbus-run-session by DesktopService. */
    public static final String SESSION_SCRIPT =
            "#!/bin/bash\n"
            + "set -u\n"
            + "RUN=/tmp/amity-desktop\n"
            + "export HOME=/root\n"
            + "export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin\n"
            + "export XDG_RUNTIME_DIR=\"$RUN/runtime\"\n"
            + "export XDG_SESSION_TYPE=wayland\n"
            + "export XDG_CURRENT_DESKTOP=Phosh:GNOME\n"
            + "export XDG_SESSION_DESKTOP=phosh\n"
            + "export GSETTINGS_BACKEND=memory\n"
            + "export GSK_RENDERER=cairo\n"
            + "export GDK_BACKEND=wayland\n"
            + "export DISPLAY=:1\n"
            + "export WLR_BACKENDS=x11\n"
            + "export WLR_X11_OUTPUTS=1\n"
            + "export WLR_NO_HARDWARE_CURSORS=1\n"
            + "export WLR_RENDERER=pixman\n"
            + "export LIBGL_ALWAYS_SOFTWARE=1\n"
            + "\n"
            + "say() { echo \"[amity-desktop] $*\"; }\n"
            + "dump_logs() {\n"
            + "  for name in phosh phoc squeekboard x11vnc xvfb; do\n"
            + "    say \"--- $name.log (last 12 lines) ---\"\n"
            + "    tail -n 12 \"$RUN/$name.log\" 2>/dev/null\n"
            + "  done\n"
            + "}\n"
            + "\n"
            + "XVFB_PID=\"\"; X11VNC_PID=\"\"; PHOC_PID=\"\"; OSK_PID=\"\"; PHOSH_PID=\"\"\n"
            + "cleanup() {\n"
            + "  trap - EXIT TERM INT HUP\n"
            + "  say \"Stopping the desktop session\"\n"
            + "  for pid in \"$PHOSH_PID\" \"$OSK_PID\" \"$PHOC_PID\" \"$X11VNC_PID\" \"$XVFB_PID\"; do\n"
            + "    if [ -n \"$pid\" ]; then kill \"$pid\" 2>/dev/null || true; fi\n"
            + "  done\n"
            + "  wait 2>/dev/null || true\n"
            + "}\n"
            + "trap cleanup EXIT\n"
            + "trap 'exit 143' TERM\n"
            + "trap 'exit 130' INT\n"
            + "trap 'exit 129' HUP\n"
            + "\n"
            + "mkdir -p \"$RUN\" \"$XDG_RUNTIME_DIR\" /tmp/.X11-unix\n"
            + "chmod 700 \"$XDG_RUNTIME_DIR\"\n"
            + "rm -f \"$XDG_RUNTIME_DIR\"/wayland-* /tmp/.X1-lock /tmp/.X11-unix/X1\n"
            + "\n"
            + "say \"Starting Xvfb on :1 (720x1560x24)\"\n"
            + "Xvfb :1 -screen 0 720x1560x24 -ac -nolisten tcp -noreset >\"$RUN/xvfb.log\" 2>&1 &\n"
            + "XVFB_PID=$!\n"
            + "tries=0\n"
            + "while [ ! -S /tmp/.X11-unix/X1 ]; do\n"
            + "  if ! kill -0 \"$XVFB_PID\" 2>/dev/null; then\n"
            + "    say \"ERROR: Xvfb exited during startup\"; dump_logs; exit 20\n"
            + "  fi\n"
            + "  tries=$((tries + 1))\n"
            + "  if [ \"$tries\" -ge 100 ]; then say \"ERROR: Xvfb did not open display :1\"; dump_logs; exit 21; fi\n"
            + "  sleep 0.1\n"
            + "done\n"
            + "say \"Xvfb is ready\"\n"
            + "\n"
            + "say \"Starting x11vnc on 127.0.0.1:5950\"\n"
            + "x11vnc -display :1 -rfbport 5950 -localhost -listen 127.0.0.1 -nopw -forever -shared -quiet -noxdamage -desktop \"Amity Phosh\" >\"$RUN/x11vnc.log\" 2>&1 &\n"
            + "X11VNC_PID=$!\n"
            + "tries=0\n"
            + "while ! (exec 3<>/dev/tcp/127.0.0.1/5950) 2>/dev/null; do\n"
            + "  if ! kill -0 \"$X11VNC_PID\" 2>/dev/null; then\n"
            + "    say \"ERROR: x11vnc exited during startup\"; dump_logs; exit 22\n"
            + "  fi\n"
            + "  tries=$((tries + 1))\n"
            + "  if [ \"$tries\" -ge 100 ]; then say \"ERROR: x11vnc did not open port 5950\"; dump_logs; exit 23; fi\n"
            + "  sleep 0.1\n"
            + "done\n"
            + "say \"x11vnc is ready\"\n"
            + "\n"
            + "say \"Starting phoc (Wayland compositor on the X11 backend, pixman renderer)\"\n"
            + "phoc -v -S -C \"$RUN/phoc.ini\" >\"$RUN/phoc.log\" 2>&1 &\n"
            + "PHOC_PID=$!\n"
            + "WAYLAND_DISPLAY=\"\"\n"
            + "tries=0\n"
            + "while [ -z \"$WAYLAND_DISPLAY\" ]; do\n"
            + "  if ! kill -0 \"$PHOC_PID\" 2>/dev/null; then\n"
            + "    say \"ERROR: phoc exited during startup\"; dump_logs; exit 30\n"
            + "  fi\n"
            + "  for sock in \"$XDG_RUNTIME_DIR\"/wayland-*; do\n"
            + "    if [ -S \"$sock\" ]; then WAYLAND_DISPLAY=$(basename \"$sock\"); break; fi\n"
            + "  done\n"
            + "  if [ -z \"$WAYLAND_DISPLAY\" ]; then\n"
            + "    tries=$((tries + 1))\n"
            + "    if [ \"$tries\" -ge 150 ]; then say \"ERROR: phoc did not create a Wayland socket\"; dump_logs; exit 31; fi\n"
            + "    sleep 0.1\n"
            + "  fi\n"
            + "done\n"
            + "export WAYLAND_DISPLAY\n"
            + "say \"Wayland socket $WAYLAND_DISPLAY is ready\"\n"
            + "sleep 1\n"
            + "\n"
            + "say \"Starting squeekboard (on-screen keyboard)\"\n"
            + "squeekboard >\"$RUN/squeekboard.log\" 2>&1 &\n"
            + "OSK_PID=$!\n"
            + "sleep 1\n"
            + "\n"
            + "say \"Starting phosh\"\n"
            + "/usr/lib/phosh/phosh >\"$RUN/phosh.log\" 2>&1 &\n"
            + "PHOSH_PID=$!\n"
            + "sleep 1\n"
            + "if ! kill -0 \"$PHOSH_PID\" 2>/dev/null; then\n"
            + "  say \"ERROR: phosh exited during startup\"; dump_logs; exit 32\n"
            + "fi\n"
            + "say \"Phosh session is up\"\n"
            + "\n"
            + "while kill -0 \"$PHOC_PID\" 2>/dev/null && kill -0 \"$PHOSH_PID\" 2>/dev/null \\\n"
            + "    && kill -0 \"$X11VNC_PID\" 2>/dev/null && kill -0 \"$XVFB_PID\" 2>/dev/null; do\n"
            + "  sleep 1\n"
            + "done\n"
            + "say \"A desktop process exited; stopping the session\"\n"
            + "dump_logs\n"
            + "exit 1\n";

    private static String[] guestPaths(String[] rel) {
        String[] out = new String[rel.length];
        for (int i = 0; i < rel.length; i++) out[i] = "/" + rel[i];
        return out;
    }

    // ---- Session process state ---------------------------------------------------------

    public static final class State {
        public final boolean running;
        public final int pid;
        public final int exitCode;
        public final long startedAt;
        public final long serial;

        State(boolean running, int pid, int exitCode, long startedAt, long serial) {
            this.running = running;
            this.pid = pid;
            this.exitCode = exitCode;
            this.startedAt = startedAt;
            this.serial = serial;
        }
    }

    private static final int MAX_LOG = 48 * 1024;
    private static volatile State current = new State(false, -1, 0, 0, 0);
    private static final StringBuilder INSTALL_LOG = new StringBuilder();
    private static final StringBuilder SESSION_LOG = new StringBuilder();
    private static long serial = 0;

    private static void append(StringBuilder sb, String s) {
        if (s == null || s.isEmpty()) return;
        sb.append(s);
        if (sb.length() > MAX_LOG) sb.delete(0, sb.length() - MAX_LOG);
    }

    private static String tail(StringBuilder sb) {
        return sb.toString();
    }

    public static synchronized void starting() {
        serial++;
        current = new State(true, -1, 0, System.currentTimeMillis(), serial);
        SESSION_LOG.setLength(0);
        append(SESSION_LOG, "Starting the Phosh desktop session...\n");
    }

    public static synchronized void started(int pid) {
        State old = current;
        current = new State(true, pid, 0, old.startedAt == 0 ? System.currentTimeMillis() : old.startedAt, old.serial);
        append(SESSION_LOG, "proot started (pid " + pid + ")\n");
    }

    public static synchronized void exited(int code) {
        State old = current;
        serial++;
        current = new State(false, old.pid, code, old.startedAt, serial);
        append(SESSION_LOG, "\nDesktop session exited with code " + code + "\n");
    }

    public static State snapshot() {
        return current;
    }

    public static synchronized void appendSessionLog(String s) {
        append(SESSION_LOG, s);
    }

    public static synchronized String sessionLogTail() {
        return tail(SESSION_LOG);
    }

    public static synchronized void appendInstallLog(String s) {
        append(INSTALL_LOG, s);
    }

    public static synchronized String installLogTail() {
        return tail(INSTALL_LOG);
    }

    /** Process-wide install progress; the home screen polls it like {@link Setup}. */
    public static final class Install {
        private Install() {}

        public static final int IDLE = 0;
        public static final int RUNNING = 1;
        public static final int DONE = 2;
        public static final int ERROR = 3;

        public static final class Snapshot {
            public final int status;
            public final String phase;
            public final String message;

            Snapshot(int status, String phase, String message) {
                this.status = status;
                this.phase = phase;
                this.message = message;
            }
        }

        private static volatile Snapshot current = new Snapshot(IDLE, "", "");

        public static synchronized void begin(String phase, String message) {
            INSTALL_LOG.setLength(0);
            current = new Snapshot(RUNNING, phase, message == null ? "" : message);
        }

        public static synchronized void progress(String phase, String message) {
            current = new Snapshot(RUNNING, phase, message == null ? "" : message);
        }

        public static synchronized void done(String message) {
            current = new Snapshot(DONE, "done", message == null ? "" : message);
        }

        public static synchronized void fail(String message) {
            current = new Snapshot(ERROR, "error",
                    message == null || message.trim().isEmpty() ? "Unknown error" : message);
        }

        public static synchronized void reset() {
            current = new Snapshot(IDLE, "", "");
        }

        public static Snapshot snapshot() {
            return current;
        }
    }

    // ---- Files and marker --------------------------------------------------------------

    public static File runtimeDir(ArchRootfs fs) {
        return new File(new File(fs.rootfsDir(), "tmp"), "amity-desktop");
    }

    public static File sessionScript(ArchRootfs fs) {
        return new File(runtimeDir(fs), "session.sh");
    }

    public static File phocIni(ArchRootfs fs) {
        return new File(runtimeDir(fs), "phoc.ini");
    }

    public static File installScript(ArchRootfs fs) {
        return new File(runtimeDir(fs), "install.sh");
    }

    public static File markerFile(ArchRootfs fs) {
        return new File(fs.linuxDir(), MARKER);
    }

    public static String sessionCommand() {
        return "exec dbus-run-session -- /bin/bash " + GUEST_RUN_DIR + "/session.sh";
    }

    public static String installCommand() {
        return "exec /bin/bash " + GUEST_RUN_DIR + "/install.sh";
    }

    private static void writeText(File f, String text) throws IOException {
        File parent = f.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("Cannot create " + parent);
        }
        try (OutputStream out = new FileOutputStream(f)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    public static void prepareSessionFiles(ArchRootfs fs) throws IOException {
        writeText(sessionScript(fs), SESSION_SCRIPT);
        writeText(phocIni(fs), PHOC_INI);
    }

    public static void prepareInstallFiles(ArchRootfs fs) throws IOException {
        writeText(installScript(fs), INSTALL_SCRIPT);
    }

    public static boolean requiredPresent(ArchRootfs fs) {
        if (fs == null || !fs.rootfsDir().isDirectory()) return false;
        for (String rel : REQUIRED_PROGRAMS) {
            if (!new File(fs.rootfsDir(), rel).isFile()) return false;
        }
        return true;
    }

    public static boolean isInstalled(ArchRootfs fs) {
        return fs.isInstalled() && markerFile(fs).isFile() && requiredPresent(fs);
    }

    public static String markerText() {
        return "version=" + AmityConfig.APP_VERSION + "\n"
                + "target=phosh\n"
                + "packages=" + String.join(",", PACKAGES) + "\n"
                + "installed=" + Instant.now().truncatedTo(ChronoUnit.SECONDS) + "\n";
    }

    public static void writeMarker(ArchRootfs fs) throws IOException {
        writeText(markerFile(fs), markerText());
    }

    /** Reads the desktop marker as key/value pairs; returns an empty map when absent. */
    public static Map<String, String> readMarker(ArchRootfs fs) {
        File f = markerFile(fs);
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
}
