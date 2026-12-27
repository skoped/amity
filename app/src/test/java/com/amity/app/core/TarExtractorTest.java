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

    private static final class Entry {
        final String name;
        final byte[] data;
        final byte type;
        final String link;

        Entry(String name, String text, byte type, String link) {
            this.name = name;
            this.data = text == null ? new byte[0] : text.getBytes(StandardCharsets.UTF_8);
            this.type = type;
            this.link = link;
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
                tar.putArchiveEntry(te);
                if (e.type == TarConstants.LF_NORMAL) tar.write(e.data);
                tar.closeArchiveEntry();
            }
        }
        return f;
    }

    private static List<Entry> validEntries(String rootPrefix, int size) {
        List<Entry> list = new ArrayList<>();
        list.add(dir(rootPrefix + "/"));
        for (String rel : QemuCommand.REQUIRED_IMAGE_FILES) {
            list.add(file(rootPrefix + "/" + rel, "content-of-" + rel + "-" + "x".repeat(size)));
        }
        list.add(dir(rootPrefix + "/launch/"));
        list.add(file(rootPrefix + "/launch/qemu_run.sh", "#!/bin/sh\n"));
        list.add(file(rootPrefix + "/README.md", "hello"));
        return list;
    }

    private static Entry[] arr(List<Entry> l) {
        return l.toArray(new Entry[0]);
    }

    @Test
    public void extractsAValidImageAndPicksItsRoot() throws Exception {
        String prefix = "openharmony-qemu-arm64-arm64_virt-phone";
        List<Entry> entries = validEntries(prefix, 20);
        entries.add(hardlink(prefix + "/README-hardlink.md", prefix + "/README.md"));
        File tar = archive("good.tar.gz", arr(entries));
        File dest = new File(tmp.getRoot(), "dest-good");

        final long[] last = new long[2];
        TarExtractor.Result r = TarExtractor.extract(tar, dest, (bytes, files, entry) -> {
            last[0] = bytes;
            last[1] = files;
        });

        assertEquals(prefix, r.root.getName());
        assertEquals(r.root.getCanonicalFile(), new File(dest, prefix).getCanonicalFile());
        // 8 required images + qemu_run.sh + README.md = 10 regular files.
        assertEquals(10, r.files);
        long expectedBytes = 0;
        for (Entry e : entries) if (e.type == TarConstants.LF_NORMAL) expectedBytes += e.data.length;
        assertEquals(expectedBytes, r.bytes);
        for (String rel : QemuCommand.REQUIRED_IMAGE_FILES) {
            assertTrue(rel, new File(r.root, rel).isFile());
        }
        assertEquals("hello", new String(Files.readAllBytes(new File(r.root, "README-hardlink.md").toPath()),
                StandardCharsets.UTF_8));
        // Directories are created even when they arrive as their own entries.
        assertTrue(new File(r.root, "launch").isDirectory());
    }

    @Test
    public void rejectsDirectoryTraversalEntry() throws Exception {
        File tar = archive("traversal.tar.gz",
                dir("openharmony/"),
                file("openharmony/images/Image", "ok"),
                file("../evil.txt", "owned"));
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
    public void stripsLeadingSlashesSoAbsoluteEntriesStayInsideDestination() throws Exception {
        List<Entry> entries = validEntries("openharmony", 1);
        entries.add(file("/absolute.txt", "inside"));
        File tar = archive("absolute.tar.gz", arr(entries));
        File dest = new File(tmp.getRoot(), "dest-absolute");
        TarExtractor.Result r = TarExtractor.extract(tar, dest, null);
        assertEquals("openharmony", r.root.getName());
        File f = new File(dest, "absolute.txt");
        assertTrue(f.isFile());
        assertEquals("inside", new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
    }

    @Test
    public void rejectsSymlinkThatEscapesDestination() throws Exception {
        File tar = archive("symlink.tar.gz",
                dir("openharmony/"),
                file("openharmony/images/Image", "ok"),
                symlink("openharmony/escape", "../../outside"));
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
    public void paxAndGnuLongNamesStillResolveUnderDestination() throws Exception {
        String longDir = "openharmony/" + "a".repeat(120) + "/" + "b".repeat(120);
        List<Entry> entries = validEntries("openharmony", 1);
        entries.add(file(longDir + "/long.txt", "long-name"));
        File tar = archive("long.tar.gz", arr(entries));
        File dest = new File(tmp.getRoot(), "dest-long");
        TarExtractor.Result r = TarExtractor.extract(tar, dest, null);
        assertEquals("openharmony", r.root.getName());
        assertEquals("long-name", new String(Files.readAllBytes(new File(dest, longDir + "/long.txt").toPath()),
                StandardCharsets.UTF_8));
    }
}
