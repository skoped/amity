package com.amity.app.core;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * Runs the ohgate M0 probe ({@code native/ohgate/ohgate.c}) as a child of the app process and
 * interprets what it printed.
 *
 * <p>The probe is packaged as {@code lib/arm64-v8a/libohgate.so} so Android extracts it into
 * nativeLibraryDir with an executable label (the same trick the QEMU engine uses). Because the
 * app starts it, the child inherits the app sandbox's seccomp filter and SELinux domain, which
 * makes this a real test of the mechanism iDroid's ikernel relies on — and nothing more: it
 * does not run OpenHarmony and does not claim native execution.
 */
public final class GateCheck {
    /** Packaged name of the probe inside the APK's lib/arm64-v8a/. */
    public static final String PROBE_LIB = "libohgate.so";
    public static final int TIMEOUT_SECONDS = 20;
    public static final int MAX_OUTPUT_BYTES = 64 * 1024;
    /** Last line the probe prints when every check passed. */
    public static final String OK_LINE = "ohgate: ALL OK";
    /** Exit statuses the probe itself uses for "the sandbox refused the gate" (see ohgate.c). */
    public static final int EXIT_GATE_REFUSED = 2;
    /** A child killed by SIGSYS (signal 31) without a handler shows up as 128 + 31. */
    public static final int EXIT_KILLED_BY_SIGSYS = 128 + 31;

    public enum Verdict {
        /** Every check passed: the gate installed, trapped, forwarded and returned results. */
        WORKS,
        /** seccomp or SELinux refused the filter, or the kernel killed the child with SIGSYS. */
        REFUSED,
        /** Ran, but a check failed or the probe could not start. */
        FAILED,
        /** The APK does not contain the probe. */
        MISSING,
        /** The probe did not finish in time and was stopped. */
        TIMEOUT
    }

    public static final class Result {
        public final Verdict verdict;
        public final int exitCode;
        public final String output;

        public Result(Verdict verdict, int exitCode, String output) {
            this.verdict = verdict;
            this.exitCode = exitCode;
            this.output = output == null ? "" : output;
        }

        public boolean ok() {
            return verdict == Verdict.WORKS;
        }

        /** One-line headline for the UI. */
        public String headline() {
            switch (verdict) {
                case WORKS:
                    return "Gate works inside Amity's sandbox";
                case REFUSED:
                    return "The sandbox refused the gate";
                case MISSING:
                    return "Probe is not in this build";
                case TIMEOUT:
                    return "Probe timed out";
                default:
                    return "Gate check failed";
            }
        }
    }

    private GateCheck() {}

    public static File probeBinary(File nativeLibraryDir) {
        return new File(nativeLibraryDir, PROBE_LIB);
    }

    /**
     * Starts {@code binary} as a direct child of the calling process and waits at most
     * {@link #TIMEOUT_SECONDS} for it. Never throws.
     */
    public static Result run(File binary, File workDir) {
        if (binary == null || !binary.isFile()) {
            return new Result(Verdict.MISSING, -1, "");
        }
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(binary.getAbsolutePath());
            if (workDir != null && workDir.isDirectory()) pb.directory(workDir);
            pb.redirectErrorStream(true);
            p = pb.start();
            try {
                p.getOutputStream().close();
            } catch (IOException ignored) {
            }
            boolean finished = p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!finished) {
                p.destroyForcibly();
                p.waitFor(2, TimeUnit.SECONDS);
                return new Result(Verdict.TIMEOUT, -1, readBoundedQuietly(p.getInputStream()));
            }
            int code = p.exitValue();
            String output = readBoundedQuietly(p.getInputStream());
            return new Result(verdictOf(code, output), code, output);
        } catch (IOException e) {
            return new Result(Verdict.FAILED, -1, "could not start probe: " + e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (p != null) p.destroyForcibly();
            return new Result(Verdict.FAILED, -1, "interrupted");
        }
    }

    /** Turns the probe's exit status and output into a verdict. */
    public static Verdict verdictOf(int exitCode, String output) {
        String out = output == null ? "" : output;
        if (exitCode == 0 && out.contains(OK_LINE)) return Verdict.WORKS;
        if (exitCode == EXIT_GATE_REFUSED || exitCode == EXIT_KILLED_BY_SIGSYS) return Verdict.REFUSED;
        return Verdict.FAILED;
    }

    /** Reads at most {@code max} bytes from {@code in}; the rest is drained and dropped. */
    static String readBounded(InputStream in, int max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) {
            int room = max - out.size();
            if (room > 0) out.write(buf, 0, Math.min(n, room));
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String readBoundedQuietly(InputStream in) {
        try (InputStream s = in) {
            return readBounded(s, MAX_OUTPUT_BYTES);
        } catch (IOException e) {
            return "";
        }
    }
}