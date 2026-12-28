package com.radolyn.ayugram.theme;

import org.junit.Test;
import static org.junit.Assert.*;

public class AyuMonetThemePolicyTest {
    @Test public void stableIdentitiesAndDarkness() {
        assertEquals(Boolean.FALSE, AyuMonetThemePolicy.isDark("Monet Light"));
        assertEquals(Boolean.TRUE, AyuMonetThemePolicy.isDark("Monet Dark"));
        assertEquals(Boolean.TRUE, AyuMonetThemePolicy.isDark("Monet Black"));
        assertNull(AyuMonetThemePolicy.isDark("Night"));
        assertNull(AyuMonetThemePolicy.isDark(null));
    }

    @Test public void changesRefreshOnceAndIgnoreOldAndroid() {
        AyuMonetThemePolicy.RefreshState state = new AyuMonetThemePolicy.RefreshState(7L);
        assertFalse(state.changed(30, 8L));
        assertFalse(state.changed(31, 7L));
        assertTrue(state.changed(31, 8L));
        assertFalse(state.changed(31, 8L));
        assertTrue(state.changed(37, 9L));
    }
}
