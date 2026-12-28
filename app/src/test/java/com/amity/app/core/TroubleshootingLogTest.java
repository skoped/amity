package com.amity.app.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class TroubleshootingLogTest {

    private static final long T = 1796000000000L; // fixed instant so the header is stable

    @Test
    public void sectionShowsTitleAndBodyAndFallsBackToNone() {
        assertEquals("== Device ==\nabc", TroubleshootingLog.section("Device", "  abc  \r\n"));
        assertEquals("== Device ==\n(none)", TroubleshootingLog.section("Device", null));
        assertEquals("== Device ==\n(none)", TroubleshootingLog.section("Device", "   \n "));
    }

    @Test
    public void resultListsVerdictExitCodeAndOutput() {
        String s = TroubleshootingLog.result("WORKS", 0, "ohshim: ok\r\nhello from OpenHarmony musl\r\n");
        assertTrue(s.contains("verdict: WORKS"));
        assertTrue(s.contains("exit code: 0"));
        assertTrue(s.contains("--- output ---\nohshim: ok\nhello from OpenHarmony musl"));
        assertFalse(s.contains("\r"));

        String notRun = TroubleshootingLog.result(null, -1, "");
        assertTrue(notRun.contains("verdict: not run yet"));
        assertTrue(notRun.contains("exit code: -1"));
        assertTrue(notRun.contains("(no output)"));
    }

    @Test
    public void renderPutsHeaderFirstAndSkipsBlankSections() {
        String log = TroubleshootingLog.render("0.2.0-alpha.4", 5, T,
                TroubleshootingLog.section("Device", "Device: test"),
                "",
                null,
                TroubleshootingLog.section("QEMU virtual machine", "(none)"));
        assertTrue(log.startsWith("Amity troubleshooting log\nApp: 0.2.0-alpha.4 (versionCode 5)\nGenerated: "));
        assertTrue(log.contains(" UTC\n"));
        assertTrue(log.contains("Nothing in this file is uploaded"));
        assertTrue(log.contains("== Device ==\nDevice: test"));
        assertTrue(log.contains("== QEMU virtual machine ==\n(none)"));
        assertTrue(log.trim().endsWith("-- end of log --"));
        assertEquals(-1, log.indexOf("== null =="));
    }

    @Test
    public void renderKeepsSectionOrder() {
        String log = TroubleshootingLog.render("v", 1, T, "== A ==\n1", "== B ==\n2", "== C ==\n3");
        int a = log.indexOf("== A =="), b = log.indexOf("== B =="), c = log.indexOf("== C ==");
        assertTrue(a > 0 && a < b && b < c);
        assertTrue(log.contains("== A ==\n1\n\n== B ==\n2\n\n== C ==\n3\n"));
    }

    @Test
    public void renderToleratesNoSections() {
        String log = TroubleshootingLog.render("v", 1, T);
        assertTrue(log.contains("-- end of log --"));
        String log2 = TroubleshootingLog.render("v", 1, T, (String[]) null);
        assertTrue(log2.contains("-- end of log --"));
    }
}