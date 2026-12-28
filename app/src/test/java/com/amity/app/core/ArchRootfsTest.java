package com.amity.app.core;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class ArchRootfsTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private ArchRootfs fs() throws IOException {
        return new ArchRootfs(tmp.newFolder("files"));
    }

    private static void write(File f, String text) throws IOException {
        File parent = f.getParentFile();
        if (parent != null) assertTrue(parent.isDirectory() || parent.mkdirs());
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    private static File validRoot(File dir) throws IOException {
        assertTrue(dir.isDirectory() || dir.mkdirs());
        for (String rel : ArchRootfs.REQUIRED) write(new File(dir, rel), "x");
        return dir;
    }

    @Test
    public void layoutLivesUnderTheAppFilesDirectory() throws IOException {
        ArchRootfs fs = fs();
        File linux = new File(fs.linuxDir(), "");
        assertEquals("linux", linux.getName());
        assertEquals(new File(fs.linuxDir(), "rootfs").getAbsoluteFile(), fs.rootfsDir().getAbsoluteFile());
        assertEquals(new File(fs.linuxDir(), "staging").getAbsoluteFile(), fs.stagingDir().getAbsoluteFile());
        assertEquals("lib", fs.libDir().getName());
        assertEquals("proot", fs.prootDir().getName());
        assertEquals(new File(fs.prootDir(), "loader").getAbsoluteFile(), fs.loaderFile().getAbsoluteFile());
        assertEquals("tmp", fs.tmpDir().getName());
        assertEquals("l2s", fs.l2sDir().getName());
        assertEquals(AmityConfig.ROOTFS_ASSET + ".part", fs.archivePart().getName());
        assertEquals(new File(fs.rootfsDir(), ArchRootfs.MARKER).getAbsoluteFile(), fs.markerFile().getAbsoluteFile());
        // Nothing exists yet, so nothing is installed.
        assertFalse(fs.isInstalled());
    }

    @Test
    public void validRootNeedsEveryRequiredFile() throws IOException {
        File dir = tmp.newFolder("root");
        assertFalse(ArchRootfs.isValidRoot(dir));
        assertFalse(ArchRootfs.isValidRoot(null));
        assertFalse(ArchRootfs.isValidRoot(new File(tmp.getRoot(), "does-not-exist")));
        for (String rel : ArchRootfs.REQUIRED) write(new File(dir, rel), "x");
        assertTrue(ArchRootfs.isValidRoot(dir));
        // A directory where a file is expected does not count.
        File pacman = new File(dir, "usr/bin/pacman");
        assertTrue(pacman.delete());
        assertTrue(pacman.mkdirs());
        assertFalse(ArchRootfs.isValidRoot(dir));
    }

    @Test
    public void pickRootPrefersTheDirectoryItselfThenAValidChild() throws IOException {
        File dest = tmp.newFolder("extract");
        assertNull(ArchRootfs.pickRoot(dest));
        assertNull(ArchRootfs.pickRoot(null));

        validRoot(new File(dest, "zeta"));
        validRoot(new File(dest, "alpha"));
        File notARoot = new File(dest, "aaa");
        assertTrue(notARoot.mkdirs());
        assertEquals(new File(dest, "alpha"), ArchRootfs.pickRoot(dest));

        // Once the directory itself is a root it wins over any child.
        validRoot(dest);
        assertEquals(dest, ArchRootfs.pickRoot(dest));
    }

    @Test
    public void ensureWorkingDirsCreatesLibProotTmpAndL2s() throws IOException {
        ArchRootfs fs = fs();
        fs.ensureWorkingDirs();
        for (File d : new File[]{fs.linuxDir(), fs.libDir(), fs.prootDir(), fs.tmpDir(), fs.l2sDir()}) {
            assertTrue(d.getPath(), d.isDirectory());
        }
    }

    @Test
    public void stageProotFilesCopiesTheApkNativesToTheNamesProotExpects() throws IOException {
        ArchRootfs fs = fs();
        File nativeDir = tmp.newFolder("native");
        write(new File(nativeDir, Proot.PROOT_LIB), "proot-binary");
        write(new File(nativeDir, Proot.LOADER_LIB), "loader-bytes");
        write(new File(nativeDir, Proot.TALLOC_LIB), "talloc-bytes");
        write(new File(nativeDir, Proot.SHMEM_LIB), "shmem-bytes");

        fs.stageProotFiles(nativeDir);

        assertEquals("loader-bytes", new String(Files.readAllBytes(fs.loaderFile().toPath()), StandardCharsets.UTF_8));
        assertEquals("talloc-bytes", new String(Files.readAllBytes(new File(fs.libDir(), "libtalloc.so.2").toPath()),
                StandardCharsets.UTF_8));
        assertEquals("shmem-bytes", new String(Files.readAllBytes(new File(fs.libDir(), "libandroid-shmem.so").toPath()),
                StandardCharsets.UTF_8));
        // Calling it again overwrites the staged copies.
        write(new File(nativeDir, Proot.TALLOC_LIB), "talloc-v2");
        fs.stageProotFiles(nativeDir);
        assertEquals("talloc-v2", new String(Files.readAllBytes(new File(fs.libDir(), "libtalloc.so.2").toPath()),
                StandardCharsets.UTF_8));
    }

    @Test
    public void stageProotFilesFailsClearlyWhenTheBuildHasNoProotFiles() throws IOException {
        ArchRootfs fs = fs();
        File nativeDir = tmp.newFolder("native-empty");
        try {
            fs.stageProotFiles(nativeDir);
            fail("expected the missing loader to be reported");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(Proot.LOADER_LIB));
            assertTrue(e.getMessage(), e.getMessage().contains("packaged without proot"));
        }
        assertFalse(fs.loaderFile().exists());
    }

    @Test
    public void writeResolvConfReplacesTheSystemdSymlinkWithAPlainFile() throws IOException {
        ArchRootfs fs = fs();
        File etc = new File(fs.rootfsDir(), "etc");
        assertTrue(etc.mkdirs());
        // Simulates the rootfs: etc/resolv.conf -> /run/systemd/resolve/resolv.conf. On the test
        // machine the link points at a local file that must stay untouched.
        File linkTarget = new File(tmp.getRoot(), "systemd-resolv.conf");
        write(linkTarget, "DO NOT TOUCH");
        Path resolv = new File(etc, "resolv.conf").toPath();
        try {
            Files.createSymbolicLink(resolv, linkTarget.toPath());
        } catch (UnsupportedOperationException | IOException e) {
            // No symlink support on this test machine: still exercise the plain-file path below.
            write(new File(etc, "resolv.conf"), "old");
        }

        fs.writeResolvConf();

        File conf = new File(etc, "resolv.conf");
        assertTrue(conf.isFile());
        assertFalse("resolv.conf must not be a symlink any more", Files.isSymbolicLink(conf.toPath()));
        assertEquals(ArchRootfs.RESOLV_CONF, new String(Files.readAllBytes(conf.toPath()), StandardCharsets.UTF_8));
        assertTrue(ArchRootfs.RESOLV_CONF.contains("nameserver 8.8.8.8"));
        assertTrue(ArchRootfs.RESOLV_CONF.contains("nameserver 8.8.4.4"));
        assertEquals("the symlink target must not be followed", "DO NOT TOUCH",
                new String(Files.readAllBytes(linkTarget.toPath()), StandardCharsets.UTF_8));
    }

    @Test
    public void markerRoundTripsAndMakesTheRootCountAsInstalled() throws IOException {
        ArchRootfs fs = fs();
        validRoot(fs.rootfsDir());
        assertFalse(fs.isInstalled());
        fs.writeMarker(12345, 2112939831L);
        assertTrue(fs.isInstalled());

        Map<String, String> m = ArchRootfs.parseMarker(
                new String(Files.readAllBytes(fs.markerFile().toPath()), StandardCharsets.UTF_8));
        assertEquals(AmityConfig.APP_VERSION, m.get("version"));
        assertEquals(AmityConfig.ROOTFS_ASSET, m.get("source"));
        assertEquals(AmityConfig.ROOTFS_SHA256, m.get("sha256"));
        assertEquals("12345", m.get("files"));
        assertEquals("2112939831", m.get("bytes"));
        assertNotNull(m.get("installed"));

        // A marker without a valid root is not an installation.
        ArchRootfs.deleteRecursively(fs.rootfsDir());
        fs.rootfsDir().mkdirs();
        fs.writeMarker(1, 2);
        assertFalse(fs.isInstalled());
    }

    @Test
    public void parseMarkerIgnoresBlankAndMalformedLines() {
        Map<String, String> m = ArchRootfs.parseMarker("a=1\n\nbad line\n=b\nc = 3 \r\nnoequals");
        assertEquals(2, m.size());
        assertEquals("1", m.get("a"));
        assertEquals("3", m.get("c"));
        assertTrue(ArchRootfs.parseMarker(null).isEmpty());
    }

    @Test
    public void deleteRecursivelyRemovesTreesWithoutFollowingSymlinks() throws IOException {
        File outside = tmp.newFolder("outside");
        File keep = new File(outside, "keep.txt");
        write(keep, "still here");

        File tree = tmp.newFolder("tree");
        write(new File(tree, "a/b/c.txt"), "bye");
        boolean linked = true;
        try {
            Files.createSymbolicLink(new File(tree, "a/link-to-outside").toPath(), outside.toPath());
            Files.createSymbolicLink(new File(tree, "dir-link").toPath(), outside.toPath());
        } catch (UnsupportedOperationException | IOException e) {
            linked = false;
        }

        ArchRootfs.deleteRecursively(tree);

        assertFalse(tree.exists());
        assertTrue("the symlink target outside the tree must survive", keep.isFile());
        assertEquals("still here", new String(Files.readAllBytes(keep.toPath()), StandardCharsets.UTF_8));
        if (linked) assertTrue(outside.isDirectory());
        // Null and missing paths are ignored.
        ArchRootfs.deleteRecursively(null);
        ArchRootfs.deleteRecursively(new File(tmp.getRoot(), "never-existed"));
    }
}
