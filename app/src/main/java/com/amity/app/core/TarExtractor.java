package com.amity.app.core;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Safe .tar.gz extraction for the pinned OpenHarmony QEMU package. */
public final class TarExtractor {
    private TarExtractor() {}

    public interface Progress {
        void onProgress(long bytes, long files, String entry) throws IOException;
    }

    public static final class Result {
        public final File root;
        public final long files;
        public final long bytes;

        Result(File root, long files, long bytes) {
            this.root = root;
            this.files = files;
            this.bytes = bytes;
        }
    }

    public static Result extract(File archive, File dest, Progress progress) throws IOException {
        if (dest.exists()) ImageStore.deleteRecursively(dest);
        if (!dest.mkdirs() && !dest.isDirectory()) throw new IOException("Cannot create " + dest);
        String destCanon = dest.getCanonicalPath() + File.separator;

        long files = 0;
        long bytes = 0;
        long lastReport = 0;
        try (InputStream fin = new BufferedInputStream(new FileInputStream(archive), 1 << 20);
             GzipCompressorInputStream gz = new GzipCompressorInputStream(fin, true);
             TarArchiveInputStream tar = new TarArchiveInputStream(gz, "UTF-8")) {
            TarArchiveEntry e;
            byte[] buf = new byte[256 * 1024];
            while ((e = tar.getNextTarEntry()) != null) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("Extraction cancelled");
                String name = normalize(e.getName());
                if (name.isEmpty() || name.equals(".")) continue;
                File target = new File(dest, name);
                String canon = target.getCanonicalPath();
                if (!canon.startsWith(destCanon)) {
                    throw new IOException("Archive entry escapes destination: " + e.getName());
                }
                if (e.isDirectory()) {
                    if (!target.isDirectory() && !target.mkdirs()) {
                        throw new IOException("Cannot create directory " + target);
                    }
                    continue;
                }
                File parent = target.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                    throw new IOException("Cannot create directory " + parent);
                }
                if (e.isSymbolicLink()) {
                    String link = e.getLinkName();
                    if (link == null || link.isEmpty()) continue;
                    File resolved = new File(parent, link).getCanonicalFile();
                    if (!resolved.getPath().startsWith(destCanon) && !resolved.getPath().equals(dest.getCanonicalPath())) {
                        throw new IOException("Symlink escapes destination: " + e.getName());
                    }
                    //noinspection ResultOfMethodCallIgnored
                    target.delete();
                    try {
                        Files.createSymbolicLink(target.toPath(), new File(link).toPath());
                    } catch (UnsupportedOperationException | IOException ex) {
                        // No symlinks are needed to boot; skip unusual link entries safely.
                    }
                    continue;
                }
                if (e.isLink()) {
                    String link = normalize(e.getLinkName());
                    if (link.isEmpty()) continue;
                    File source = new File(dest, link);
                    String sourceCanon = source.getCanonicalPath();
                    if (!sourceCanon.startsWith(destCanon) || !source.isFile()) continue;
                    //noinspection ResultOfMethodCallIgnored
                    target.delete();
                    try {
                        Path src = source.toPath();
                        Path dst = target.toPath();
                        try {
                            Files.createLink(dst, src);
                        } catch (UnsupportedOperationException | IOException ex) {
                            Files.copy(src, dst, StandardCopyOption.REPLACE_EXISTING);
                        }
                    } catch (IOException ex) {
                        throw new IOException("Cannot create hard link " + e.getName(), ex);
                    }
                    continue;
                }
                long remaining = e.getSize();
                try (OutputStream out = new FileOutputStream(target)) {
                    while (remaining > 0) {
                        int want = (int) Math.min(buf.length, remaining);
                        int n = tar.read(buf, 0, want);
                        if (n <= 0) throw new IOException("Truncated archive while reading " + e.getName());
                        out.write(buf, 0, n);
                        remaining -= n;
                        bytes += n;
                    }
                }
                files++;
                long now = System.currentTimeMillis();
                if (progress != null && now - lastReport > 300) {
                    lastReport = now;
                    progress.onProgress(bytes, files, e.getName());
                }
            }
        }
        File root = pickRoot(dest);
        if (root == null) throw new IOException("Archive did not contain a usable OpenHarmony image");
        return new Result(root, files, bytes);
    }

    private static String normalize(String raw) throws IOException {
        if (raw == null) return "";
        String s = raw.replace('\\', '/');
        while (s.startsWith("./")) s = s.substring(2);
        while (s.startsWith("/")) s = s.substring(1);
        if (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        for (String part : s.split("/")) {
            if (part.equals("..")) throw new IOException("Archive entry contains '..': " + raw);
        }
        return s;
    }

    static File pickRoot(File dest) {
        File[] kids = dest.listFiles();
        if (kids == null) return null;
        File best = null;
        int bestScore = -1;
        for (File k : kids) {
            if (!k.isDirectory()) continue;
            int score = 0;
            for (String rel : QemuCommand.REQUIRED_IMAGE_FILES) {
                if (new File(k, rel).isFile()) score++;
            }
            if (new File(k, "launch").isDirectory()) score++;
            if (score > bestScore || (score == bestScore && best != null
                    && k.getName().compareTo(best.getName()) < 0)) {
                best = k;
                bestScore = score;
            }
        }
        return best;
    }
}
