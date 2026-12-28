package com.amity.app.core;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * Builds the plain-text troubleshooting log that Amity can save to a file the user picks
 * (no network, no extra permissions; the Android glue lives in MainActivity). Kept free of
 * Android APIs so the text layout is unit-tested.
 */
public final class TroubleshootingLog {
    private TroubleshootingLog() {}

    /** One {@code == title ==} block. Null or blank bodies are shown as {@code (none)}. */
    public static String section(String title, String body) {
        String b = body == null ? "" : body.replace("\r\n", "\n").trim();
        if (b.isEmpty()) b = "(none)";
        return "== " + title + " ==\n" + b;
    }

    /** Last result of a check, as stored between runs: verdict, exit code, raw output. */
    public static String result(String verdict, int exitCode, String output) {
        StringBuilder sb = new StringBuilder();
        sb.append("verdict: ").append(verdict == null || verdict.isEmpty() ? "not run yet" : verdict).append('\n');
        sb.append("exit code: ").append(exitCode).append('\n');
        sb.append("--- output ---\n");
        String out = output == null ? "" : output.replace("\r\n", "\n").trim();
        sb.append(out.isEmpty() ? "(no output)" : out);
        return sb.toString();
    }

    /** Joins the header and pre-formatted sections into the final file. */
    public static String render(String appVersion, int versionCode, long nowMillis, String... sections) {
        String utc = Instant.ofEpochMilli(nowMillis).truncatedTo(ChronoUnit.SECONDS).toString();
        StringBuilder sb = new StringBuilder();
        sb.append("Amity troubleshooting log\n");
        sb.append("App: ").append(appVersion).append(" (versionCode ").append(versionCode).append(")\n");
        sb.append("Generated: ").append(utc).append(" UTC\n");
        sb.append("Nothing in this file is uploaded anywhere; it was written only where you saved it.\n\n");
        if (sections != null) {
            for (String s : sections) {
                if (s == null || s.trim().isEmpty()) continue;
                sb.append(s.replace("\r\n", "\n").trim()).append("\n\n");
            }
        }
        sb.append("-- end of log --\n");
        return sb.toString();
    }
}