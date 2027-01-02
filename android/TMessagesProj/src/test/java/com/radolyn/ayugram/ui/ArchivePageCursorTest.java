package com.radolyn.ayugram.ui;

import org.junit.Test;
import static org.junit.Assert.*;

public class ArchivePageCursorTest {
    @Test public void hiddenFirstPageDoesNotHideTheNextMatch() {
        var cursor = new AyuMessageArchive.PageCursor();
        assertTrue(cursor.needsNextPage(40, 0, 40));
        assertEquals(40, cursor.offset);
        assertFalse(cursor.endReached);
        assertFalse(cursor.needsNextPage(1, 1, 40));
        assertEquals(41, cursor.offset);
        assertTrue(cursor.endReached);
    }

    @Test public void partialVisibilityDoesNotShiftTheOffsetOrFinishEarly() {
        var cursor = new AyuMessageArchive.PageCursor();
        assertFalse(cursor.needsNextPage(40, 39, 40));
        assertFalse(cursor.endReached);
        assertEquals(40, cursor.offset);
        assertTrue(cursor.needsNextPage(40, 0, 40));
        assertEquals(80, cursor.offset);
        assertFalse(cursor.needsNextPage(0, 0, 40));
        assertTrue(cursor.endReached);
    }
}
