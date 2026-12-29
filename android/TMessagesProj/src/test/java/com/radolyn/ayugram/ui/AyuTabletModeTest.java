package com.radolyn.ayugram.ui;

import org.junit.Test;
import static org.junit.Assert.*;

public class AyuTabletModeTest {
    private final AyuTabletMode mode = new AyuTabletMode();

    @Test public void applicationDecidesWithoutWindow() {
        assertTrue(mode.resolve(true));
        assertFalse(mode.resolve(false));
    }

    @Test public void unfoldedWindowDoesNotWaitForTheApplication() {
        mode.shown(false);
        mode.hidden();
        mode.shown(true);
        assertTrue(mode.resolve(false));
        assertTrue(mode.resolve(true));
    }

    @Test public void foldedWindowDoesNotWaitForTheApplication() {
        mode.shown(true);
        mode.hidden();
        mode.shown(false);
        assertFalse(mode.resolve(true));
        assertFalse(mode.resolve(false));
    }

    @Test public void applicationAheadOfAVisibleWindowChangesNothing() {
        mode.shown(false);
        assertFalse(mode.resolve(true));
        mode.shown(true);
        assertTrue(mode.resolve(true));
    }

    @Test public void hiddenWindowFollowsTheApplication() {
        mode.shown(false);
        mode.hidden();
        assertTrue(mode.resolve(true));
        assertFalse(mode.resolve(false));
        assertTrue(mode.resolve(true));
    }
}
