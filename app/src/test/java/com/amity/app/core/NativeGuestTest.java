package com.amity.app.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;

public class NativeGuestTest {

    private static final String GOOD_OUTPUT = "ohshim: guest root   /data/user/0/com.amity.app/files/oh-native/root\n"
            + "ohshim: guest program /system/bin/sh (301736 bytes)\n"
            + "ohshim: program mapped at 0x7b2c1000, entry 0x7b2c1000\n"
            + "ohshim: interpreter  /lib/ld-musl-aarch64.so.1 (1479896 bytes) mapped at 0x7b3d2000\n"
            + "ohshim: guest stack  0x7b8fe000 (sp 0x7b8fe000)\n"
            + "ohshim: shim code    [0x200000, 0x26f000)\n"
            + "ohshim: seccomp gate installed; entering guest\n"
            + "hello from OpenHarmony musl\n";

    @Test
    public void helloLineAndExitZeroIsWorks() {
        assertEquals(NativeGuest.Verdict.WORKS, NativeGuest.verdictOf(0, GOOD_OUTPUT));
        NativeGuest.Result r = new NativeGuest.Result(NativeGuest.verdictOf(0, GOOD_OUTPUT), 0, GOOD_OUTPUT, "");
        assertTrue(r.ok());
        assertEquals("OpenHarmony sh ran without the VM", r.headline());
    }

    @Test
    public void exitZeroWithoutTheGuestHelloIsNotWorks() {
        // The shim itself exited cleanly but the guest never printed; must not count as success.
        assertEquals(NativeGuest.Verdict.FAILED, NativeGuest.verdictOf(0, "ohshim: seccomp gate installed; entering guest\n"));
        assertEquals(NativeGuest.Verdict.FAILED, NativeGuest.verdictOf(0, ""));
        assertEquals(NativeGuest.Verdict.FAILED, NativeGuest.verdictOf(0, null));
        assertEquals(NativeGuest.Verdict.FAILED, NativeGuest.verdictOf(1, GOOD_OUTPUT));
        assertFalse(new NativeGuest.Result(NativeGuest.Verdict.FAILED, 1, GOOD_OUTPUT, "").ok());
    }

    @Test
    public void shimRefusalAndSigsysDeathAreRefused() {
        String refused = "ohshim: seccomp(SET_MODE_FILTER, TSYNC): Operation not permitted\n";
        assertEquals(NativeGuest.Verdict.REFUSED, NativeGuest.verdictOf(NativeGuest.EXIT_GATE_REFUSED, refused));
        assertEquals(4, NativeGuest.EXIT_GATE_REFUSED);
        assertEquals(159, NativeGuest.EXIT_KILLED_BY_SIGSYS);
        assertEquals(NativeGuest.Verdict.REFUSED, NativeGuest.verdictOf(159, GOOD_OUTPUT));
        assertEquals(NativeGuest.Verdict.REFUSED, NativeGuest.verdictOf(159, ""));
        NativeGuest.Result r = new NativeGuest.Result(NativeGuest.Verdict.REFUSED, 4, refused, "");
        assertEquals("The sandbox refused the shim", r.headline());
        assertFalse(r.ok());
    }

    @Test
    public void otherFailuresAreFailed() {
        String usage = "usage: ohshim <guest-root> <guest-program> [args...]\n";
        assertEquals(NativeGuest.Verdict.FAILED, NativeGuest.verdictOf(2, usage));
        String loadErr = "ohshim: cannot read interpreter /lib/ld-musl-aarch64.so.1\n";
        assertEquals(NativeGuest.Verdict.FAILED, NativeGuest.verdictOf(3, loadErr));
        assertEquals(NativeGuest.Verdict.FAILED, NativeGuest.verdictOf(-1, ""));
        assertEquals("Native test failed",
                new NativeGuest.Result(NativeGuest.Verdict.FAILED, 3, loadErr, "").headline());
    }

    @Test
    public void missingShimOrGuestRootIsReportedWithoutLaunching() throws Exception {
        File noShim = new File("no-such-dir-" + System.nanoTime(), NativeGuest.SHIM_LIB);
        NativeGuest.Result r = NativeGuest.run(noShim, null);
        assertEquals(NativeGuest.Verdict.MISSING, r.verdict);
        assertEquals(-1, r.exitCode);
        assertEquals("", r.output);
        assertEquals("Shim is not in this build", r.headline());

        // Shim path exists (any file), but the guest root has no shell: must not launch either.
        File anyFile = File.createTempFile("amity-shim", ".so");
        anyFile.deleteOnExit();
        NativeGuest.Result r2 = NativeGuest.run(anyFile, new File("no-such-root-" + System.nanoTime()));
        assertEquals(NativeGuest.Verdict.NO_GUEST_ROOT, r2.verdict);
        assertEquals("Guest files are not available", r2.headline());
    }

    @Test
    public void shimPathIsNativeLibraryDirPlusLibName() {
        File bin = NativeGuest.shimBinary(new File("/data/app/example/lib/arm64"));
        assertEquals("libohshim.so", NativeGuest.SHIM_LIB);
        assertEquals(new File("/data/app/example/lib/arm64", "libohshim.so"), bin);
    }

    @Test
    public void guestProgramAndHelloLineMatchTheShimContract() {
        assertEquals("/system/bin/sh", NativeGuest.GUEST_PROGRAM);
        assertEquals("hello from OpenHarmony musl", NativeGuest.HELLO_LINE);
        assertEquals(128 + 31, NativeGuest.EXIT_KILLED_BY_SIGSYS);
    }
}