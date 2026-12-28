package com.radolyn.ayugram.ui;

import org.junit.Test;
import static org.junit.Assert.*;

public class AyuPaneLayoutPolicyTest {
    @Test public void smallCommittedResizeStillRebuildsTheText() {
        assertFalse(AyuPaneLayoutPolicy.rebuild(600, 590, 52, 4, 4, false));
        assertTrue(AyuPaneLayoutPolicy.rebuild(600, 590, 52, 4, 5, false));
    }
    @Test public void dragKeepsExistingContentAndDefersGenerationChange() {
        assertEquals(600, AyuPaneLayoutPolicy.contentWidth(490, 600, true));
        assertFalse(AyuPaneLayoutPolicy.rebuild(600, 490, 52, 4, 5, true));
        assertEquals(490, AyuPaneLayoutPolicy.contentWidth(490, 600, false));
        assertTrue(AyuPaneLayoutPolicy.rebuild(600, 490, 52, 4, 5, false));
    }
    @Test public void newRowsAndOrdinaryWindowChangesStillHaveUsableWidths() {
        assertEquals(490, AyuPaneLayoutPolicy.contentWidth(490, 0, true));
        assertTrue(AyuPaneLayoutPolicy.rebuild(600, 490, 52, 4, 4, false));
        assertTrue(AyuPaneLayoutPolicy.rebuild(600, 599, 0, 4, 4, false));
        assertFalse(AyuPaneLayoutPolicy.rebuild(600, 600, 0, 4, 4, false));
    }
}
