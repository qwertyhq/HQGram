package org.telegram.messenger;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class FilteredSearchPositionTest {
    @Test public void emptyPageKeepsLastMatchSelected() {
        assertEquals(0, MediaDataController.searchPositionAfterPage(1, 1));
        assertEquals(9, MediaDataController.searchPositionAfterPage(10, 10));
        assertEquals(0, MediaDataController.searchPositionAfterPage(0, 0));
    }

    @Test public void nextMatchAndListPaginationKeepTheirPositions() {
        assertEquals(10, MediaDataController.searchPositionAfterPage(10, 12));
        assertEquals(4, MediaDataController.searchPositionAfterPage(4, 12));
    }
}
