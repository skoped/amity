package com.amity.app.core;

/** Process-wide state of the QEMU child process plus a bounded log tail. */
public final class Vm {
    private Vm() {}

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
    private static final StringBuilder LOG = new StringBuilder();
    private static long serial = 0;

    public static synchronized void started(int pid) {
        serial++;
        current = new State(true, pid, 0, System.currentTimeMillis(), serial);
        LOG.setLength(0);
        appendLog("QEMU started (pid " + pid + ")\n");
    }

    public static synchronized void exited(int code) {
        State old = current;
        serial++;
        current = new State(false, old.pid, code, old.startedAt, serial);
        appendLog("\nQEMU exited with code " + code + "\n");
    }

    public static synchronized void appendLog(String s) {
        if (s == null || s.isEmpty()) return;
        LOG.append(s);
        if (LOG.length() > MAX_LOG) LOG.delete(0, LOG.length() - MAX_LOG);
    }

    public static synchronized String logTail() {
        return LOG.toString();
    }

    public static State snapshot() {
        return current;
    }
}
