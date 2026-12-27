package com.amity.app.core;

/** Process-wide progress for the setup service; the UI polls snapshots. */
public final class Setup {
    private Setup() {}

    public static final int IDLE = 0;
    public static final int RUNNING = 1;
    public static final int DONE = 2;
    public static final int ERROR = 3;

    public static final class State {
        public final int status;
        public final String phase;
        public final String message;
        public final long done;
        public final long total;
        public final boolean indeterminate;

        State(int status, String phase, String message, long done, long total, boolean indeterminate) {
            this.status = status;
            this.phase = phase;
            this.message = message;
            this.done = done;
            this.total = total;
            this.indeterminate = indeterminate;
        }
    }

    private static volatile State current = new State(IDLE, "", "", 0, 0, false);

    public static synchronized void begin(String phase, String message) {
        current = new State(RUNNING, phase, message, 0, 0, true);
    }

    public static synchronized void progress(String phase, String message, long done, long total) {
        current = new State(RUNNING, phase, message, done, total, total <= 0);
    }

    public static synchronized void done(String message) {
        current = new State(DONE, "done", message, 1, 1, false);
    }

    public static synchronized void fail(String message) {
        current = new State(ERROR, "error", message == null ? "Unknown error" : message, 0, 0, false);
    }

    public static synchronized void reset() {
        current = new State(IDLE, "", "", 0, 0, false);
    }

    public static State snapshot() {
        return current;
    }
}
