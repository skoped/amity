package com.amity.app.core;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** JVM checks for the ELF dependency reader and the native console command rules. */
public class NativeBackendTest {

    /** Builds a minimal little-endian ELF64 with DT_NEEDED entries and an optional interpreter. */
    private static byte[] elf(boolean aarch64, boolean pie, String interp, String soname, String... needed) {
        int phoff = 64, phnum = 3, phentsize = 56;
        int dynOff = phoff + phnum * phentsize;          // 232
        int dynEntries = needed.length + 3 + (soname != null ? 1 : 0); // needed + strtab + strsz + null (+ soname)
        int dynBytes = dynEntries * 16;
        int interpOff = dynOff + dynBytes;
        int interpLen = interp == null ? 0 : interp.length() + 1;
        int strOff = interpOff + interpLen;              // 16-aligned not required
        StringBuilder strs = new StringBuilder();
        int[] neededAt = new int[needed.length];
        for (int i = 0; i < needed.length; i++) {
            neededAt[i] = strs.length();
            strs.append(needed[i]).append('\0');
        }
        int sonameAt = strs.length();
        if (soname != null) strs.append(soname).append('\0');
        byte[] strBytes = strs.toString().getBytes(StandardCharsets.UTF_8);
        int size = strOff + strBytes.length;

        ByteBuffer b = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
        b.put(new byte[]{0x7f, 'E', 'L', 'F', 2, 1, 1, 0});
        b.position(16);
        b.putShort((short) (pie ? 3 : 2));
        b.putShort((short) (aarch64 ? 183 : 62));
        b.putInt(1);
        b.position(32);
        b.putLong(phoff).putLong(0).putInt(0).putShort((short) 64).putShort((short) phentsize).putShort((short) phnum);
        int vbase = 0x1000;
        // PT_LOAD covering the whole file
        b.position(phoff);
        b.putInt(1).putInt(4).putLong(0).putLong(vbase).putLong(vbase).putLong(size).putLong(size).putLong(0x1000);
        // PT_INTERP
        b.position(phoff + 56);
        b.putInt(3).putInt(4).putLong(interp == null ? 0 : interpOff).putLong(0).putLong(0)
                .putLong(interpLen).putLong(interpLen).putLong(1);
        // PT_DYNAMIC
        b.position(phoff + 112);
        b.putInt(2).putInt(6).putLong(dynOff).putLong(vbase + dynOff).putLong(vbase + dynOff)
                .putLong(dynBytes).putLong(dynBytes).putLong(8);
        // dynamic entries
        b.position(dynOff);
        for (int off : neededAt) b.putLong(1).putLong(off);
        b.putLong(5).putLong(vbase + strOff);          // DT_STRTAB
        b.putLong(10).putLong(strBytes.length);         // DT_STRSZ
        if (soname != null) b.putLong(14).putLong(sonameAt);
        b.putLong(0).putLong(0);
        if (interp != null) {
            b.position(interpOff);
            b.put(interp.getBytes(StandardCharsets.UTF_8)).put((byte) 0);
        }
        b.position(strOff);
        b.put(strBytes);
        return b.array();
    }

    @Test
    public void readsInterpreterSonameAndNeededInOrder() {
        byte[] data = elf(true, true, "/lib/ld-musl-aarch64.so.1", "libdemo.so",
                "libc.so", "libcrypto_openssl.so", "libselinux.so");
        ElfNeeded.Info info = ElfNeeded.parse(data);
        assertTrue(info.valid());
        assertEquals("/lib/ld-musl-aarch64.so.1", info.interpreter);
        assertEquals("libdemo.so", info.soname);
        assertEquals(Arrays.asList("libc.so", "libcrypto_openssl.so", "libselinux.so"), info.needed);
    }

    @Test
    public void rejectsOtherArchitecturesNonPieAndGarbage() {
        assertFalse(ElfNeeded.parse(elf(false, true, null, null)).valid());       // x86_64
        assertFalse(ElfNeeded.parse(elf(true, false, null, null)).valid());      // ET_EXEC
        assertFalse(ElfNeeded.parse(new byte[]{1, 2, 3}).valid());
        assertFalse(ElfNeeded.parse(null).valid());
        // Truncated after the header must not throw.
        byte[] full = elf(true, true, null, null, "libc.so");
        ElfNeeded.Info cut = ElfNeeded.parse(Arrays.copyOf(full, 70));
        assertTrue(cut.elf64);
    }

    @Test
    public void parsesConsoleCommandsAndRefusesOtherPrograms() {
        NativeBackend.Command c = NativeBackend.parse("  /system/bin/toybox ls -l '/system/my dir'  ");
        assertTrue(c != null);
        assertEquals("/system/bin/toybox", c.program);
        assertEquals(Arrays.asList("ls", "-l", "/system/my dir"), c.args);
        assertNull(NativeBackend.parse(""));
        assertNull(NativeBackend.parse("/data/local/tmp/x"));
        assertNull(NativeBackend.parse("/system/bin/"));
        assertNull(NativeBackend.parse("/system/bin/../../data/x"));
        assertNull(NativeBackend.parse("/system/bin/sh -c '" + repeat('x', NativeBackend.MAX_COMMAND_CHARS) + "'"));
    }

    @Test
    public void presetsAreProgramsUnderSystemBinAndQuotedReadably() {
        List<NativeBackend.Command> presets = NativeBackend.presets();
        assertTrue(presets.size() >= 3);
        for (NativeBackend.Command c : presets) {
            assertTrue(c.program, c.program.startsWith(NativeBackend.GUEST_BIN_PREFIX));
            assertFalse(c.args.isEmpty());
        }
        NativeBackend.Command hello = presets.get(0);
        assertEquals(NativeGuest.GUEST_PROGRAM, hello.program);
        assertEquals("-c 'echo hello from OpenHarmony musl'", hello.line().substring(hello.program.length() + 1));
    }

    private static String repeat(char ch, int n) {
        char[] a = new char[n];
        Arrays.fill(a, ch);
        return new String(a);
    }
}