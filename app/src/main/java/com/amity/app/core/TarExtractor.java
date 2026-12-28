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
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Safe .tar.gz extraction for the pinned Arch Linux ARM rootfs. */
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

    /**
     * Extracts {@code archive} into the empty directory {@code dest}. Directory traversal
     * ('..' entries), symlinks that would leave {@code dest} and hard links to missing or
     * outside files are rejected. Absolute symlink targets (for example etc/resolv.conf ->
     * /run/systemd/resolve/resolv.conf) are treated as guest-root paths and must resolve
     * inside {@code dest}. Execute bits from the archive are applied to regular files,
     * because Android's kernel checks them when proot runs the guest programs.
     */
    public static Result extract(File archive, File dest, Progress progress) throws IOException {
        ArchRootfs.deleteRecursively(dest);
        if (!dest.mkdirs() && !dest.isDirectory()) throw new IOException("Cannot create " + dest);
        String destCanon = dest.getCanonicalPath();
        String destPrefix = destCanon + File.separator;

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
                if (!canon.startsWith(destPrefix)) {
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
                    // An absolute target is a path inside the guest root (= dest), not on the host.
                    File resolved = (link.startsWith("/") ? new File(dest, link.substring(1))
                            : new File(parent, link)).getCanonicalFile();
                    if (!inside(resolved, destCanon, destPrefix)) {
                        throw new IOException("Symlink escapes destination: " + e.getName());
                    }
                    //noinspection ResultOfMethodCallIgnored
                    target.delete();
                    try {
                        Files.createSymbolicLink(target.toPath(), new File(link).toPath());
                    } catch (UnsupportedOperationException | IOException ex) {
                        // File systems without symlink support cannot host a Linux root anyway;
                        // skip unusual link entries safely instead of aborting the extraction.
                    }
                    continue;
                }
                if (e.isLink()) {
                    String link = normalize(e.getLinkName());
                    if (link.isEmpty()) continue;
                    // normalize() rejects '..' and strips leading slashes, so the target is a plain
                    // path relative to dest. It is checked without following symlinks: the official
                    // tarball has no hard links to symlinks, but other tarballs might.
                    Path src = new File(dest, link).toPath();
                    Path dst = target.toPath();
                    boolean isLink = Files.isSymbolicLink(src);
                    if (!isLink && !Files.isRegularFile(src, LinkOption.NOFOLLOW_LINKS)) {
                        throw new IOException("Hard link target is missing: " + e.getName()
                                + " -> " + e.getLinkName());
                    }
                    //noinspection ResultOfMethodCallIgnored
                    target.delete();
                    try {
                        try {
                            Files.createLink(dst, src);
                        } catch (UnsupportedOperationException | IOException ex) {
                            // Fall back to a copy when the file system refuses hard links.
                            if (isLink) {
                                Files.copy(src, dst, StandardCopyOption.REPLACE_EXISTING, LinkOption.NOFOLLOW_LINKS);
                            } else {
                                Files.copy(src, dst, StandardCopyOption.REPLACE_EXISTING);
                            }
                        }
                    } catch (IOException ex) {
                        throw new IOException("Cannot create hard link " + e.getName(), ex);
                    }
                    continue;
                }
                if (!e.isFile()) continue; // device nodes, fifos: none exist in the official rootfs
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
                // Android's kernel enforces the execute bit when proot execs a guest program,
                // and Java creates files without it, so copy it from the archive entry.
                if ((e.getMode() & 0111) != 0) {
                    //noinspection ResultOfMethodCallIgnored
                    target.setExecutable(true, false);
                }
                files++;
                long now = System.currentTimeMillis();
                if (progress != null && now - lastReport > 300) {
                    lastReport = now;
                    progress.onProgress(bytes, files, e.getName());
                }
            }
        }
        File root = ArchRootfs.pickRoot(dest);
        if (root == null) throw new IOException("Archive did not contain a usable Arch Linux ARM root");
        return new Result(root, files, bytes);
    }

    private static boolean inside(File resolved, String destCanon, String destPrefix) throws IOException {
        String p = resolved.getCanonicalPath();
        return p.equals(destCanon) || p.startsWith(destPrefix);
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
}
