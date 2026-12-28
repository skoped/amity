package com.amity.app.core;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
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
    /** Where musl looks for shared libraries; both are rewritten into the guest root by ohshim. */
    private static final String[] LIB_DIRS = {"system/lib64", "system/lib"};

    /**
     * M1: reads the minimal guest root out of {@code system.img} — the shell, the musl loader,
     * the {@code libc.so} names and the loader's path/namespace files.
     *
     * <p>M2 groundwork: for every path in {@code extraPrograms} it also copies that program's
     * complete {@code DT_NEEDED} chain (found with {@link ElfNeeded}) from {@code system/lib64}
     * or {@code system/lib} into the guest root, so programs other than the shell (for example
     * {@code toybox}) can be started as the shim's primary program.
     *
     * <p>The root is built incrementally: the stamp file lists the image fingerprint and each
     * program whose libraries are already present, so later runs only add what is missing.
     * Returns null on success or a short error message. Blocking; call from a background thread.
     */
    public static synchronized String materialise(File systemImage, File guestRoot, String imageStamp,
                                                   String... extraPrograms) {
        if (systemImage == null || !systemImage.isFile()) return "system.img not found";
        File stampFile = new File(guestRoot, STAMP);
        Set<String> units = readUnits(guestRoot, stampFile, imageStamp);
        boolean fresh = false;
        if (units == null) {
            ImageStore.deleteRecursively(guestRoot);
            if (!guestRoot.mkdirs() && !guestRoot.isDirectory()) return "cannot create " + guestRoot;
            units = new LinkedHashSet<>();
            fresh = true;
        }
        List<String> wanted = new ArrayList<>();
        if (extraPrograms != null) {
            for (String p : extraPrograms) {
                if (p != null && !p.isEmpty() && !units.contains("prog:" + p)) wanted.add(p);
            }
        }
        if (!fresh && wanted.isEmpty()) return null;

        try (Ext4Reader fs = new Ext4Reader(systemImage)) {
            if (fresh) {
                byte[] loader = readRequired(fs, "system/lib/ld-musl-aarch64.so.1");
                byte[] sh = readRequired(fs, GUEST_PROGRAM);
                write(guestRoot, "system/lib/ld-musl-aarch64.so.1", loader);
                write(guestRoot, GUEST_PROGRAM, sh);
                // In the image /system/lib64/libc.so is a symlink to ../lib/ld-musl-aarch64.so.1.
                // A plain copy is equivalent here and avoids symlink traps in app storage.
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
                units.add("core");
                writeStamp(stampFile, imageStamp, units);
            }
            if (!wanted.isEmpty()) {
                // Do not record a program as ready unless all of its libraries were copied.
                String imageStampForWrite = imageStamp;
                for (String program : wanted) {
                    String err = ensureLibraries(fs, guestRoot, program);
                    if (err != null) {
                        writeStamp(stampFile, imageStampForWrite, units);
                        return err;
                    }
                    units.add("prog:" + program);
                }
                writeStamp(stampFile, imageStampForWrite, units);
            }
            return null;
        } catch (IOException | RuntimeException e) {
            if (fresh) ImageStore.deleteRecursively(guestRoot);
            return "reading system.img: " + e.getMessage();
        }
    }

    /** Extracts every library the program (and its libraries) needs, recursively. */
    private static String ensureLibraries(Ext4Reader fs, File guestRoot, String program) throws IOException {
        Deque<String> queue = new ArrayDeque<>();
        Set<String> visitedPaths = new HashSet<>();
        Set<String> copiedNames = new HashSet<>();
        queue.add(program);
        while (!queue.isEmpty()) {
            String guestPath = queue.removeFirst();
            if (!visitedPaths.add(guestPath)) continue;
            byte[] data;
            try {
                data = readImageFile(fs, guestPath);
            } catch (IOException e) {
                return program + ": " + e.getMessage();
            }
            ElfNeeded.Info info = ElfNeeded.parse(data);
            if (!info.valid()) {
                return guestPath + " is not an ELF64 aarch64 PIE program";
            }
            if (guestPath.equals(program)) {
                // The primary program itself must exist in the guest root too; ohshim reads it
                // from there by the guest path /system/bin/<name>.
                String rel = program.startsWith("/") ? program.substring(1) : program;
                File out = new File(guestRoot, rel);
                if (!out.isFile() || out.length() != data.length) write(guestRoot, rel, data);
            }
            for (String lib : info.needed) {
                if (copiedNames.contains(lib)) continue;
                String libGuestPath = findLibrary(fs, lib);
                if (libGuestPath == null) {
                    return "missing library " + lib + " (needed by " + guestPath + ") in system.img";
                }
                byte[] libData = readImageFile(fs, libGuestPath);
                ElfNeeded.Info libInfo = ElfNeeded.parse(libData);
                if (!libInfo.elf64 || !libInfo.aarch64) {
                    return "library " + lib + " (" + libGuestPath + ") is not an ELF64 aarch64 library";
                }
                // musl searches /system/lib64 first, so every dependency is written there under
                // the name the loader asked for. Symlinks in the image become plain copies.
                String rel = "system/lib64/" + libName(lib);
                File out = new File(guestRoot, rel);
                if (!out.isFile() || out.length() != libData.length) write(guestRoot, rel, libData);
                copiedNames.add(lib);
                queue.addLast(libGuestPath);
            }
        }
        return null;
    }

    /** Finds a needed library by soname: system/lib64 first, then system/lib, following symlinks. */
    private static String findLibrary(Ext4Reader fs, String name) throws IOException {
        String file = libName(name);
        for (String dir : LIB_DIRS) {
            String candidate = dir + "/" + file;
            Resolved r = resolve(fs, candidate);
            if (r != null && r.inode.isFile()) return r.path;
        }
        return null;
    }

    private static String libName(String needed) {
        int i = needed.lastIndexOf('/');
        return i >= 0 ? needed.substring(i + 1) : needed;
    }

    /** A path in the image with its symlinks resolved (target relative to the link's directory). */
    private static final class Resolved {
        final String path;
        final Ext4Reader.Inode inode;
        Resolved(String path, Ext4Reader.Inode inode) { this.path = path; this.inode = inode; }
    }

    private static Resolved resolve(Ext4Reader fs, String path) throws IOException {
        String current = normalize(path);
        for (int depth = 0; depth < 12; depth++) {
            Ext4Reader.Inode in = fs.lookup(current);
            if (in == null) return null;
            if (!in.isSymlink()) return new Resolved(current, in);
            String target = fs.readlink(in);
            if (target.startsWith("/")) {
                current = normalize(target);
            } else {
                int slash = current.lastIndexOf('/');
                current = normalize((slash > 0 ? current.substring(0, slash) : "") + "/" + target);
            }
        }
        return null; // symlink loop
    }

    private static String normalize(String path) {
        Deque<String> parts = new ArrayDeque<>();
        for (String p : path.split("/")) {
            if (p.isEmpty() || ".".equals(p)) continue;
            if ("..".equals(p)) {
                if (!parts.isEmpty()) parts.removeLast();
            } else {
                parts.addLast(p);
            }
        }
        if (parts.isEmpty()) return "/";
        StringBuilder sb = new StringBuilder();
        for (String p : parts) sb.append('/').append(p);
        return sb.toString();
    }

    private static Set<String> readUnits(File guestRoot, File stampFile, String imageStamp) {
        try {
            if (!stampFile.isFile() || stampFile.length() > 8192) return null;
            String[] lines = new String(java.nio.file.Files.readAllBytes(stampFile.toPath()),
                    StandardCharsets.UTF_8).split("\n");
            if (lines.length == 0 || !("v2:" + imageStamp).equals(lines[0])) return null;
            for (String rel : REQUIRED) {
                File f = new File(guestRoot, rel);
                if (!f.isFile() || f.length() == 0) return null;
            }
            Set<String> units = new LinkedHashSet<>();
            for (int i = 1; i < lines.length; i++) {
                if (!lines[i].isEmpty()) units.add(lines[i]);
            }
            return units.contains("core") ? units : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static void writeStamp(File stampFile, String imageStamp, Set<String> units) throws IOException {
        StringBuilder sb = new StringBuilder("v2:").append(imageStamp).append('\n');
        for (String u : units) sb.append(u).append('\n');
        try (FileOutputStream out = new FileOutputStream(stampFile)) {
            out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    private static byte[] readImageFile(Ext4Reader fs, String guestPath) throws IOException {
        Resolved r = resolve(fs, guestPath);
        if (r == null) throw new IOException(guestPath + " is missing from the image");
        if (!r.inode.isFile()) throw new IOException(guestPath + " is not a regular file in the image");
        return fs.readFile(r.inode);
    }

    private static byte[] readRequired(Ext4Reader fs, String path) throws IOException {
        byte[] data = readImageFile(fs, path);
        if (data.length == 0) throw new IOException(path + " is empty in the image");
        return data;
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
        Resolved r = resolve(fs, imagePath);
        if (r == null || !r.inode.isFile()) return;
        write(root, rel, fs.readFile(r.inode));
    }

    /** Result of running one guest program through the shim (used by the native console). */
    public static final class Exec {
        public final boolean started;
        public final boolean timedOut;
        public final int exitCode;
        public final String output;
        public final String error;

        Exec(boolean started, boolean timedOut, int exitCode, String output, String error) {
            this.started = started;
            this.timedOut = timedOut;
            this.exitCode = exitCode;
            this.output = output == null ? "" : output;
            this.error = error == null ? "" : error;
        }
    }

    /**
     * M1 acceptance test: {@code ohshim <guestRoot> /system/bin/sh -c "echo hello …"}.
     * Never throws; all failures come back as a {@link Result}.
     */
    public static Result run(File shim, File guestRoot) {
        if (shim == null || !shim.isFile()) {
            return new Result(Verdict.MISSING, -1, "", "");
        }
        if (guestRoot == null || !new File(guestRoot, "system/bin/sh").isFile()) {
            return new Result(Verdict.NO_GUEST_ROOT, -1, "", "");
        }
        Exec ex = exec(shim, guestRoot, GUEST_PROGRAM,
                Arrays.asList("-c", "echo " + HELLO_LINE), TIMEOUT_SECONDS);
        if (!ex.started) return new Result(Verdict.FAILED, -1, "could not start shim: " + ex.error, "");
        if (ex.timedOut) return new Result(Verdict.TIMEOUT, -1, ex.output, "");
        return new Result(verdictOf(ex.exitCode, ex.output), ex.exitCode, ex.output, "");
    }

    /**
     * Runs any guest program as the shim's primary program:
     * {@code ohshim <guestRoot> <program> <args...>}. The guest root must already contain the
     * program and its libraries (see {@link #materialise}). Blocking; never throws.
     */
    public static Exec exec(File shim, File guestRoot, String program, List<String> args, int timeoutSeconds) {
        if (shim == null || !shim.isFile()) return new Exec(false, false, -1, "", "shim not found");
        if (guestRoot == null || !guestRoot.isDirectory()) return new Exec(false, false, -1, "", "guest root not found");
        if (program == null || program.isEmpty()) return new Exec(false, false, -1, "", "no program");
        Process p = null;
        try {
            List<String> cmd = new ArrayList<>();
            cmd.add(shim.getAbsolutePath());
            cmd.add(guestRoot.getAbsolutePath());
            cmd.add(program);
            if (args != null) cmd.addAll(args);
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(guestRoot);
            pb.redirectErrorStream(true);
            pb.environment().put("OHSHIM_VERBOSE", "1");
            p = pb.start();
            try {
                p.getOutputStream().close();
            } catch (IOException ignored) {
            }
            boolean finished = p.waitFor(Math.max(1, timeoutSeconds), TimeUnit.SECONDS);
            if (!finished) {
                p.destroyForcibly();
                p.waitFor(2, TimeUnit.SECONDS);
                return new Exec(true, true, -1, readBoundedQuietly(p.getInputStream()), "");
            }
            int code = p.exitValue();
            String output = readBoundedQuietly(p.getInputStream());
            return new Exec(true, false, code, output, "");
        } catch (IOException e) {
            return new Exec(false, false, -1, "", String.valueOf(e.getMessage()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (p != null) p.destroyForcibly();
            return new Exec(false, false, -1, "", "interrupted");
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