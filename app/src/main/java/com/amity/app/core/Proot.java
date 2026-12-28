package com.amity.app.core;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Command line and environment for running one guest command through proot (a no-root,
 * ptrace-based chroot). Pure Java so the argument list is unit-tested on the host.
 */
public final class Proot {
    private Proot() {}

    // Names in the APK's nativeLibraryDir. Android only extracts files called lib*.so, so
    // proot's pieces are packaged under these names and copied to where proot expects them.
    public static final String PROOT_LIB = "libproot.so";
    public static final String LOADER_LIB = "libproot-loader.so";
    public static final String TALLOC_LIB = "libtalloc.so";
    public static final String SHMEM_LIB = "libandroid-shmem.so";

    public static final String HOME = ShellSession.HOME;
    public static final String GUEST_PATH =
            "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin";
    public static final String TERM = "xterm-256color";

    /** Ordinary commands are stopped after this many seconds. */
    public static final int COMMAND_TIMEOUT_SECONDS = 120;
    /** pacman downloads packages and runs hooks, so it gets much longer. */
    public static final int PACMAN_TIMEOUT_SECONDS = 900;

    /**
     * Full argv for one non-interactive command:
     * proot (fake root, Arch rootfs, host /dev /proc /sys bound in) -> env -i -> bash -lc <command>.
     *
     * <p>The bindings and the clean {@code env -i} environment follow proot-distro, the proven
     * Termux setup for running an Arch Linux ARM rootfs on an unrooted Android phone.
     */
    public static List<String> argv(ArchRootfs fs, File prootBinary, String cwd, String command) {
        List<String> a = new ArrayList<>();
        a.add(prootBinary.getAbsolutePath());
        a.add("--kill-on-exit");
        a.add("--link2symlink");
        a.add("--root-id");
        a.add("--rootfs=" + fs.rootfsDir().getAbsolutePath());
        a.add("--cwd=" + cwd);
        a.add("--bind=/dev");
        a.add("--bind=/dev/urandom:/dev/random");
        a.add("--bind=/proc");
        a.add("--bind=/proc/self/fd:/dev/fd");
        a.add("--bind=/proc/self/fd/0:/dev/stdin");
        a.add("--bind=/proc/self/fd/1:/dev/stdout");
        a.add("--bind=/proc/self/fd/2:/dev/stderr");
        a.add("--bind=/sys");
        a.add("/usr/bin/env");
        a.add("-i");
        a.add("HOME=" + HOME);
        a.add("LANG=C.UTF-8");
        a.add("PATH=" + GUEST_PATH);
        a.add("TERM=" + TERM);
        a.add("TMPDIR=/tmp");
        a.add("/bin/bash");
        a.add("-lc");
        a.add(command);
        return a;
    }

    /**
     * Environment of the proot process itself. The Termux proot binary links against
     * libtalloc.so.2 and libandroid-shmem.so and has Termux's loader path and temp directory
     * compiled in, so all of them are redirected to Amity's copies.
     */
    public static Map<String, String> environment(ArchRootfs fs) {
        Map<String, String> env = new LinkedHashMap<>();
        env.put("LD_LIBRARY_PATH", fs.libDir().getAbsolutePath());
        env.put("PROOT_LOADER", fs.loaderFile().getAbsolutePath());
        env.put("PROOT_TMP_DIR", fs.tmpDir().getAbsolutePath());
        env.put("PROOT_L2S_DIR", fs.l2sDir().getAbsolutePath());
        return env;
    }

    /** Seconds allowed for {@code command}: pacman gets {@link #PACMAN_TIMEOUT_SECONDS}, the rest 120. */
    public static int timeoutSeconds(String command) {
        String c = command == null ? "" : command.trim();
        return c.contains("pacman") ? PACMAN_TIMEOUT_SECONDS : COMMAND_TIMEOUT_SECONDS;
    }
}
