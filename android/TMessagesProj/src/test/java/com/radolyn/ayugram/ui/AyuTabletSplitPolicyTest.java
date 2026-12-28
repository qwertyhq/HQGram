package com.radolyn.ayugram.ui;

import org.junit.Test;
import java.util.HashMap;
import static org.junit.Assert.*;

public class AyuTabletSplitPolicyTest {
    @Test public void defaultsMatchTelegramBeforeAnyDrag() {
        assertEquals(326, AyuTabletSplitPolicy.width(933, 1, Float.NaN));
        assertEquals(320, AyuTabletSplitPolicy.width(704, 1, Float.NaN));
        assertEquals(856, AyuTabletSplitPolicy.width(2448, 2.625f, Float.NaN));
    }

    @Test public void bothDirectionsRespectUsablePanes() {
        assertEquals(256, AyuTabletSplitPolicy.width(933, 1, .1f));
        assertEquals(559, AyuTabletSplitPolicy.width(933, 1, .95f));
        assertEquals(344, AyuTabletSplitPolicy.width(704, 1, .9f));
        assertTrue(AyuTabletSplitPolicy.canFit(616, 1));
        assertFalse(AyuTabletSplitPolicy.canFit(615, 1));
    }

    @Test public void draggingBeyondEitherEdgeStaysAtItsLimit() {
        assertEquals(256, AyuTabletSplitPolicy.clampWidth(933, 1, -999));
        assertEquals(559, AyuTabletSplitPolicy.clampWidth(933, 1, 9999));
    }

    @Test public void coverAndHalfOpenKeepTheOriginalWidth() {
        assertEquals(326, AyuTabletSplitPolicy.width(933, 1, AyuTabletSplitPolicy.effectiveFraction(false, false, .6f)));
        assertEquals(326, AyuTabletSplitPolicy.width(933, 1, AyuTabletSplitPolicy.effectiveFraction(true, true, .6f)));
        assertEquals(485, AyuTabletSplitPolicy.width(933, 1, AyuTabletSplitPolicy.effectiveFraction(true, false, .52f)));
    }

    @Test public void snapHasHysteresisAndResetUsesExactDefault() {
        assertTrue(AyuTabletSplitPolicy.snap(335, 326, 1, false));
        assertFalse(AyuTabletSplitPolicy.snap(341, 326, 1, false));
        assertTrue(AyuTabletSplitPolicy.snap(350, 326, 1, true));
        assertFalse(AyuTabletSplitPolicy.snap(360, 326, 1, true));
    }

    @Test public void orientationsAreIndependentAndCorruptValuesUseDefault() {
        HashMap<String, Float> saved = new HashMap<>();
        saved.put(AyuTabletSplitPolicy.key(true), .52f);
        saved.put(AyuTabletSplitPolicy.key(false), .4f);
        assertEquals(485, AyuTabletSplitPolicy.width(933, 1, saved.get(AyuTabletSplitPolicy.key(true))));
        assertEquals(282, AyuTabletSplitPolicy.width(704, 1, saved.get(AyuTabletSplitPolicy.key(false))));
        for (float corrupt : new float[]{Float.NaN, Float.POSITIVE_INFINITY, -.2f, 0, 1.1f}) {
            assertEquals(326, AyuTabletSplitPolicy.width(933, 1, corrupt));
        }
    }
}
