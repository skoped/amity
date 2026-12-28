package com.amity.app.core;

import org.junit.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** Pure-JVM checks of the VM resource rules (SharedPreferences paths need a device). */
public class VmSettingsTest {
    @Test
    public void autoCpusKeepsTheOldTwoToFourRule() {
        assertEquals(2, VmSettings.autoCpus(1));
        assertEquals(2, VmSettings.autoCpus(2));
        assertEquals(3, VmSettings.autoCpus(3));
        assertEquals(4, VmSettings.autoCpus(4));
        assertEquals(4, VmSettings.autoCpus(8));
    }

    @Test
    public void cpuChoicesStartWithAutoAndAreUnique() {
        assertEquals(0, VmSettings.CPU_CHOICES[0]);
        Set<Integer> seen = new HashSet<>();
        for (int c : VmSettings.CPU_CHOICES) {
            assertTrue("duplicate choice " + c, seen.add(c));
            assertTrue("choice out of range: " + c, c == 0 || (c >= 2 && c <= 8));
        }
    }

    @Test
    public void resolutionsStayPhoneFriendlyAndKeepTheDefaultFirst() {
        assertEquals(720, VmSettings.RESOLUTIONS[0][0]);
        assertEquals(1280, VmSettings.RESOLUTIONS[0][1]);
        // The lighter 540x960 option is appended last so stored indexes keep their meaning.
        int[] last = VmSettings.RESOLUTIONS[VmSettings.RESOLUTIONS.length - 1];
        assertEquals(540, last[0]);
        assertEquals(960, last[1]);
        for (int[] r : VmSettings.RESOLUTIONS) {
            assertTrue(r[0] >= 320 && r[1] >= 320);
        }
    }
}