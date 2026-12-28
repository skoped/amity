package com.amity.app.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Layout of Amity's Arch Linux ARM installation. Everything lives in the app's private files
 * directory, so no permission is needed and nothing is shared with other apps:
 *
 * <pre>
 *   files/linux/rootfs/                 the Arch root (usr/, etc/, ...; pacman, bash, glibc)
 *   files/linux/rootfs/.amity-rootfs    marker written after a verified extraction
 *   files/linux/staging/                extraction target before it is moved into place
 *   files/linux/lib/                    libtalloc.so.2 and libandroid-shmem.so for the proot binary
 *   files/linux/proot/loader            proot's guest loader
 *   files/linux/tmp/                    PROOT_TMP_DIR (proot keeps its memfd/temp files here)
 *   files/linux/l2s/                    PROOT_L2S_DIR (storage of the --link2symlink extension)
 *   files/linux/ArchLinuxARM-aarch64-latest.tar.gz.part   resumable download
 * </pre>
 *
 * Pure Java (no Android APIs) so the layout rules are unit-tested on the host.
 */
public final class ArchRootfs {
    /** Marker written into the rootfs once extraction has finished and was checked. */
    public static final String MARKER = ".amity-rootfs";

    /** Files that must exist for a directory to count as an unpacked Arch Linux ARM root. */
    public static final String[] REQUIRED = {
            "usr/bin/pacman",
            "usr/bin/bash",
            "usr/bin/env",
            "etc/pacman.conf",
            "usr/lib/ld-linux-aarch64.so.1",
    };

    /**
     * Resolver written at setup. Android has no /etc/resolv.conf and the rootfs one is a symlink
     * into systemd's runtime directory, which never exists here, so glibc would have no name
     * server. These are the same public resolvers proot-distro uses by default.
     */
    public static final String RESOLV_CONF = "nameserver 8.8.8.8\nnameserver 8.8.4.4\n";

    private final File filesDir;

    public ArchRootfs(File filesDir) {
        this.filesDir = filesDir;
    }

    public File linuxDir() {
        return new File(filesDir, "linux");
    }

    public File rootfsDir() {
        return new File(linuxDir(), "rootfs");
    }

    public File stagingDir() {
        return new File(linuxDir(), "staging");
    }

    public File libDir() {
        return new File(linuxDir(), "lib");
    }

    public File prootDir() {
        return new File(linuxDir(), "proot");
    }

    public File loaderFile() {
        return new File(prootDir(), "loader");
    }

    public File tmpDir() {
        return new File(linuxDir(), "tmp");
    }

    public File l2sDir() {
        return new File(linuxDir(), "l2s");
    }

    public File archivePart() {
        return new File(linuxDir(), AmityConfig.ROOTFS_ASSET + ".part");
    }

    public File markerFile() {
        return new File(rootfsDir(), MARKER);
    }

    /** True when a verified extraction is in place. */
    public boolean isInstalled() {
        return markerFile().isFile() && isValidRoot(rootfsDir());
    }

    /** True when {@code dir} holds the files every Arch Linux ARM root has. */
    public static boolean isValidRoot(File dir) {
        if (dir == null || !dir.isDirectory()) return false;
        for (String rel : REQUIRED) {
            if (!new File(dir, rel).isFile()) return false;
        }
        return true;
    }

    /**
     * Finds the Arch root inside an extraction directory: the directory itself when the tarball
     * entries start at usr/, etc/ (as the official tarball does), otherwise a child directory that
     * holds a valid root. Returns null when there is none.
     */
    public static File pickRoot(File dir) {
        if (dir == null || !dir.isDirectory()) return null;
        if (isValidRoot(dir)) return dir;
        File[] kids = dir.listFiles();
        if (kids == null) return null;
        File best = null;
        for (File k : kids) {
            if (!k.isDirectory()) continue;
            if (!isValidRoot(k)) continue;
            if (best == null || k.getName().compareTo(best.getName()) < 0) best = k;
        }
        return best;
    }

    /** Creates the working directories proot needs (library dir, loader dir, tmp, l2s). */
    public void ensureWorkingDirs() throws IOException {
        for (File d : new File[]{linuxDir(), libDir(), prootDir(), tmpDir(), l2sDir()}) {
            if (!d.isDirectory() && !d.mkdirs()) throw new IOException("Cannot create " + d);
        }
    }

    /**
     * Copies proot's runtime files out of the APK's native library directory, where Android only
     * extracts names of the form lib*.so, into the names and places proot expects.
     */
    public void stageProotFiles(File nativeLibraryDir) throws IOException {
        ensureWorkingDirs();
        copy(new File(nativeLibraryDir, Proot.LOADER_LIB), loaderFile());
        copy(new File(nativeLibraryDir, Proot.TALLOC_LIB), new File(libDir(), "libtalloc.so.2"));
        copy(new File(nativeLibraryDir, Proot.SHMEM_LIB), new File(libDir(), "libandroid-shmem.so"));
    }

    static void copy(File from, File to) throws IOException {
        if (!from.isFile()) {
            throw new IOException("Missing " + from.getName() + " in " + from.getParent()
                    + " - this build was packaged without proot");
        }
        File parent = to.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("Cannot create " + parent);
        }
        try (InputStream in = new FileInputStream(from); OutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    /**
     * Replaces the rootfs's systemd-only /etc/resolv.conf with a plain file. The official rootfs
     * ships etc/resolv.conf as a symlink to /run/systemd/resolve/resolv.conf, which never exists
     * here because systemd is not running.
     */
    public void writeResolvConf() throws IOException {
        File etc = new File(rootfsDir(), "etc");
        if (!etc.isDirectory() && !etc.mkdirs()) throw new IOException("Cannot create " + etc);
        File resolv = new File(etc, "resolv.conf");
        // Delete the symlink itself; never follow it out of the rootfs.
        Files.deleteIfExists(resolv.toPath());
        try (OutputStream out = new FileOutputStream(resolv)) {
            out.write(RESOLV_CONF.getBytes(StandardCharsets.UTF_8));
        }
    }

    /** Writes the marker that makes {@link #isInstalled()} true. Call only after a checked extraction. */
    public void writeMarker(long files, long bytes) throws IOException {
        String text = "version=" + AmityConfig.APP_VERSION + "\n"
                + "source=" + AmityConfig.ROOTFS_ASSET + "\n"
                + "sha256=" + AmityConfig.ROOTFS_SHA256 + "\n"
                + "files=" + files + "\n"
                + "bytes=" + bytes + "\n"
                + "installed=" + Instant.now().truncatedTo(ChronoUnit.SECONDS) + "\n";
        try (OutputStream out = new FileOutputStream(markerFile())) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    /** Parses "key=value" lines. */
    public static Map<String, String> parseMarker(String text) {
        Map<String, String> map = new LinkedHashMap<>();
        if (text == null) return map;
        for (String line : text.split("\\r?\\n")) {
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            map.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
        }
        return map;
    }

    /** Deletes a file or directory tree; symbolic links are removed, never followed. */
    public static void deleteRecursively(File f) {
        if (f == null) return;
        try {
            if (Files.isSymbolicLink(f.toPath())
                    || !Files.isDirectory(f.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                Files.deleteIfExists(f.toPath());
                return;
            }
        } catch (IOException | RuntimeException e) {
            // Fall through to the recursive delete below.
        }
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) deleteRecursively(k);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
