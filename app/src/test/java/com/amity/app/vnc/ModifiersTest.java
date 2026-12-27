package com.amity.app.vnc;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ModifiersTest {
    private static final class Ev {
        final int sym, qnum;
        final boolean down;
        Ev(int sym, int qnum, boolean down) { this.sym = sym; this.qnum = qnum; this.down = down; }
        @Override public String toString() { return sym + (down ? " down" : " up"); }
    }

    @Test
    public void tapArmsOneShotAndNextKeyReleasesIt() {
        List<Ev> events = new ArrayList<>();
        Modifiers m = new Modifiers();
        m.setSink((sym, qnum, down) -> events.add(new Ev(sym, qnum, down)));

        m.press(Modifiers.CTRL);
        m.release(Modifiers.CTRL);
        assertEquals(Modifiers.ONESHOT, m.state(Modifiers.CTRL));
        assertTrue(m.active(Modifiers.CTRL));
        assertEquals(1, events.size());
        assertTrue(events.get(0).down);

        // A normal key press: held modifiers are marked as used, one-shots release on key up.
        m.keyDown();
        m.keyUp();
        assertEquals(Modifiers.OFF, m.state(Modifiers.CTRL));
        assertEquals(2, events.size());
        assertFalse(events.get(1).down);
        assertEquals(Keysyms.CONTROL_L, events.get(1).sym);
    }

    @Test
    public void tappingTwiceLocksThenTappingAgainUnlocks() {
        List<Ev> events = new ArrayList<>();
        Modifiers m = new Modifiers();
        m.setSink((sym, qnum, down) -> events.add(new Ev(sym, qnum, down)));

        m.press(Modifiers.ALT);
        m.release(Modifiers.ALT);
        assertEquals(Modifiers.ONESHOT, m.state(Modifiers.ALT));
        m.press(Modifiers.ALT);
        m.release(Modifiers.ALT);
        assertEquals(Modifiers.LOCKED, m.state(Modifiers.ALT));
        assertEquals("only the initial press reached the guest", 1, events.size());

        m.keyDown();
        m.keyUp();
        assertEquals("locked modifiers survive a key press", Modifiers.LOCKED, m.state(Modifiers.ALT));

        m.press(Modifiers.ALT);
        m.release(Modifiers.ALT);
        assertEquals(Modifiers.OFF, m.state(Modifiers.ALT));
        assertEquals(2, events.size());
        assertFalse(events.get(1).down);
    }

    @Test
    public void holdingWhilePressingAKeySendsAChordAndReleasesOnFingerUp() {
        List<Ev> events = new ArrayList<>();
        Modifiers m = new Modifiers();
        m.setSink((sym, qnum, down) -> events.add(new Ev(sym, qnum, down)));

        m.press(Modifiers.SHIFT);
        assertEquals(Modifiers.HELD, m.state(Modifiers.SHIFT));
        m.keyDown();
        m.release(Modifiers.SHIFT);
        assertEquals("used while held: release immediately", Modifiers.OFF, m.state(Modifiers.SHIFT));
        assertEquals(2, events.size());
        assertFalse(events.get(1).down);
    }

    @Test
    public void resetDropsAllStateAndOptionallySendsKeyUps() {
        List<Ev> events = new ArrayList<>();
        Modifiers m = new Modifiers();
        m.setSink((sym, qnum, down) -> events.add(new Ev(sym, qnum, down)));
        m.press(Modifiers.WIN);
        m.press(Modifiers.ALTGR);
        m.release(Modifiers.WIN);
        int before = events.size();

        m.reset(false);
        assertFalse(m.active(Modifiers.WIN));
        assertFalse(m.active(Modifiers.ALTGR));
        assertEquals(before, events.size());

        m.press(Modifiers.CTRL);
        m.release(Modifiers.CTRL);
        int mid = events.size();
        m.reset(true);
        assertEquals(mid + 1, events.size());
        assertFalse(events.get(events.size() - 1).down);
        assertEquals(Keysyms.CONTROL_L, events.get(events.size() - 1).sym);
    }
}
