package com.amity.app.core;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.archivers.tar.TarConstants;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class TarExtractorTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final boolean WINDOWS =
            System.getProperty("os.name", "").toLowerCase().contains("win");

    private static final class Entry {
        final String name;
        final byte[] data;
        final byte type;
        final String link;
        int mode = -1;

        Entry(String name, String text, byte type, String link) {
            this.name = name;
            this.data = text == null ? new byte[0] : text.getBytes(StandardCharsets.UTF_8);
            this.type = type;
            this.link = link;
        }

        Entry mode(int m) {
            this.mode = m;
            return this;
        }
    }

    private static Entry file(String name, String text) {
        return new Entry(name, text, TarConstants.LF_NORMAL, null);
    }

    private static Entry dir(String name) {
        return new Entry(name, "", TarConstants.LF_DIR, null);
    }

    private static Entry symlink(String name, String target) {
        return new Entry(name, "", TarConstants.LF_SYMLINK, target);
    }

    private static Entry hardlink(String name, String target) {
        return new Entry(name, "", TarConstants.LF_LINK, target);
    }

    private File archive(String name, Entry... entries) throws IOException {
        File f = new File(tmp.getRoot(), name);
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(
                new GzipCompressorOutputStream(new FileOutputStream(f)))) {
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            for (Entry e : entries) {
                TarArchiveEntry te = new TarArchiveEntry(e.name, e.type);
                if (e.type == TarConstants.LF_NORMAL) te.setSize(e.data.length);
                if (e.link != null) te.setLinkName(e.link);
                if (e.mode >= 0) te.setMode(e.mode);
                tar.putArchiveEntry(te);
                if (e.type == TarConstants.LF_NORMAL) tar.write(e.data);
                tar.closeArchiveEntry();
            }
        }
        return f;
    }

    /** The files ArchRootfs.REQUIRED expects, plus some directories, under {@code prefix}. */
    private static List<Entry> requiredRoot(String prefix) {
        String p = prefix.isEmpty() ? "" : prefix + "/";
        List<Entry> list = new ArrayList<>();
        list.add(dir(prefix.isEmpty() ? "usr/" : p));
        list.add(dir(p + "usr/"));
        list.add(dir(p + "usr/bin/"));
        list.add(dir(p + "usr/lib/"));
        list.add(dir(p + "etc/"));
        list.add(file(p + "usr/bin/pacman", "#!/bin/bash\n# pacman\n").mode(0755));
        list.add(file(p + "usr/bin/bash", "ELF-bash-" + "x".repeat(40)).mode(0755));
        list.add(file(p + "usr/bin/env", "ELF-env-" + "y".repeat(20)).mode(0755));
        list.add(file(p + "etc/pacman.conf", "[options]\nHoldPkg = pacman\n").mode(0644));
        list.add(file(p + "usr/lib/ld-linux-aarch64.so.1", "ELF-ld-" + "z".repeat(30)).mode(0755));
        return list;
    }

    private static Entry[] arr(List<Entry> l) {
        return l.toArray(new Entry[0]);
    }

    @Test
    public void extractsTheOfficialLayoutAtTheTopLevel() throws Exception {
        List<Entry> entries = requiredRoot("");
        entries.add(file("usr/lib/os-release", "NAME=Arch Linux ARM\n"));
        entries.add(symlink("usr/bin/sh", "bash"));
        entries.add(symlink("etc/os-release", "/usr/lib/os-release"));
        entries.add(symlink("etc/resolv.conf", "/run/systemd/resolve/resolv.conf"));
        entries.add(hardlink("usr/bin/bash-hard", "usr/bin/bash"));
        entries.add(hardlink("usr/bin/sh-hard", "usr/bin/sh"));
        File tar = archive("good.tar.gz", arr(entries));
        File dest = new File(tmp.getRoot(), "dest-good");

        final long[] last = new long[2];
        final long[] prev = {-1};
        final int[] calls = {0};
        TarExtractor.Result r = TarExtractor.extract(tar, dest, (bytes, files, entry) -> {
            calls[0]++;
            assertTrue("progress must not go backwards", bytes >= prev[0]);
            prev[0] = bytes;
            last[0] = bytes;
            last[1] = files;
        });

        // No top-level folder in the official tarball: the destination itself is the root.
        assertEquals(dest.getCanonicalFile(), r.root.getCanonicalFile());
        assertTrue(ArchRootfs.isValidRoot(r.root));
        // 5 required files + usr/lib/os-release = 6 regular files.
        assertEquals(6, r.files);
        long expectedBytes = 0;
        for (Entry e : entries) if (e.type == TarConstants.LF_NORMAL) expectedBytes += e.data.length;
        assertEquals(expectedBytes, r.bytes);
        // Progress is throttled to one report per 300 ms, so only its shape is checked here.
        assertTrue(calls[0] >= 1);
        assertTrue(last[0] > 0 && last[0] <= expectedBytes);
        assertTrue(last[1] >= 1 && last[1] <= 6);

        for (String rel : ArchRootfs.REQUIRED) {
            assertTrue(rel, new File(r.root, rel).isFile());
        }
        // Relative symlink.
        File sh = new File(r.root, "usr/bin/sh");
        assertTrue(Files.isSymbolicLink(sh.toPath()));
        assertEquals("bash", Files.readSymbolicLink(sh.toPath()).toString());
        // Absolute symlink: kept as an absolute guest path, never resolved on the host.
        File osRelease = new File(r.root, "etc/os-release");
        assertTrue(Files.isSymbolicLink(osRelease.toPath()));
        assertEquals("/usr/lib/os-release",
                Files.readSymbolicLink(osRelease.toPath()).toString().replace('\\', '/'));
        // Hard links carry the content of their target.
        File hard = new File(r.root, "usr/bin/bash-hard");
        assertTrue(hard.isFile());
        assertEquals(new String(Files.readAllBytes(new File(r.root, "usr/bin/bash").toPath()), StandardCharsets.UTF_8),
                new String(Files.readAllBytes(hard.toPath()), StandardCharsets.UTF_8));
        assertTrue(new File(r.root, "usr/bin/sh-hard").exists());

        // Execute bits come from the archive; Java creates files without them.
        if (!WINDOWS) {
            assertTrue("pacman must be executable", new File(r.root, "usr/bin/pacman").canExecute());
            assertTrue("bash must be executable", new File(r.root, "usr/bin/bash").canExecute());
            assertTrue("ld-linux must be executable", new File(r.root, "usr/lib/ld-linux-aarch64.so.1").canExecute());
            assertFalse("pacman.conf must not be executable", new File(r.root, "etc/pacman.conf").canExecute());
        }
    }

    @Test
    public void findsARootInsideATopLevelDirectory() throws Exception {
        List<Entry> entries = requiredRoot("ArchLinuxARM");
        File tar = archive("nested.tar.gz", arr(entries));
        File dest = new File(tmp.getRoot(), "dest-nested");
        TarExtractor.Result r = TarExtractor.extract(tar, dest, null);
        assertEquals("ArchLinuxARM", r.root.getName());
        assertEquals(new File(dest, "ArchLinuxARM").getCanonicalFile(), r.root.getCanonicalFile());
        assertEquals(5, r.files);
    }

    @Test
    public void failsWhenNoUsableRootIsInTheArchive() throws Exception {
        File tar = archive("noroot.tar.gz", dir("stuff/"), file("stuff/readme.txt", "nothing here"));
        File dest = new File(tmp.getRoot(), "dest-noroot");
        try {
            TarExtractor.extract(tar, dest, null);
            fail("expected the missing root to be reported");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("usable Arch Linux ARM root"));
        }
    }

    @Test
    public void rejectsDirectoryTraversalEntry() throws Exception {
        List<Entry> entries = requiredRoot("");
        entries.add(file("../evil.txt", "owned"));
        File tar = archive("traversal.tar.gz", arr(entries));
        File dest = new File(tmp.getRoot(), "dest-traversal");
        try {
            TarExtractor.extract(tar, dest, null);
            fail("expected traversal to be rejected");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(".."));
        }
        assertFalse(new File(tmp.getRoot(), "evil.txt").exists());
        assertFalse(new File(dest.getParentFile(), "evil.txt").exists());
    }

    @Test
    public void rejectsSymlinkThatEscapesDestination() throws Exception {
        List<Entry> entries = requiredRoot("");
        entries.add(symlink("usr/bin/escape", "../../../outside"));
        File tar = archive("symlink.tar.gz", arr(entries));
        File dest = new File(tmp.getRoot(), "dest-symlink");
        try {
            TarExtractor.extract(tar, dest, null);
            fail("expected escaping symlink to be rejected");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Symlink escapes"));
        }
        assertFalse(new File(tmp.getRoot(), "outside").exists());
    }

    @Test
    public void rejectsHardLinkToAMissingFile() throws Exception {
        List<Entry> entries = requiredRoot("");
        entries.add(hardlink("usr/bin/ghost", "usr/bin/does-not-exist"));
        File tar = archive("hardlink.tar.gz", arr(entries));
        File dest = new File(tmp.getRoot(), "dest-hardlink");
        try {
            TarExtractor.extract(tar, dest, null);
            fail("expected the missing hard link target to be rejected");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Hard link target is missing"));
        }
    }

    @Test
    public void stripsLeadingSlashesAndDotSlashSoEntriesStayInsideDestination() throws Exception {
        List<Entry> entries = requiredRoot("");
        entries.add(file("/absolute.txt", "inside"));
        entries.add(file("./dotted.txt", "inside too"));
        File tar = archive("absolute.tar.gz", arr(entries));
        File dest = new File(tmp.getRoot(), "dest-absolute");
        TarExtractor.Result r = TarExtractor.extract(tar, dest, null);
        assertEquals(dest.getCanonicalFile(), r.root.getCanonicalFile());
        assertEquals("inside", new String(Files.readAllBytes(new File(dest, "absolute.txt").toPath()), StandardCharsets.UTF_8));
        assertEquals("inside too", new String(Files.readAllBytes(new File(dest, "dotted.txt").toPath()), StandardCharsets.UTF_8));
    }

    @Test
    public void paxAndGnuLongNamesStillResolveUnderDestination() throws Exception {
        String longDir = "usr/share/" + "a".repeat(120) + "/" + "b".repeat(120);
        List<Entry> entries = requiredRoot("");
        entries.add(dir(longDir));
        entries.add(file(longDir + "/long.txt", "long-name"));
        File tar = archive("long.tar.gz", arr(entries));
        File dest = new File(tmp.getRoot(), "dest-long");
        TarExtractor.extract(tar, dest, null);
        assertEquals("long-name", new String(Files.readAllBytes(new File(dest, longDir + "/long.txt").toPath()),
                StandardCharsets.UTF_8));
    }
}
