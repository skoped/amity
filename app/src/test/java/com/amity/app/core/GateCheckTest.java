package com.amity.app.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;

public class GateCheckTest {

    private static final String OK_OUTPUT = "ohgate: guest code   [0x239000, 0x239030)  48 bytes\n"
            + "ohgate: seccomp gate installed over the guest range\n"
            + "ohgate: hello from guest code, through the seccomp gate\n"
            + "ohgate: guest getpid = 4242, host getpid = 4242 (match)\n"
            + "ohgate: traps=4 (write, getpid, getuid, unused; host getpid untrapped)\n"
            + "ohgate: ALL OK\n";

    @Test
    public void allOkLineAndExitZeroIsWorks() {
        assertEquals(GateCheck.Verdict.WORKS, GateCheck.verdictOf(0, OK_OUTPUT));
        GateCheck.Result r = new GateCheck.Result(GateCheck.verdictOf(0, OK_OUTPUT), 0, OK_OUTPUT);
        assertTrue(r.ok());
        assertEquals("Gate works inside Amity's sandbox", r.headline());
    }

    @Test
    public void exitZeroWithoutTheAllOkLineIsNotWorks() {
        assertEquals(GateCheck.Verdict.FAILED, GateCheck.verdictOf(0, "ohgate: something else\n"));
        assertEquals(GateCheck.Verdict.FAILED, GateCheck.verdictOf(0, ""));
        assertEquals(GateCheck.Verdict.FAILED, GateCheck.verdictOf(0, null));
    }

    @Test
    public void failedProbeOutputIsFailed() {
        String out = "ohgate: FAIL guest getuid = 0, host getuid = 10123\n"
                + "ohgate: traps=4 (write, getpid, getuid, unused; host getpid untrapped)\n"
                + "ohgate: FAILED\n";
        assertEquals(GateCheck.Verdict.FAILED, GateCheck.verdictOf(1, out));
        assertFalse(new GateCheck.Result(GateCheck.Verdict.FAILED, 1, out).ok());
        assertEquals("Gate check failed", new GateCheck.Result(GateCheck.Verdict.FAILED, 1, out).headline());
    }

    @Test
    public void installRefusalIsRefused() {
        String out = "ohgate: seccomp(SET_MODE_FILTER, TSYNC): Operation not permitted\n";
        assertEquals(GateCheck.Verdict.REFUSED, GateCheck.verdictOf(GateCheck.EXIT_GATE_REFUSED, out));
        assertEquals("The sandbox refused the gate",
                new GateCheck.Result(GateCheck.Verdict.REFUSED, 2, out).headline());
        // Killed by SIGSYS default action (no handler): 128 + 31.
        assertEquals(159, GateCheck.EXIT_KILLED_BY_SIGSYS);
        assertEquals(GateCheck.Verdict.REFUSED, GateCheck.verdictOf(159, ""));
    }

    @Test
    public void missingBinaryIsReportedWithoutLaunching() {
        File missing = new File("no-such-dir-" + System.nanoTime(), GateCheck.PROBE_LIB);
        GateCheck.Result r = GateCheck.run(missing, null);
        assertEquals(GateCheck.Verdict.MISSING, r.verdict);
        assertEquals(-1, r.exitCode);
        assertEquals("", r.output);
        assertEquals("Probe is not in this build", r.headline());
    }

    @Test
    public void probePathIsNativeLibraryDirPlusLibName() {
        File bin = GateCheck.probeBinary(new File("/data/app/example/lib/arm64"));
        assertEquals(GateCheck.PROBE_LIB, bin.getName());
        assertEquals(new File("/data/app/example/lib/arm64", "libohgate.so"), bin);
    }

    @Test
    public void readBoundedCapsOutputAndDrainsTheRest() throws Exception {
        byte[] big = new byte[20_000];
        java.util.Arrays.fill(big, (byte) 'x');
        String s = GateCheck.readBounded(new ByteArrayInputStream(big), 4096);
        assertEquals(4096, s.length());
    }

    @Test
    public void readBoundedKeepsShortOutputWhole() throws Exception {
        String text = "ohgate: ALL OK\n";
        String s = GateCheck.readBounded(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), 4096);
        assertEquals(text, s);
    }
}