package com.amity.app.core;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class ShellSessionTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void recognisesCdLines() {
        assertTrue(ShellSession.isCd("cd"));
        assertTrue(ShellSession.isCd("cd /etc"));
        assertTrue(ShellSession.isCd("  cd ..  "));
        assertTrue(ShellSession.isCd("cd\t/etc"));
        assertFalse(ShellSession.isCd("cdrom"));
        assertFalse(ShellSession.isCd("cdx /etc"));
        assertFalse(ShellSession.isCd("echo cd"));
        assertFalse(ShellSession.isCd(""));
        assertFalse(ShellSession.isCd(null));
    }

    @Test
    public void recognisesClearOnly() {
        assertTrue(ShellSession.isClear("clear"));
        assertTrue(ShellSession.isClear("  clear  "));
        assertFalse(ShellSession.isClear("clearer"));
        assertFalse(ShellSession.isClear("echo clear"));
        assertFalse(ShellSession.isClear(null));
    }

    @Test
    public void cdArgumentIsWhateverFollowsCd() {
        assertEquals("/etc", ShellSession.cdArgument("cd /etc"));
        assertEquals("..", ShellSession.cdArgument("  cd   ..  "));
        assertEquals("/root/my dir", ShellSession.cdArgument("cd /root/my dir"));
        assertEquals("", ShellSession.cdArgument("cd"));
        assertEquals("", ShellSession.cdArgument(null));
    }

    @Test
    public void normalizeResolvesDotsAndSlashesAndNeverGoesAboveRoot() {
        assertEquals("/usr/bin", ShellSession.normalize("/etc/../usr//bin/"));
        assertEquals("/", ShellSession.normalize("/../../.."));
        assertEquals("/", ShellSession.normalize("/"));
        assertEquals("/a/b", ShellSession.normalize("/a/./b"));
        assertEquals("/etc", ShellSession.normalize("//etc"));
        assertNull(ShellSession.normalize("etc/passwd"));
        assertNull(ShellSession.normalize(null));
        assertNull(ShellSession.normalize(""));
    }

    @Test
    public void resolveCdFollowsTheShellRulesForTheHomeDirectory() {
        assertEquals("/root", ShellSession.resolveCd("/etc", ""));
        assertEquals("/root", ShellSession.resolveCd("/etc", "   "));
        assertEquals("/root", ShellSession.resolveCd("/etc", "~"));
        assertEquals("/root/projects", ShellSession.resolveCd("/etc", "~/projects"));
        assertEquals("/", ShellSession.resolveCd("/etc", "~/../"));
        assertEquals("/usr", ShellSession.resolveCd("/etc", "../usr"));
        assertEquals("/etc/usr", ShellSession.resolveCd("/etc", "usr"));
        assertEquals("/", ShellSession.resolveCd("/", ".."));
        assertEquals("/usr/bin", ShellSession.resolveCd("/", "/usr//bin/"));
        assertEquals("/etc", ShellSession.resolveCd("/etc", "'/etc'"));
        assertEquals("/root/my dir", ShellSession.resolveCd("/root", "\"/root/my dir\""));
        assertEquals("/etc/-", ShellSession.resolveCd("/etc", "-"));
        // A broken current directory falls back to the home directory.
        assertEquals("/srv", ShellSession.resolveCd("relative", "/srv"));
    }

    @Test
    public void cwdExistsChecksTheRootfsAndAcceptsBoundHostDirectories() throws IOException {
        File rootfs = tmp.newFolder("rootfs");
        assertTrue(new File(rootfs, "usr/bin").mkdirs());
        assertTrue(new File(rootfs, "etc").mkdirs());

        assertTrue(ShellSession.cwdExists(rootfs, "/"));
        assertTrue(ShellSession.cwdExists(rootfs, "/usr"));
        assertTrue(ShellSession.cwdExists(rootfs, "/usr/bin"));
        assertTrue(ShellSession.cwdExists(rootfs, "/etc"));
        assertFalse(ShellSession.cwdExists(rootfs, "/usr/bin/pacman-not-a-dir"));
        assertFalse(ShellSession.cwdExists(rootfs, "/missing"));
        assertFalse(ShellSession.cwdExists(rootfs, "usr"));
        assertFalse(ShellSession.cwdExists(rootfs, null));

        // /proc, /dev and /sys are bound from the host by proot at run time.
        assertTrue(ShellSession.cwdExists(rootfs, "/proc"));
        assertTrue(ShellSession.cwdExists(rootfs, "/proc/self/fd"));
        assertTrue(ShellSession.cwdExists(rootfs, "/dev"));
        assertTrue(ShellSession.cwdExists(rootfs, "/sys/class"));
        assertFalse(ShellSession.cwdExists(rootfs, "/procfoo"));
        assertFalse(ShellSession.cwdExists(rootfs, "/devices"));
        assertFalse(ShellSession.cwdExists(rootfs, "/system"));
    }

    @Test
    public void promptShowsHomeAsTilde() {
        assertEquals("root@amity:~# ", ShellSession.prompt("/root"));
        assertEquals("root@amity:~# ", ShellSession.prompt(null));
        assertEquals("root@amity:~/projects# ", ShellSession.prompt("/root/projects"));
        assertEquals("root@amity:/etc# ", ShellSession.prompt("/etc"));
        assertEquals("root@amity:/# ", ShellSession.prompt("/"));
        assertEquals("root@amity:/# ", ShellSession.prompt("/root/.."));
        assertEquals("root@amity:/rootx# ", ShellSession.prompt("/rootx"));
    }
}
