package com.amity.app.core;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class DesktopTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @After
    public void resetSharedState() {
        Desktop.exited(0);
        Desktop.Install.reset();
    }

    private static void assertContains(String haystack, String needle) {
        assertTrue("expected to find: " + needle, haystack.contains(needle));
    }

    private static void write(File f, String text) throws IOException {
        File parent = f.getParentFile();
        if (parent != null) assertTrue(parent.isDirectory() || parent.mkdirs());
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    /** A files dir whose rootfs looks like a finished base Arch setup. */
    private ArchRootfs baseFs() throws IOException {
        ArchRootfs fs = new ArchRootfs(tmp.newFolder("files"));
        for (String rel : ArchRootfs.REQUIRED) write(new File(fs.rootfsDir(), rel), "x");
        write(fs.markerFile(), "version=test\n");
        return fs;
    }

    private static void addDesktopPrograms(ArchRootfs fs) throws IOException {
        for (String rel : Desktop.REQUIRED_PROGRAMS) write(new File(fs.rootfsDir(), rel), "x");
    }

    @Test
    public void installScriptSetsUpTheKeyringUpgradesAndInstallsEveryPackage() {
        String s = Desktop.INSTALL_SCRIPT;
        assertTrue(s.startsWith("#!/bin/bash\n"));
        assertContains(s, "pacman-key --init");
        assertContains(s, "pacman-key --populate archlinuxarm archlinux");
        assertContains(s, "pacman -Syu --noconfirm --ignore \"$IGNORE\"");
        assertContains(s, "grep -E '^(linux-aarch64|linux-firmware)'");
        assertContains(s, "pacman -S --noconfirm --needed ");
        for (String pkg : Desktop.PACKAGES) {
            assertContains(s, " " + pkg + " ");
        }
        assertContains(s, "pacman -Scc --noconfirm");
        for (String rel : Desktop.REQUIRED_PROGRAMS) {
            assertTrue("expected program check for " + rel,
                    s.contains(" /" + rel + " ") || s.contains(" /" + rel + ";"));
        }
        // Every step exits with its own code so the app can name the failing step.
        assertContains(s, "exit 10");
        assertContains(s, "exit 11");
        assertContains(s, "exit 12");
        assertContains(s, "exit 13");
        assertContains(s, "exit 14");
        // The -S line must be a single pacman command listing every package.
        int start = s.indexOf("pacman -S --noconfirm --needed ");
        int end = s.indexOf(" \\\n", start);
        assertTrue(end > start);
        String line = s.substring(start, end);
        for (String pkg : Desktop.PACKAGES) assertContains(" " + line + " ", " " + pkg + " ");
    }

    @Test
    public void phocIniMatchesThePhoneShapedOutput() {
        assertEquals("[output:X11-1]\nmode = 720x1560\nscale = 2\n", Desktop.PHOC_INI);
        assertEquals(720, Desktop.SCREEN_WIDTH);
        assertEquals(1560, Desktop.SCREEN_HEIGHT);
        assertEquals(2, Desktop.SCALE);
    }

    @Test
    public void sessionScriptWiresTheSoftwareRenderingChain() {
        String s = Desktop.SESSION_SCRIPT;
        assertTrue(s.startsWith("#!/bin/bash\n"));
        // Environment for software rendering on a virtual X display.
        assertContains(s, "export DISPLAY=:1");
        assertContains(s, "export WLR_BACKENDS=x11");
        assertContains(s, "export WLR_X11_OUTPUTS=1");
        assertContains(s, "export WLR_NO_HARDWARE_CURSORS=1");
        assertContains(s, "export WLR_RENDERER=pixman");
        assertContains(s, "export GSETTINGS_BACKEND=memory");
        assertContains(s, "export GSK_RENDERER=cairo");
        assertContains(s, "export GDK_BACKEND=wayland");
        assertContains(s, "export LIBGL_ALWAYS_SOFTWARE=1");
        assertContains(s, "export XDG_RUNTIME_DIR=\"$RUN/runtime\"");
        // Xvfb, x11vnc bound to localhost only, phoc, squeekboard and the phosh shell.
        assertContains(s, "Xvfb :1 -screen 0 720x1560x24 -ac -nolisten tcp -noreset");
        assertContains(s, "x11vnc -display :1 -rfbport 5950 -localhost -listen 127.0.0.1 -nopw -forever -shared");
        assertContains(s, "/dev/tcp/127.0.0.1/5950");
        assertContains(s, "phoc -v -S -C \"$RUN/phoc.ini\"");
        assertContains(s, "WAYLAND_DISPLAY=$(basename \"$sock\")");
        assertContains(s, "squeekboard >");
        assertContains(s, "/usr/lib/phosh/phosh >");
        assertContains(s, "while kill -0 \"$PHOC_PID\"");
        // Cleanup on exit or signal so no desktop process leaks past the session.
        assertContains(s, "trap cleanup EXIT");
        assertContains(s, "trap 'exit 143' TERM");
    }

    @Test
    public void commandsRunTheScriptsInsideTheGuestRunDirectory() {
        assertEquals("exec dbus-run-session -- /bin/bash /tmp/amity-desktop/session.sh",
                Desktop.sessionCommand());
        assertEquals("exec /bin/bash /tmp/amity-desktop/install.sh", Desktop.installCommand());
    }

    @Test
    public void sessionStateMovesFromStartingToRunningToExited() {
        Desktop.starting();
        Desktop.State a = Desktop.snapshot();
        assertTrue(a.running);
        assertEquals(-1, a.pid);
        assertEquals(0, a.exitCode);
        assertTrue(a.startedAt > 0);
        assertContains(Desktop.sessionLogTail(), "Starting the Phosh desktop session");

        Desktop.appendSessionLog("Xvfb is ready\n");
        Desktop.started(4321);
        Desktop.State b = Desktop.snapshot();
        assertTrue(b.running);
        assertEquals(4321, b.pid);
        assertEquals(a.startedAt, b.startedAt);
        assertEquals(a.serial, b.serial);
        assertContains(Desktop.sessionLogTail(), "proot started (pid 4321)");

        Desktop.exited(0);
        Desktop.State c = Desktop.snapshot();
        assertFalse(c.running);
        assertEquals(4321, c.pid);
        assertEquals(0, c.exitCode);
        assertEquals(a.startedAt, c.startedAt);
        assertTrue(c.serial > b.serial);
        assertContains(Desktop.sessionLogTail(), "Desktop session exited with code 0");

        // A new start clears the previous session log.
        Desktop.starting();
        assertFalse(Desktop.sessionLogTail().contains("Xvfb is ready"));
        assertTrue(Desktop.snapshot().running);
    }

    @Test
    public void logsKeepOnlyTheTail() {
        Desktop.appendSessionLog("old-session-marker\n");
        Desktop.starting();
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 6000; i++) big.append("0123456789");
        Desktop.appendSessionLog(big.toString());
        Desktop.appendSessionLog("the-end");
        String tail = Desktop.sessionLogTail();
        assertEquals(48 * 1024, tail.length());
        assertTrue(tail.endsWith("the-end"));
        assertFalse(tail.contains("old-session-marker"));

        Desktop.Install.begin("prepare", "start");
        Desktop.appendInstallLog(big.toString());
        Desktop.appendInstallLog("install-end");
        String installTail = Desktop.installLogTail();
        assertEquals(48 * 1024, installTail.length());
        assertTrue(installTail.endsWith("install-end"));
        assertFalse(installTail.contains("the-end"));
    }

    @Test
    public void installStateMovesThroughItsPhases() {
        Desktop.Install.reset();
        Desktop.Install.Snapshot s = Desktop.Install.snapshot();
        assertEquals(Desktop.Install.IDLE, s.status);
        assertEquals("", s.message);

        Desktop.appendInstallLog("stale output");
        Desktop.Install.begin("prepare", "Checking storage");
        s = Desktop.Install.snapshot();
        assertEquals(Desktop.Install.RUNNING, s.status);
        assertEquals("prepare", s.phase);
        assertEquals("Checking storage", s.message);
        assertFalse(Desktop.installLogTail().contains("stale output"));

        Desktop.Install.progress("packages", "downloading phosh");
        s = Desktop.Install.snapshot();
        assertEquals(Desktop.Install.RUNNING, s.status);
        assertEquals("packages", s.phase);
        assertEquals("downloading phosh", s.message);

        Desktop.Install.done("ready");
        s = Desktop.Install.snapshot();
        assertEquals(Desktop.Install.DONE, s.status);
        assertEquals("done", s.phase);

        Desktop.Install.fail("  ");
        s = Desktop.Install.snapshot();
        assertEquals(Desktop.Install.ERROR, s.status);
        assertEquals("error", s.phase);
        assertEquals("Unknown error", s.message);

        Desktop.Install.fail("boom");
        assertEquals("boom", Desktop.Install.snapshot().message);

        Desktop.Install.reset();
        assertEquals(Desktop.Install.IDLE, Desktop.Install.snapshot().status);
    }

    @Test
    public void markerTextNamesTheTargetAndEveryPackage() {
        String m = Desktop.markerText();
        assertContains(m, "version=" + AmityConfig.APP_VERSION + "\n");
        assertContains(m, "target=phosh\n");
        assertContains(m, "packages=" + String.join(",", Desktop.PACKAGES) + "\n");
        assertContains(m, "installed=");
        Map<String, String> parsed = ArchRootfs.parseMarker(m);
        assertEquals("phosh", parsed.get("target"));
    }

    @Test
    public void desktopIsInstalledOnlyWithBaseRootfsMarkerAndPrograms() throws IOException {
        ArchRootfs fs = baseFs();
        // Base rootfs only: not a desktop yet.
        assertFalse(Desktop.isInstalled(fs));
        File marker = Desktop.markerFile(fs);
        assertEquals(new File(fs.linuxDir(), Desktop.MARKER).getAbsoluteFile(), marker.getAbsoluteFile());

        // Marker but missing programs: still not installed.
        Desktop.writeMarker(fs);
        assertTrue(marker.isFile());
        assertFalse(Desktop.isInstalled(fs));
        Map<String, String> read = Desktop.readMarker(fs);
        assertEquals("phosh", read.get("target"));
        assertEquals(String.join(",", Desktop.PACKAGES), read.get("packages"));

        // Programs but no marker: not installed either.
        assertTrue(marker.delete());
        addDesktopPrograms(fs);
        assertTrue(Desktop.requiredPresent(fs));
        assertFalse(Desktop.isInstalled(fs));

        // Marker and programs together with the base rootfs: installed.
        Desktop.writeMarker(fs);
        assertTrue(Desktop.isInstalled(fs));
    }

    @Test
    public void requiredPresentNeedsEveryProgramAsAFile() throws IOException {
        ArchRootfs fs = baseFs();
        assertFalse(Desktop.requiredPresent(fs));
        File phoc = new File(fs.rootfsDir(), "usr/bin/phoc");
        assertTrue(phoc.createNewFile());
        assertFalse(Desktop.requiredPresent(fs)); // the others are still missing
        addDesktopPrograms(fs);
        assertTrue(Desktop.requiredPresent(fs));

        // A directory where a program is expected does not count.
        assertTrue(phoc.delete());
        assertTrue(phoc.mkdirs());
        assertFalse(Desktop.requiredPresent(fs));
        assertFalse(Desktop.isInstalled(fs));
    }

    @Test
    public void desktopFilesLiveUnderTheRootfsTmpDirectory() throws IOException {
        ArchRootfs fs = baseFs();
        File run = new File(new File(fs.rootfsDir(), "tmp"), "amity-desktop");
        assertEquals(run.getAbsoluteFile(), Desktop.runtimeDir(fs).getAbsoluteFile());
        assertEquals(new File(run, "session.sh").getAbsoluteFile(), Desktop.sessionScript(fs).getAbsoluteFile());
        assertEquals(new File(run, "phoc.ini").getAbsoluteFile(), Desktop.phocIni(fs).getAbsoluteFile());
        assertEquals(new File(run, "install.sh").getAbsoluteFile(), Desktop.installScript(fs).getAbsoluteFile());

        Desktop.prepareSessionFiles(fs);
        Desktop.prepareInstallFiles(fs);
        assertEquals(Desktop.SESSION_SCRIPT, new String(Files.readAllBytes(Desktop.sessionScript(fs).toPath()),
                StandardCharsets.UTF_8));
        assertEquals(Desktop.PHOC_INI, new String(Files.readAllBytes(Desktop.phocIni(fs).toPath()),
                StandardCharsets.UTF_8));
        assertEquals(Desktop.INSTALL_SCRIPT, new String(Files.readAllBytes(Desktop.installScript(fs).toPath()),
                StandardCharsets.UTF_8));

        // Without the files (no marker), reading the desktop marker is empty rather than an error.
        ArchRootfs fresh = new ArchRootfs(tmp.newFolder("fresh"));
        assertTrue(Desktop.readMarker(fresh).isEmpty());
        assertFalse(Desktop.isInstalled(fresh));
        assertTrue(Desktop.MIN_FREE_BYTES >= 5L * 1024L * 1024L * 1024L);
    }
}
