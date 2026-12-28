package com.amity.app.core;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class CommandRunnerTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final boolean WINDOWS =
            System.getProperty("os.name", "").toLowerCase().contains("win");

    /** Builds a platform shell argv running {@code script}: cmd /c on Windows, sh -c elsewhere. */
    private static List<String> shell(String script) {
        return WINDOWS ? new ArrayList<>(Arrays.asList("cmd", "/c", script))
                : new ArrayList<>(Arrays.asList("/bin/sh", "-c", script));
    }

    @Test
    public void capturesMergedOutputAndExitCode() {
        String script = WINDOWS
                ? "echo hello-runner & echo oops-on-stderr 1>&2 & exit 3"
                : "echo hello-runner; echo oops-on-stderr >&2; exit 3";
        CommandRunner.Result r = CommandRunner.run(shell(script), null, tmp.getRoot(), 20_000);
        assertTrue(r.started());
        assertFalse(r.timedOut);
        assertEquals(3, r.exitCode);
        assertTrue(r.output, r.output.contains("hello-runner"));
        assertTrue("stderr must be merged into the output", r.output.contains("oops-on-stderr"));
        assertTrue(r.durationMs >= 0);
    }

    @Test
    public void successfulCommandWithNoOutputReturnsEmptyText() {
        CommandRunner.Result r = CommandRunner.run(shell(WINDOWS ? "exit 0" : "true"), null, tmp.getRoot(), 20_000);
        assertTrue(r.started());
        assertFalse(r.timedOut);
        assertEquals(0, r.exitCode);
        assertEquals("", r.output);
    }

    @Test
    public void environmentIsReplacedWithExactlyWhatIsPassed() {
        Map<String, String> env = new LinkedHashMap<>();
        env.put("AMITY_TEST_VAR", "present-value");
        if (WINDOWS) env.put("SystemRoot", System.getenv("SystemRoot")); // cmd.exe needs it
        String script = WINDOWS ? "echo %AMITY_TEST_VAR%" : "echo $AMITY_TEST_VAR";
        CommandRunner.Result r = CommandRunner.run(shell(script), env, tmp.getRoot(), 20_000);
        assertEquals(0, r.exitCode);
        assertEquals("present-value", r.output.trim());
        // The host environment is not inherited: pick a variable this JVM has but we do not pass.
        // (PATH is not usable here: on Linux /bin/sh is dash, which invents a default PATH when
        // none is set, even though the process really was started without one.)
        String hostName = null;
        String hostValue = null;
        for (String name : new String[]{"HOME", "USERPROFILE", "USERNAME", "USER", "LOGNAME", "JAVA_HOME"}) {
            String v = System.getenv(name);
            if (v != null && !v.isEmpty() && !env.containsKey(name)
                    && !v.contains("%") && !v.contains("$")) {
                hostName = name;
                hostValue = v;
                break;
            }
        }
        assertTrue("no usable host environment variable found", hostName != null);
        String probe = WINDOWS
                ? "if defined " + hostName + " (echo [%" + hostName + "%]) else (echo [])"
                : "echo [$" + hostName + "]";
        CommandRunner.Result p = CommandRunner.run(shell(probe), env, tmp.getRoot(), 20_000);
        assertEquals(0, p.exitCode);
        assertFalse("host variable " + hostName + " leaked into the child: " + p.output,
                p.output.contains(hostValue));
    }

    @Test
    public void missingExecutableReportsNotStarted() {
        File missing = new File(tmp.getRoot(), "no-such-proot-binary");
        CommandRunner.Result r = CommandRunner.run(Collections.singletonList(missing.getAbsolutePath()),
                null, tmp.getRoot(), 5_000);
        assertFalse(r.started());
        assertFalse(r.timedOut);
        assertEquals(CommandRunner.NOT_STARTED, r.exitCode);
        assertTrue(r.output, r.output.startsWith("Could not start proot: "));
    }

    @Test
    public void longOutputKeepsOnlyTheTailAndSaysSo() {
        String line = "01234567890123456789012345678901234567890123456789012345678901234567890123456789";
        String script = WINDOWS
                ? "(for /L %i in (1,1,900) do @echo " + line + ") & echo LAST-MARKER"
                : "i=0; while [ $i -lt 900 ]; do echo " + line + "; i=$((i+1)); done; echo LAST-MARKER";
        CommandRunner.Result r = CommandRunner.run(shell(script), null, tmp.getRoot(), 30_000);
        assertEquals(r.output.length() <= CommandRunner.MAX_OUTPUT_CHARS + 80 ? 0 : 1, 0);
        assertTrue(r.output.startsWith("[... earlier output dropped ...]"));
        // cmd.exe ends lines with CRLF, so compare on the trimmed tail.
        assertTrue(r.output.trim().endsWith("LAST-MARKER"));
    }

    @Test
    public void tailBufferKeepsAtMostMaxChars() {
        CommandRunner.Tail t = new CommandRunner.Tail(10);
        t.append("abc".toCharArray(), 0, 3);
        assertFalse(t.dropped());
        assertEquals("abc", t.toString());
        t.append("defghij".toCharArray(), 0, 7);
        assertEquals("abcdefghij", t.toString());
        assertFalse(t.dropped());
        t.append("klm".toCharArray(), 0, 3);
        assertTrue(t.dropped());
        assertEquals("[... earlier output dropped ...]\n" + "defghijklm", t.toString());
        // A single chunk larger than the limit is trimmed from the front too.
        CommandRunner.Tail big = new CommandRunner.Tail(5);
        big.append("0123456789".toCharArray(), 0, 10);
        assertTrue(big.dropped());
        assertEquals("[... earlier output dropped ...]\n56789", big.toString());
        // Appending with an offset only takes the requested slice.
        CommandRunner.Tail off = new CommandRunner.Tail(10);
        off.append("xxHELLOxx".toCharArray(), 2, 5);
        assertEquals("HELLO", off.toString());
    }

    @Test
    public void timeoutStopsTheProcess() {
        String script = WINDOWS ? "ping -n 30 127.0.0.1 > nul" : "sleep 30";
        long start = System.currentTimeMillis();
        CommandRunner.Result r = CommandRunner.run(shell(script), null, tmp.getRoot(), 700);
        long took = System.currentTimeMillis() - start;
        assertTrue(r.timedOut);
        assertEquals(CommandRunner.TIMED_OUT, r.exitCode);
        assertTrue("should give up quickly, took " + took + " ms", took < 8_000);
    }

    @Test
    public void runsInTheRequestedWorkingDirectory() throws IOException {
        File dir = tmp.newFolder("workdir");
        String script = WINDOWS ? "cd" : "pwd";
        CommandRunner.Result r = CommandRunner.run(shell(script), null, dir, 20_000);
        assertEquals(0, r.exitCode);
        assertEquals(dir.getCanonicalPath(), r.output.trim());
    }
}
