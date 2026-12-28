package com.amity.app.core;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Runs one proot command, merges stdout and stderr, keeps only the tail of very long output and
 * stops the process after a timeout. Pure Java (only java.lang.ProcessBuilder), so it is tested
 * on the host with ordinary host commands.
 */
public final class CommandRunner {
    private CommandRunner() {}

    /** Characters of output kept; older output is dropped and a notice is put in front. */
    public static final int MAX_OUTPUT_CHARS = 48 * 1024;

    /** Exit code when the process could not be started at all. */
    public static final int NOT_STARTED = -1;
    /** Exit code when the process was stopped because it ran too long. */
    public static final int TIMED_OUT = -2;

    public static final class Result {
        public final int exitCode;
        public final String output;
        public final boolean timedOut;
        public final long durationMs;

        public Result(int exitCode, String output, boolean timedOut, long durationMs) {
            this.exitCode = exitCode;
            this.output = output;
            this.timedOut = timedOut;
            this.durationMs = durationMs;
        }

        public boolean started() {
            return exitCode != NOT_STARTED;
        }
    }

    /** Bounded tail buffer: keeps the most recent {@code max} chars. */
    static final class Tail {
        private final int max;
        private final Deque<char[]> chunks = new ArrayDeque<>();
        private int size;
        private boolean dropped;

        Tail(int max) {
            this.max = Math.max(1, max);
        }

        synchronized void append(char[] buf, int off, int len) {
            if (len <= 0) return;
            char[] copy = new char[len];
            System.arraycopy(buf, off, copy, 0, len);
            chunks.addLast(copy);
            size += len;
            while (size > max && !chunks.isEmpty()) {
                char[] first = chunks.peekFirst();
                int excess = size - max;
                if (first.length <= excess) {
                    chunks.removeFirst();
                    size -= first.length;
                    dropped = true;
                } else {
                    char[] trimmed = new char[first.length - excess];
                    System.arraycopy(first, excess, trimmed, 0, trimmed.length);
                    chunks.removeFirst();
                    chunks.addFirst(trimmed);
                    size -= excess;
                    dropped = true;
                }
            }
        }

        boolean dropped() {
            return dropped;
        }

        @Override
        public synchronized String toString() {
            StringBuilder sb = new StringBuilder(size + 64);
            if (dropped) sb.append("[... earlier output dropped ...]\n");
            for (char[] c : chunks) sb.append(c);
            return sb.toString();
        }
    }

    public static Result run(List<String> argv, Map<String, String> env, File workDir, long timeoutMs) {
        long start = System.currentTimeMillis();
        ProcessBuilder pb = new ProcessBuilder(argv);
        if (workDir != null) pb.directory(workDir);
        pb.redirectErrorStream(true);
        if (env != null) {
            pb.environment().clear();
            pb.environment().putAll(env);
        }
        final Process p;
        try {
            p = pb.start();
        } catch (IOException | RuntimeException e) {
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return new Result(NOT_STARTED, "Could not start proot: " + msg, false,
                    System.currentTimeMillis() - start);
        }

        // Commands that read from stdin (cat, read, editors) must not hang waiting for input.
        try {
            p.getOutputStream().close();
        } catch (IOException ignored) {
        }

        final Tail tail = new Tail(MAX_OUTPUT_CHARS);
        Thread reader = new Thread(() -> {
            char[] buf = new char[4096];
            int n;
            try (InputStream in = p.getInputStream()) {
                // proot and the guest speak UTF-8; decode leniently so binary noise never throws.
                java.io.InputStreamReader r = new java.io.InputStreamReader(in, StandardCharsets.UTF_8);
                while ((n = r.read(buf)) > 0) tail.append(buf, 0, n);
            } catch (IOException ignored) {
                // Stream closed because the process was killed or exited.
            }
        }, "amity-cmd-reader");
        reader.setDaemon(true);
        reader.start();

        boolean timedOut = false;
        int exit;
        try {
            if (!p.waitFor(Math.max(1L, timeoutMs), TimeUnit.MILLISECONDS)) {
                timedOut = true;
                kill(p);
                if (!p.waitFor(3, TimeUnit.SECONDS)) kill(p);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            timedOut = true;
            kill(p);
        }
        try {
            reader.join(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (timedOut) {
            exit = TIMED_OUT;
        } else {
            try {
                exit = p.exitValue();
            } catch (IllegalThreadStateException e) {
                exit = TIMED_OUT;
            }
        }
        return new Result(exit, tail.toString(), timedOut, System.currentTimeMillis() - start);
    }

    private static void kill(Process p) {
        // Children of proot are traced by proot itself (--kill-on-exit), so killing proot
        // takes the whole guest command down with it. (ProcessHandle/descendants need a newer
        // API level than Amity's minSdk, so it is not used.)
        p.destroyForcibly();
    }
}
