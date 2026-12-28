package com.amity.app.core;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ProotTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static int indexOf(List<String> list, String value) {
        return list.indexOf(value);
    }

    @Test
    public void argvPutsProotFlagsFirstAndTheCommandLast() throws IOException {
        ArchRootfs fs = new ArchRootfs(tmp.newFolder("files"));
        File proot = new File(tmp.getRoot(), "libproot.so");
        String cmd = "pacman -Sy && echo done";

        List<String> a = Proot.argv(fs, proot, "/etc", cmd);

        assertEquals(proot.getAbsolutePath(), a.get(0));
        assertEquals(cmd, a.get(a.size() - 1));
        assertTrue(a.contains("--kill-on-exit"));
        assertTrue(a.contains("--link2symlink"));
        assertTrue(a.contains("--root-id"));
        assertTrue(a.contains("--rootfs=" + fs.rootfsDir().getAbsolutePath()));
        assertTrue(a.contains("--cwd=/etc"));
        for (String bind : new String[]{"--bind=/dev", "--bind=/dev/urandom:/dev/random", "--bind=/proc",
                "--bind=/proc/self/fd:/dev/fd", "--bind=/proc/self/fd/0:/dev/stdin",
                "--bind=/proc/self/fd/1:/dev/stdout", "--bind=/proc/self/fd/2:/dev/stderr", "--bind=/sys"}) {
            assertTrue(bind, a.contains(bind));
        }

        int env = a.indexOf("/usr/bin/env");
        int bash = a.indexOf("/bin/bash");
        int lc = a.indexOf("-lc");
        assertTrue("binds come before /usr/bin/env", a.indexOf("--bind=/sys") < env);
        assertTrue(env > 0 && env < bash && bash < lc && lc == a.size() - 2);
        assertEquals("-i", a.get(env + 1));
        // env -i then only the variables the guest should see.
        assertTrue(a.subList(env + 2, bash).contains("HOME=/root"));
        assertTrue(a.subList(env + 2, bash).contains("LANG=C.UTF-8"));
        assertTrue(a.subList(env + 2, bash).contains("PATH=" + Proot.GUEST_PATH));
        assertTrue(a.subList(env + 2, bash).contains("TERM=xterm-256color"));
        assertTrue(a.subList(env + 2, bash).contains("TMPDIR=/tmp"));
        assertEquals(5, bash - (env + 2));
        // No faked kernel release and no Android environment leaking into the guest.
        for (String s : a) {
            assertFalse(s, s.startsWith("--kernel-release"));
            assertFalse(s, s.startsWith("ANDROID_"));
        }
        assertTrue(Proot.GUEST_PATH.startsWith("/usr/local/sbin"));
        assertTrue(Proot.GUEST_PATH.endsWith("/bin"));
    }

    @Test
    public void environmentRedirectsProotsCompiledInTermuxPaths() throws IOException {
        ArchRootfs fs = new ArchRootfs(tmp.newFolder("files"));
        Map<String, String> env = Proot.environment(fs);
        assertEquals(4, env.size());
        assertEquals(fs.libDir().getAbsolutePath(), env.get("LD_LIBRARY_PATH"));
        assertEquals(fs.loaderFile().getAbsolutePath(), env.get("PROOT_LOADER"));
        assertEquals(fs.tmpDir().getAbsolutePath(), env.get("PROOT_TMP_DIR"));
        assertEquals(fs.l2sDir().getAbsolutePath(), env.get("PROOT_L2S_DIR"));
        for (String v : env.values()) {
            assertFalse(v, v.contains("com.termux"));
        }
    }

    @Test
    public void pacmanGetsALongerTimeout() {
        assertEquals(Proot.COMMAND_TIMEOUT_SECONDS, Proot.timeoutSeconds("ls -la /"));
        assertEquals(Proot.COMMAND_TIMEOUT_SECONDS, Proot.timeoutSeconds(null));
        assertEquals(Proot.COMMAND_TIMEOUT_SECONDS, Proot.timeoutSeconds(""));
        assertEquals(Proot.PACMAN_TIMEOUT_SECONDS, Proot.timeoutSeconds("pacman -Sy"));
        assertEquals(Proot.PACMAN_TIMEOUT_SECONDS, Proot.timeoutSeconds("sudo pacman -Syu --noconfirm"));
        assertTrue(Proot.PACMAN_TIMEOUT_SECONDS > Proot.COMMAND_TIMEOUT_SECONDS);
        assertTrue(Proot.COMMAND_TIMEOUT_SECONDS >= 60);
    }

    @Test
    public void nativeLibraryNamesMatchTheOnDiskPackaging() {
        assertEquals("libproot.so", Proot.PROOT_LIB);
        assertEquals("libproot-loader.so", Proot.LOADER_LIB);
        assertEquals("libtalloc.so", Proot.TALLOC_LIB);
        assertEquals("libandroid-shmem.so", Proot.SHMEM_LIB);
    }
}
