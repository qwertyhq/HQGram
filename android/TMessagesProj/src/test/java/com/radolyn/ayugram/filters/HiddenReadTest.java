package com.radolyn.ayugram.filters;

import org.junit.Test;
import java.util.Arrays;
import static org.junit.Assert.assertEquals;

public class HiddenReadTest {
    private static final int NONE = Integer.MIN_VALUE;
    private static int extend(int visible, boolean bottom, boolean show, Integer... newestFirst) {
        return HiddenRead.extend(Arrays.asList(newestFirst), visible, bottom, show, i -> i,
                i -> i > 0, i -> i == 6 || i == 5 || i == 3, i -> i == 8);
    }
    @Test public void hiddenTail() { assertEquals(6, extend(4, false, false, 6, 5, 4)); }
    @Test public void stopAtVisible() { assertEquals(3, extend(2, false, false, 6, 5, 4, 3, 2)); }
    @Test public void hiddenOnlyAtBottom() {
        assertEquals(6, extend(NONE, true, false, 6, 5));
        assertEquals(NONE, extend(NONE, false, false, 6, 5));
        assertEquals(NONE, extend(NONE, true, false, 6, 5, 4));
    }
    @Test public void albumUsesHighestVisibleMember() {
        assertEquals(6, extend(4, false, false, 6, 5, 4, 3, 2));
    }
    @Test public void ignoreLocalAndDateRows() { assertEquals(6, extend(4, false, false, -7, 6, 0, 5, 4)); }
    @Test public void revealDoesNotDisableTextFilters() {
        assertEquals(4, extend(4, false, true, 6, 5, 4));
        assertEquals(8, extend(7, false, true, 8, 7));
    }
}
