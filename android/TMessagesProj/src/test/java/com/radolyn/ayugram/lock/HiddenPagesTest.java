package com.radolyn.ayugram.lock;

import org.junit.Test;
import org.telegram.tgnet.TLRPC;
import java.util.*;
import static org.junit.Assert.*;

public class HiddenPagesTest {
    private static List<TLRPC.Message> page(int... ids) {
        List<TLRPC.Message> result = new ArrayList<>();
        for (int id : ids) {
            TLRPC.Message message = new TLRPC.TL_message();
            message.id = id;
            result.add(message);
        }
        return result;
    }

    @Test public void nextPageStartsAfterTheLastMessageEvenWhenItIsHidden() {
        HiddenPages pages = new HiddenPages();
        assertNull(pages.last());
        assertFalse(pages.next(page(9,8),1,1,true));
        assertEquals(8,pages.last().id);
        assertTrue(pages.next(page(7,6),0,2,true));
        assertEquals(6,pages.last().id);
        assertFalse(pages.next(page(),0,0,true));
        assertEquals(6,pages.last().id);
        pages.reset();
        assertNull(pages.last());
    }

    @Test public void onlyALimitedNumberOfEmptyPagesIsAskedForInARow() {
        HiddenPages pages = new HiddenPages();
        for (int scroll = 0; scroll < 3; scroll++) {
            int asked = 1;
            while (pages.next(page(1),0,1,true)) {
                assertFalse(pages.stopped());
                asked++;
                assertTrue(asked <= HiddenPages.LIMIT);
            }
            assertEquals(HiddenPages.LIMIT,asked);
            assertTrue(pages.stopped());
        }
    }

    @Test public void stopsAtTheEndAndWhenSomethingIsShown() {
        HiddenPages pages = new HiddenPages();
        assertTrue(pages.next(page(3),0,1,true));
        assertFalse(pages.next(page(2),0,1,false));
        assertFalse(pages.stopped());
        assertTrue(pages.next(page(3),0,1,true));
        assertFalse(pages.next(page(2,1),1,1,true));
        assertFalse(pages.stopped());
    }
}
