package com.amity.app.core;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Small resumable HTTP downloader with explicit redirect handling. */
public final class Downloader {
    private Downloader() {}

    public interface Progress {
        void onProgress(long done, long total, String note) throws IOException;
    }

    public static String fetchText(String url, int maxBytes) throws IOException {
        HttpURLConnection c = open(url, null, "text/plain");
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > maxBytes) throw new IOException("Response too large: " + url);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            c.disconnect();
        }
    }

    /**
     * Asks the server how large the file at {@code url} is without downloading it: a one-byte
     * ranged request, so redirects are followed and the server's own total is read. Returns -1
     * when the server does not say. Used to detect that an upstream "latest" file was replaced
     * before downloading hundreds of megabytes.
     */
    public static long probeSize(String url) throws IOException {
        HttpURLConnection c = open(url, "bytes=0-0", "application/octet-stream");
        try {
            if (c.getResponseCode() == 206) {
                String cr = c.getHeaderField("Content-Range"); // e.g. "bytes 0-0/829367415"
                if (cr != null) {
                    int slash = cr.lastIndexOf('/');
                    if (slash >= 0) {
                        try {
                            return Long.parseLong(cr.substring(slash + 1).trim());
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
                return -1;
            }
            // 200: the server ignored the range and is about to send the whole file, but its
            // Content-Length is still the size. Close without reading the body.
            long len = c.getContentLengthLong();
            return len >= 0 ? len : -1;
        } finally {
            c.disconnect();
        }
    }

    private static HttpURLConnection open(String url, String range, String accept) throws IOException {
        String current = url;
        for (int hop = 0; hop < 8; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(current).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(30_000);
            c.setReadTimeout(60_000);
            c.setRequestProperty("User-Agent", "Amity/" + AmityConfig.APP_VERSION + " (Android)");
            c.setRequestProperty("Accept", accept);
            if (range != null) c.setRequestProperty("Range", range);
            int code = c.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null || loc.isEmpty()) throw new IOException("Redirect without Location");
                current = new URL(new URL(current), loc).toString();
                continue;
            }
            if (code == 200 || code == 206) return c;
            String detail = "";
            try (InputStream es = c.getErrorStream()) {
                if (es != null) {
                    byte[] b = new byte[512];
                    int n = es.read(b);
                    if (n > 0) detail = ": " + new String(b, 0, n, StandardCharsets.UTF_8).trim();
                }
            } catch (IOException ignored) {
            }
            c.disconnect();
            throw new IOException("HTTP " + code + " for " + current + detail);
        }
        throw new IOException("Too many redirects");
    }

    /**
     * Downloads to {@code part}, appending from the existing byte count when the server honours Range.
     * Retries transient failures and resumes; the caller verifies the checksum afterwards.
     */
    public static void downloadResumable(String url, File part, long expectedSize, Progress progress)
            throws IOException {
        File parent = part.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("Cannot create " + parent);
        }
        final int maxAttempts = 8;
        IOException last = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                long have = part.isFile() ? part.length() : 0L;
                if (have > expectedSize) {
                    //noinspection ResultOfMethodCallIgnored
                    part.delete();
                    have = 0L;
                }
                if (have == expectedSize) return;

                HttpURLConnection c = open(url, have > 0 ? "bytes=" + have + "-" : null,
                        "application/octet-stream");
                try {
                    boolean append = c.getResponseCode() == 206 && have > 0;
                    long total = expectedSize > 0 ? expectedSize : -1;
                    String cr = c.getHeaderField("Content-Range");
                    if (cr != null) {
                        int slash = cr.lastIndexOf('/');
                        if (slash >= 0) {
                            try {
                                total = Long.parseLong(cr.substring(slash + 1).trim());
                            } catch (NumberFormatException ignored) {
                            }
                        }
                    }
                    long done = append ? have : 0L;
                    long lastReport = 0L;
                    progress.onProgress(done, total, "Connecting...");
                    try (InputStream in = c.getInputStream();
                         FileOutputStream out = new FileOutputStream(part, append)) {
                        if (!append && have > 0) {
                            // Server ignored Range: start cleanly.
                            out.getChannel().truncate(0);
                        }
                        byte[] buf = new byte[128 * 1024];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            if (Thread.currentThread().isInterrupted()) {
                                throw new InterruptedIOException("Download cancelled");
                            }
                            out.write(buf, 0, n);
                            done += n;
                            long now = System.currentTimeMillis();
                            if (now - lastReport > 250) {
                                lastReport = now;
                                progress.onProgress(done, total, "Downloading...");
                            }
                        }
                        out.flush();
                    }
                    if (expectedSize > 0 && part.length() != expectedSize) {
                        throw new IOException("Short download: " + part.length() + " of " + expectedSize + " bytes");
                    }
                    progress.onProgress(part.length(), expectedSize, "Download complete");
                    return;
                } finally {
                    c.disconnect();
                }
            } catch (InterruptedIOException e) {
                throw e;
            } catch (IOException e) {
                last = e;
                if (e.getMessage() != null && e.getMessage().startsWith("HTTP 416")) {
                    // The partial file does not line up with what the server can resume
                    // (for example, the upstream asset was replaced). Start over once.
                    //noinspection ResultOfMethodCallIgnored
                    part.delete();
                }
                if (attempt == maxAttempts) break;
                try {
                    Thread.sleep(Math.min(10_000L, 1500L * attempt));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("Download cancelled");
                }
            }
        }
        throw last == null ? new IOException("Download failed") : last;
    }

    public static String sha256(File f) throws IOException {
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-256");
        } catch (Exception e) {
            throw new IOException("SHA-256 unavailable", e);
        }
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[1024 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Cancelled");
                md.update(buf, 0, n);
            }
        }
        StringBuilder sb = new StringBuilder(64);
        for (byte b : md.digest()) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }

    /** Extracts the checksum for {@code asset} from a sha256sum-style file. */
    public static String checksumFor(String sumsText, String asset) {
        String suffixMatch = null;
        for (String line : sumsText.split("\\r?\\n")) {
            String s = line.trim();
            if (s.isEmpty() || s.startsWith("#")) continue;
            String[] parts = s.split("\\s+");
            if (parts.length < 2) continue;
            String name = parts[parts.length - 1];
            if (name.startsWith("*")) name = name.substring(1);
            String hash = parts[0].toLowerCase(java.util.Locale.ROOT);
            // An exact file name always wins over a line that only shares the same suffix.
            if (name.equals(asset)) return hash;
            if (suffixMatch == null && name.endsWith("/" + asset)) suffixMatch = hash;
        }
        return suffixMatch;
    }
}
