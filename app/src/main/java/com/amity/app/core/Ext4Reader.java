package com.amity.app.core;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Minimal read-only ext4 reader, enough to pull files and symlinks out of OpenHarmony's
 * {@code system.img} on the device. It handles 4 KiB blocks, 64-bit group descriptors, extents
 * (including depth &gt; 0), inline small files and fast/slow symlinks. Pure Java, no Android
 * APIs, so it is unit-tested on the JVM against small synthetic images.
 *
 * <p>This exists for the native route (docs/NATIVE-RUNTIME.md): Amity never mounts the image
 * (that needs root), it reads the few guest binaries it needs straight out of the ext4 data.
 */
public final class Ext4Reader implements Closeable {
    private static final int EXT4_EXTENTS_FL = 0x00080000;
    private static final int EXT4_INLINE_DATA_FL = 0x10000000;
    private static final int EXT4_EXT_MAGIC = 0xF30A;
    private static final int S_IFMT = 0xF000;
    private static final int S_IFDIR = 0x4000;
    private static final int S_IFREG = 0x8000;
    private static final int S_IFLNK = 0xA000;

    /** One inode: its type, size and the 60 bytes that hold extents or an inline body. */
    public static final class Inode {
        public final int ino;
        public final int mode;
        public final long size;
        public final int flags;
        final byte[] iblock;

        Inode(int ino, int mode, long size, int flags, byte[] iblock) {
            this.ino = ino;
            this.mode = mode;
            this.size = size;
            this.flags = flags;
            this.iblock = iblock;
        }

        public boolean isDir() { return (mode & S_IFMT) == S_IFDIR; }
        public boolean isFile() { return (mode & S_IFMT) == S_IFREG; }
        public boolean isSymlink() { return (mode & S_IFMT) == S_IFLNK; }
    }

    private static final class Extent {
        final long logicalBlock;
        final long length;
        final long physicalBlock;
        final boolean uninitialised;
        Extent(long logicalBlock, long length, long physicalBlock, boolean uninitialised) {
            this.logicalBlock = logicalBlock;
            this.length = length;
            this.physicalBlock = physicalBlock;
            this.uninitialised = uninitialised;
        }
    }

    private final RandomAccessFile raf;
    private final int blockSize;
    private final long inodesPerGroup;
    private final long gdtOffset;
    private final int descSize;
    private final boolean is64;
    private final int inodeSize;
    private final Map<Integer, Inode> inodeCache = new HashMap<>();

    public Ext4Reader(File image) throws IOException {
        raf = new RandomAccessFile(image, "r");
        try {
            byte[] sb = readAt(1024, 1024);
            ByteBuffer b = le(sb);
            long inodesCount = u32(b, 0);
            long logBlockSize = u32(b, 24);
            if (logBlockSize > 6) throw new IOException("ext4: bad block size");
            blockSize = 1024 << (int) logBlockSize;
            long firstDataBlock = u32(b, 20);
            inodesPerGroup = u32(b, 40);
            int magic = b.getShort(56) & 0xFFFF;
            if (magic != 0xEF53) throw new IOException("ext4: bad superblock magic");
            long rev = u32(b, 76);
            inodeSize = rev == 0 ? 128 : (b.getShort(88) & 0xFFFF);
            int incompat = b.getInt(96);
            is64 = (incompat & 0x80) != 0;
            descSize = is64 ? Math.max(64, b.getShort(254) & 0xFFFF) : 32;
            gdtOffset = (firstDataBlock + 1) * blockSize;
            if (inodesCount <= 0 || inodesPerGroup <= 0 || inodeSize < 128 || inodeSize > 1024) {
                throw new IOException("ext4: unsupported superblock layout");
            }
        } catch (IOException | RuntimeException e) {
            raf.close();
            throw e instanceof IOException ? (IOException) e : new IOException("ext4: " + e, e);
        }
    }

    private static ByteBuffer le(byte[] data) {
        return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static long u32(ByteBuffer b, int off) {
        return b.getInt(off) & 0xFFFFFFFFL;
    }

    private byte[] readAt(long offset, int length) throws IOException {
        byte[] out = new byte[length];
        raf.seek(offset);
        raf.readFully(out);
        return out;
    }

    public Inode inode(int ino) throws IOException {
        if (ino < 1) throw new IOException("ext4: bad inode " + ino);
        Inode cached = inodeCache.get(ino);
        if (cached != null) return cached;
        long group = (ino - 1L) / inodesPerGroup;
        long index = (ino - 1L) % inodesPerGroup;
        byte[] gd = readAt(gdtOffset + group * descSize, descSize);
        ByteBuffer g = le(gd);
        long table = u32(g, 8);
        if (is64 && descSize >= 64) table |= u32(g, 0x28) << 32; /* high 32 bits only when non-zero */
        byte[] raw = readAt(table * blockSize + index * inodeSize, inodeSize);
        ByteBuffer r = le(raw);
        int mode = r.getShort(0) & 0xFFFF;
        long size = u32(r, 4);
        int flags = r.getInt(32);
        byte[] iblock = new byte[60];
        System.arraycopy(raw, 40, iblock, 0, 60);
        if ((mode & S_IFMT) == S_IFREG) size |= ((long) r.getInt(108)) << 32;
        Inode in = new Inode(ino, mode, size, flags, iblock);
        inodeCache.put(ino, in);
        return in;
    }

    private void collectExtents(byte[] node, List<Extent> out) throws IOException {
        ByteBuffer n = le(node);
        if ((n.getShort(0) & 0xFFFF) != EXT4_EXT_MAGIC) throw new IOException("ext4: bad extent header");
        int entries = n.getShort(2) & 0xFFFF;
        int depth = n.getShort(6) & 0xFFFF;
        int limit = Math.min(entries, (node.length - 12) / 12);
        for (int k = 0; k < limit; k++) {
            int off = 12 + 12 * k;
            if (depth == 0) {
                long logical = u32(n, off);
                long len = n.getShort(off + 4) & 0xFFFF;
                long hi = n.getShort(off + 6) & 0xFFFF;
                long lo = u32(n, off + 8);
                boolean uninit = false;
                if (len > 32768) { len -= 32768; uninit = true; }
                out.add(new Extent(logical, len, (hi << 32) | lo, uninit));
            } else {
                long lo = u32(n, off + 4);
                long hi = n.getShort(off + 8) & 0xFFFF;
                byte[] leaf = readAt(((hi << 32) | lo) * blockSize, blockSize);
                collectExtents(leaf, out);
            }
        }
    }

    /** File contents for a regular file. */
    public byte[] readFile(Inode inode) throws IOException {
        if (!inode.isFile() && !inode.isDir()) {
            throw new IOException("ext4: inode " + inode.ino + " is not a regular file or directory");
        }
        long size = inode.size;
        if (size > Integer.MAX_VALUE - 16) throw new IOException("ext4: file too large: " + size);
        if ((inode.flags & EXT4_INLINE_DATA_FL) != 0 && size <= 60) {
            byte[] out = new byte[(int) size];
            System.arraycopy(inode.iblock, 0, out, 0, out.length);
            return out;
        }
        if ((le(inode.iblock).getShort(0) & 0xFFFF) != EXT4_EXT_MAGIC) {
            throw new IOException("ext4: inode " + inode.ino + " has no extent tree");
        }
        return readExtents(inode, (int) size);
    }

    /** Copies every initialised extent to its logical position; holes stay zero. */
    private byte[] readExtents(Inode inode, int size) throws IOException {
        List<Extent> extents = new ArrayList<>();
        collectExtents(inode.iblock, extents);
        byte[] out = new byte[size];
        for (Extent e : extents) {
            long start = e.logicalBlock * blockSize;
            if (e.uninitialised || start >= size) continue;
            int len = (int) Math.min(e.length * blockSize, (long) size - start);
            if (len <= 0) continue;
            byte[] chunk = readAt(e.physicalBlock * blockSize, len);
            System.arraycopy(chunk, 0, out, (int) start, len);
        }
        return out;
    }

    /** Names in a directory mapped to their inode numbers. */
    public Map<String, Integer> list(Inode dir) throws IOException {
        if (!dir.isDir()) throw new IOException("ext4: inode " + dir.ino + " is not a directory");
        byte[] data = readFile(dir);
        Map<String, Integer> out = new LinkedHashMap<>();
        ByteBuffer b = le(data);
        int pos = 0;
        while (pos + 8 <= data.length) {
            int ino = b.getInt(pos);
            int recLen = b.getShort(pos + 4) & 0xFFFF;
            int nameLen = data[pos + 6] & 0xFF;
            if (recLen < 8 || pos + 8 + nameLen > data.length) break;
            String name = new String(data, pos + 8, nameLen, StandardCharsets.UTF_8);
            if (ino != 0 && !".".equals(name) && !"..".equals(name)) out.put(name, ino);
            pos += recLen;
        }
        return out;
    }

    /** Resolves an absolute or relative path; returns null when a component is missing. */
    public Inode lookup(String path) throws IOException {
        Inode cur = inode(2);
        if (path == null) return null;
        for (String part : path.split("/")) {
            if (part.isEmpty()) continue;
            if (!cur.isDir()) return null;
            Integer ino = list(cur).get(part);
            if (ino == null) return null;
            cur = inode(ino);
        }
        return cur;
    }

    /** Target of a symlink (fast inline or slow stored in a block). */
    public String readlink(Inode link) throws IOException {
        if (!link.isSymlink()) throw new IOException("ext4: inode " + link.ino + " is not a symlink");
        byte[] raw;
        if ((link.flags & EXT4_INLINE_DATA_FL) == 0 && link.size <= 60) {
            raw = new byte[(int) link.size];
            System.arraycopy(link.iblock, 0, raw, 0, raw.length);
        } else {
            raw = readFileBody(link);
        }
        return new String(raw, StandardCharsets.UTF_8);
    }

    /** Like readFile but for symlinks longer than 60 bytes (stored in blocks, not in the inode). */
    private byte[] readFileBody(Inode inode) throws IOException {
        long size = inode.size;
        if (size > Integer.MAX_VALUE - 16) throw new IOException("ext4: file too large: " + size);
        return readExtents(inode, (int) size);
    }

    @Override
    public void close() throws IOException {
        raf.close();
    }
}