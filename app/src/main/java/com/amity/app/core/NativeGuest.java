package com.amity.app.core;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * M1 of the native route (docs/NATIVE-RUNTIME.md): run ONE unmodified OpenHarmony musl program
 * from the installed image inside Amity's own app sandbox, without QEMU and without root.
 *
 * <p>How: the files the guest needs are read out of {@code system.img} with {@link Ext4Reader}
 * into a private guest root; then the {@code ohshim} helper ({@code native/ohshim/ohshim.c},
 * packaged as {@code libohshim.so}) maps the guest ELF and its musl interpreter into its own
 * memory and answers every guest syscall through a seccomp trap handler.
 *
 * <p>This runs a single guest binary ({@code /system/bin/sh -c "echo …"}). It does NOT run
 * OpenHarmony's init, services, graphics or applications; those still need the VM.
 */
public final class NativeGuest {
    private NativeGuest() {}

    /** Packaged name of the shim inside the APK's lib/arm64-v8a/. */
    public static final String SHIM_LIB = "libohshim.so";
    public static final int TIMEOUT_SECONDS = 40;
    public static final int MAX_OUTPUT_BYTES = 96 * 1024;
    /** Text the guest shell must print for the test to count as passed. */
    public static final String HELLO_LINE = "hello from OpenHarmony musl";
    public static final String GUEST_PROGRAM = "/system/bin/sh";
    /** Exit statuses ohshim uses (see ohshim.c) and the shell's value for death by SIGSYS. */
    public static final int EXIT_GATE_REFUSED = 4;
    public static final int EXIT_KILLED_BY_SIGSYS = 128 + 31;

    public enum Verdict {
        /** The guest shell started under the shim and printed the expected line. */
        WORKS,
        /** The sandbox refused seccomp/chdir, or the kernel killed the shim with SIGSYS. */
        REFUSED,
        /** The image is not installed or the guest files could not be read out of it. */
        NO_GUEST_ROOT,
        /** The APK does not contain the shim. */
        MISSING,
        /** The shim did not finish in time and was stopped. */
        TIMEOUT,
        /** The shim ran but the guest did not produce the expected output. */
        FAILED
    }

    public static final class Result {
        public final Verdict verdict;
        public final int exitCode;
        public final String output;
        /** Extra detail from materialising the guest root, if that step failed. */
        public final String note;

        public Result(Verdict verdict, int exitCode, String output, String note) {
            this.verdict = verdict;
            this.exitCode = exitCode;
            this.output = output == null ? "" : output;
            this.note = note == null ? "" : note;
        }

        public boolean ok() {
            return verdict == Verdict.WORKS;
        }

        public String headline() {
            switch (verdict) {
                case WORKS:
                    return "OpenHarmony sh ran without the VM";
                case REFUSED:
                    return "The sandbox refused the shim";
                case NO_GUEST_ROOT:
                    return "Guest files are not available";
                case MISSING:
                    return "Shim is not in this build";
                case TIMEOUT:
                    return "Native test timed out";
                default:
                    return "Native test failed";
            }
        }
    }

    public static File shimBinary(File nativeLibraryDir) {
        return new File(nativeLibraryDir, SHIM_LIB);
    }

    /** Private directory that mirrors the guest's root filesystem (only the files M1 needs). */
    public static File guestRoot(Context c) {
        return new File(new File(c.getFilesDir(), "oh-native"), "root");
    }

    /** The installed {@code images/system.img}, or null when OpenHarmony is not installed. */
    public static File systemImage(Context c) {
        File root = ImageStore.rootDir(c);
        return root == null ? null : new File(root, "images/system.img");
    }

    private static final String STAMP = ".amity-native-root";
    private static final String[] REQUIRED = {
            "system/bin/sh",
            "system/lib/ld-musl-aarch64.so.1",
            "system/lib64/libc.so",
            "lib/ld-musl-aarch64.so.1",
            "lib/libc.so",
            "lib64/libc.so",
    };

    /**
     * Reads the minimal guest root out of {@code system.img}: the shell, the musl loader and the
     * {@code libc.so} names it is reached by, plus the loader's path and namespace files.
     * Re-uses an existing root when it was built from the same image. Returns null on success or
     * a short error message. Safe to call from a background thread; blocking file IO only.
     */
    public static String materialise(File systemImage, File guestRoot, String imageStamp) {
        String stamp = imageStamp + ":" + GUEST_PROGRAM + ":m1";
        File stampFile = new File(guestRoot, STAMP);
        if (rootLooksReady(guestRoot, stampFile, stamp)) return null;

        ImageStore.deleteRecursively(guestRoot);
        if (!guestRoot.mkdirs() && !guestRoot.isDirectory()) {
            return "cannot create " + guestRoot;
        }
        if (systemImage == null || !systemImage.isFile()) {
            return "system.img not found";
        }
        try (Ext4Reader fs = new Ext4Reader(systemImage)) {
            byte[] loader = readRequired(fs, "system/lib/ld-musl-aarch64.so.1");
            byte[] sh = readRequired(fs, "system/bin/sh");
            write(guestRoot, "system/lib/ld-musl-aarch64.so.1", loader);
            write(guestRoot, "system/bin/sh", sh);
            // In the image /system/lib64/libc.so is a symlink to ../lib/ld-musl-aarch64.so.1.
            // A plain copy is equivalent here and avoids absolute-symlink traps in app storage.
            write(guestRoot, "system/lib64/libc.so", loader);
            write(guestRoot, "lib/ld-musl-aarch64.so.1", loader);
            write(guestRoot, "lib/libc.so", loader);
            write(guestRoot, "lib64/libc.so", loader);

            // Loader configuration, when the image has it. Missing optional files are fine.
            copyOptional(fs, guestRoot, "system/etc/ld-musl-aarch64.path", "etc/ld-musl-aarch64.path");
            copyOptional(fs, guestRoot, "system/etc/ld-musl-namespace-aarch64.ini",
                    "etc/ld-musl-namespace-aarch64.ini");

            File tmp = new File(guestRoot, "tmp");
            if (!tmp.mkdirs() && !tmp.isDirectory()) return "cannot create " + tmp;

            try (FileOutputStream out = new FileOutputStream(stampFile)) {
                out.write(stamp.getBytes(StandardCharsets.UTF_8));
            }
            return null;
        } catch (IOException | RuntimeException e) {
            ImageStore.deleteRecursively(guestRoot);
            return "reading system.img: " + e.getMessage();
        }
    }

    private static boolean rootLooksReady(File guestRoot, File stampFile, String stamp) {
        try {
            if (!stampFile.isFile() || stampFile.length() > 512) return false;
            byte[] got = java.nio.file.Files.readAllBytes(stampFile.toPath());
            if (!stamp.equals(new String(got, StandardCharsets.UTF_8))) return false;
        } catch (IOException | RuntimeException e) {
            return false;
        }
        for (String rel : REQUIRED) {
            File f = new File(guestRoot, rel);
            if (!f.isFile() || f.length() == 0) return false;
        }
        return true;
    }

    private static byte[] readRequired(Ext4Reader fs, String path) throws IOException {
        Ext4Reader.Inode in = fs.lookup(path);
        if (in == null) throw new IOException(path + " is missing from the image");
        if (in.isSymlink()) throw new IOException(path + " is a symlink in the image");
        return fs.readFile(in);
    }

    private static void write(File root, String rel, byte[] data) throws IOException {
        File f = new File(root, rel);
        File parent = f.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("cannot create " + parent);
        }
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(data);
        }
        //noinspection ResultOfMethodCallIgnored
        f.setExecutable(true, true);
    }

    private static void copyOptional(Ext4Reader fs, File root, String imagePath, String rel) throws IOException {
        Ext4Reader.Inode in = fs.lookup(imagePath);
        if (in == null || !in.isFile()) return;
        write(root, rel, fs.readFile(in));
    }

    /**
     * Starts the shim as a direct child of the app: {@code ohshim <guestRoot> /system/bin/sh -c "echo …"}.
     * Never throws; all failures come back as a {@link Result}.
     */
    public static Result run(File shim, File guestRoot) {
        if (shim == null || !shim.isFile()) {
            return new Result(Verdict.MISSING, -1, "", "");
        }
        if (guestRoot == null || !new File(guestRoot, "system/bin/sh").isFile()) {
            return new Result(Verdict.NO_GUEST_ROOT, -1, "", "");
        }
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(
                    shim.getAbsolutePath(),
                    guestRoot.getAbsolutePath(),
                    GUEST_PROGRAM, "-c", "echo " + HELLO_LINE);
            pb.directory(guestRoot);
            pb.redirectErrorStream(true);
            pb.environment().put("OHSHIM_VERBOSE", "1");
            p = pb.start();
            try {
                p.getOutputStream().close();
            } catch (IOException ignored) {
            }
            boolean finished = p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!finished) {
                p.destroyForcibly();
                p.waitFor(2, TimeUnit.SECONDS);
                return new Result(Verdict.TIMEOUT, -1, readBoundedQuietly(p.getInputStream()), "");
            }
            int code = p.exitValue();
            String output = readBoundedQuietly(p.getInputStream());
            return new Result(verdictOf(code, output), code, output, "");
        } catch (IOException e) {
            return new Result(Verdict.FAILED, -1, "could not start shim: " + e, "");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (p != null) p.destroyForcibly();
            return new Result(Verdict.FAILED, -1, "interrupted", "");
        }
    }

    /**
     * Turns exit status and output into a verdict. Exit 0 alone is not enough: the guest must
     * have printed {@link #HELLO_LINE}, otherwise an exit that skipped the guest would pass.
     */
    public static Verdict verdictOf(int exitCode, String output) {
        String out = output == null ? "" : output;
        if (exitCode == 0 && out.contains(HELLO_LINE)) return Verdict.WORKS;
        if (exitCode == EXIT_GATE_REFUSED || exitCode == EXIT_KILLED_BY_SIGSYS) return Verdict.REFUSED;
        return Verdict.FAILED;
    }

    private static String readBoundedQuietly(InputStream in) {
        try (InputStream s = in) {
            return GateCheck.readBounded(s, MAX_OUTPUT_BYTES);
        } catch (IOException e) {
            return "";
        }
    }
}