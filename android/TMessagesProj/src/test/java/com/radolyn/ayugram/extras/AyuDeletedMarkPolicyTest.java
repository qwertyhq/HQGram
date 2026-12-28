package com.radolyn.ayugram.extras;

import org.junit.Test;
import static org.junit.Assert.*;

public class AyuDeletedMarkPolicyTest {
    @Test public void iconIsDefaultUntilCustomTextWasSavedAndEnabled() {
        assertFalse(AyuDeletedMarkPolicy.usesText(false, false));
        assertFalse(AyuDeletedMarkPolicy.usesText(false, true));
        assertFalse(AyuDeletedMarkPolicy.usesText(true, false));
        assertTrue(AyuDeletedMarkPolicy.usesText(true, true));
    }

    @Test public void iconTakesOneMeasuredSlotAtBothFontScales() {
        int normal = AyuDeletedMarkPolicy.iconWidth(12);
        int large = AyuDeletedMarkPolicy.iconWidth(12 * 1.15f);
        assertTrue(normal > 0);
        assertTrue(large > normal);
        assertTrue(normal >= 12 * 0.9f);
        assertTrue(large >= 12 * 1.15f * 0.9f);
    }
}
