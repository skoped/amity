package com.amity.app.core;

import java.io.File;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Working-directory bookkeeping for the console. Every command runs in its own proot session, so
 * no shell state survives between commands; Amity only remembers where {@code cd} went and
 * starts the next command there. Pure Java so the path rules are unit-tested.
 */
public final class ShellSession {
    private ShellSession() {}

    public static final String HOME = "/root";

    /** True for lines like "cd", "cd /etc", "cd ..", but not "cdrom" or "echo cd". */
    public static boolean isCd(String line) {
        if (line == null) return false;
        String t = line.trim();
        return t.equals("cd") || t.startsWith("cd ") || t.startsWith("cd\t");
    }

    /** True for a line that only clears the console. */
    public static boolean isClear(String line) {
        return line != null && line.trim().equals("clear");
    }

    /** The argument of a cd line, trimmed; empty when there is none. */
    public static String cdArgument(String line) {
        String t = line == null ? "" : line.trim();
        if (t.length() <= 2) return "";
        return t.substring(2).trim();
    }

    /**
     * Normalises an absolute guest path: resolves '.', '..', repeated slashes and trailing slashes
     * and never goes above '/'. Returns null when the input does not start with '/'.
     */
    public static String normalize(String path) {
        if (path == null) return null;
        String p = path.replaceAll("/{2,}", "/");
        if (!p.startsWith("/")) return null;
        Deque<String> parts = new ArrayDeque<>();
        for (String part : p.split("/")) {
            if (part.isEmpty() || part.equals(".")) continue;
            if (part.equals("..")) {
                if (!parts.isEmpty()) parts.removeLast();
            } else {
                parts.addLast(part);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (String part : parts) sb.append('/').append(part);
        return sb.length() == 0 ? "/" : sb.toString();
    }

    /**
     * Resolves the argument of a cd command against the current directory. Handles a blank
     * argument, '~' and '~/...' (the home directory is /root), absolute paths and relative ones.
     */
    public static String resolveCd(String cwd, String arg) {
        String base = normalize(cwd);
        if (base == null) base = HOME;
        String a = arg == null ? "" : arg.trim();
        if (a.length() >= 2 && ((a.startsWith("\"") && a.endsWith("\""))
                || (a.startsWith("'") && a.endsWith("'")))) {
            a = a.substring(1, a.length() - 1).trim();
        }
        if (a.isEmpty() || a.equals("~") || a.equals("~/" )) return HOME;
        if (a.startsWith("~/")) return normalize(HOME + "/" + a.substring(2));
        if (a.startsWith("/")) return normalize(a);
        return normalize(base + "/" + a);
    }

    /**
     * Whether a normalised guest path can be a working directory. Paths that proot binds from the
     * host at run time (/proc, /dev, /sys) are accepted without looking at the rootfs, because the
     * rootfs copies of those directories are empty.
     */
    public static boolean cwdExists(File rootfsDir, String cwd) {
        if (cwd == null || !cwd.startsWith("/")) return false;
        for (String bound : new String[]{"/proc", "/dev", "/sys"}) {
            if (cwd.equals(bound) || cwd.startsWith(bound + "/")) return true;
        }
        if (cwd.equals("/")) return rootfsDir.isDirectory();
        File dir = new File(rootfsDir, cwd.substring(1));
        return dir.isDirectory();
    }

    /** Short prompt shown before the cursor, e.g. {@code root@amity:~# } or {@code root@amity:/etc# }. */
    public static String prompt(String cwd) {
        String c = normalize(cwd);
        if (c == null) c = HOME;
        String shown;
        if (c.equals(HOME)) shown = "~";
        else if (c.startsWith(HOME + "/")) shown = "~" + c.substring(HOME.length());
        else shown = c;
        return "root@amity:" + shown + "# ";
    }
}
