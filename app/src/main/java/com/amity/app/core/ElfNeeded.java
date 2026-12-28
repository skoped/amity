package com.amity.app.core;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Reads the dynamic-linking metadata out of an ELF64 little-endian aarch64 binary:
 * its interpreter ({@code PT_INTERP}), the libraries it asks for ({@code DT_NEEDED}) and its
 * own soname ({@code DT_SONAME}). Pure Java so the native backend can work out the complete
 * dependency chain of a guest program on the device before handing it to {@code ohshim}.
 */
public final class ElfNeeded {
    private ElfNeeded() {}

    public static final class Info {
        public final boolean elf64;
        public final boolean aarch64;
        public final boolean pie;
        /** Interpreter path, or "" for a static binary. */
        public final String interpreter;
        /** Soname, or "" when the binary has none. */
        public final String soname;
        /** DT_NEEDED names in file order. */
        public final List<String> needed;

        Info(boolean elf64, boolean aarch64, boolean pie, String interpreter, String soname, List<String> needed) {
            this.elf64 = elf64;
            this.aarch64 = aarch64;
            this.pie = pie;
            this.interpreter = interpreter == null ? "" : interpreter;
            this.soname = soname == null ? "" : soname;
            this.needed = Collections.unmodifiableList(needed);
        }

        public boolean valid() {
            return elf64 && aarch64 && pie;
        }
    }

    private static final int PT_LOAD = 1;
    private static final int PT_DYNAMIC = 2;
    private static final int PT_INTERP = 3;
    private static final long DT_NULL = 0;
    private static final long DT_NEEDED = 1;
    private static final long DT_STRTAB = 5;
    private static final long DT_STRSZ = 10;
    private static final long DT_SONAME = 14;

    private static final class Segment {
        final int type;
        final long offset, vaddr, filesz, memsz;
        Segment(int type, long offset, long vaddr, long filesz, long memsz) {
            this.type = type; this.offset = offset; this.vaddr = vaddr;
            this.filesz = filesz; this.memsz = memsz;
        }
    }

    /** Parses {@code data}; never throws — malformed input yields an Info with valid() == false. */
    public static Info parse(byte[] data) {
        List<String> needed = new ArrayList<>();
        if (data == null || data.length < 64) return new Info(false, false, false, "", "", needed);
        boolean elf = data[0] == 0x7f && data[1] == 'E' && data[2] == 'L' && data[3] == 'F';
        boolean elf64 = elf && data[4] == 2 && data[5] == 1;
        if (!elf64) return new Info(false, false, false, "", "", needed);
        int eType = u16(data, 16);
        int eMachine = u16(data, 18);
        long phoff = u64(data, 32);
        int phentsize = u16(data, 54);
        int phnum = u16(data, 56);
        boolean aarch64 = eMachine == 183; // EM_AARCH64
        boolean pie = eType == 3;          // ET_DYN
        if (phentsize < 56 || phnum == 0 || phnum > 1024 || phoff < 0 || phoff > data.length) {
            return new Info(true, aarch64, pie, "", "", needed);
        }

        List<Segment> segs = new ArrayList<>();
        String interp = "";
        for (int i = 0; i < phnum; i++) {
            long off = phoff + (long) i * phentsize;
            if (off < 0 || off + 56 > data.length) break;
            int p = (int) off;
            int type = (int) u32(data, p);
            long pOffset = u64(data, p + 8);
            long pVaddr = u64(data, p + 16);
            long pFilesz = u64(data, p + 32);
            long pMemsz = u64(data, p + 40);
            segs.add(new Segment(type, pOffset, pVaddr, pFilesz, pMemsz));
            if (type == PT_INTERP && pOffset >= 0 && pFilesz > 0 && pFilesz < 4096
                    && pOffset + pFilesz <= data.length) {
                interp = cstr(data, (int) pOffset, (int) pFilesz);
            }
        }

        String soname = "";
        long strtab = -1, strsz = 0;
        List<Long> neededOffsets = new ArrayList<>();
        for (Segment s : segs) {
            if (s.type != PT_DYNAMIC) continue;
            long end = Math.min(data.length, s.offset + s.filesz);
            for (long p = s.offset; p + 16 <= end; p += 16) {
                int q = (int) p;
                long tag = u64(data, q);
                long val = u64(data, q + 8);
                if (tag == DT_NULL) break;
                if (tag == DT_NEEDED) neededOffsets.add(val);
                else if (tag == DT_STRTAB) strtab = val;
                else if (tag == DT_STRSZ) strsz = val;
                else if (tag == DT_SONAME) soname = "@" + val; // resolved after the loop
            }
            break;
        }
        long strOff = strtab >= 0 ? vaddrToOffset(segs, strtab) : -1;
        if (strOff >= 0 && strOff < data.length) {
            for (long no : neededOffsets) {
                String n = cstrAt(data, strOff + no, strsz, data.length);
                if (!n.isEmpty()) needed.add(n);
            }
            if (soname.startsWith("@")) {
                try {
                    soname = cstrAt(data, strOff + Long.parseLong(soname.substring(1)), strsz, data.length);
                } catch (NumberFormatException e) {
                    soname = "";
                }
            }
        } else {
            soname = "";
        }
        return new Info(true, aarch64, pie, interp, soname, needed);
    }

    private static long vaddrToOffset(List<Segment> segs, long vaddr) {
        for (Segment s : segs) {
            if (s.type != PT_LOAD) continue;
            if (vaddr >= s.vaddr && vaddr < s.vaddr + s.filesz) {
                return s.offset + (vaddr - s.vaddr);
            }
        }
        return -1;
    }

    private static String cstr(byte[] d, int off, int max) {
        int end = off;
        int limit = Math.min(d.length, off + max);
        while (end < limit && d[end] != 0) end++;
        return new String(d, off, end - off, StandardCharsets.UTF_8);
    }

    private static String cstrAt(byte[] d, long off, long strsz, int len) {
        if (off < 0 || off >= len) return "";
        long limit = len;
        if (strsz > 0 && off + strsz < limit) limit = off + strsz;
        int end = (int) off;
        while (end < limit && d[end] != 0) end++;
        return new String(d, (int) off, end - (int) off, StandardCharsets.UTF_8);
    }

    private static int u16(byte[] d, int o) {
        return (d[o] & 0xff) | ((d[o + 1] & 0xff) << 8);
    }

    private static long u32(byte[] d, int o) {
        return (d[o] & 0xffL) | ((d[o + 1] & 0xffL) << 8) | ((d[o + 2] & 0xffL) << 16)
                | ((d[o + 3] & 0xffL) << 24);
    }

    private static long u64(byte[] d, int o) {
        return u32(d, o) | (u32(d, o + 4) << 32);
    }
}