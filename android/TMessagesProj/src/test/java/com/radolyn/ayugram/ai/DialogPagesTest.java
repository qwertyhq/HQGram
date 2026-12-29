package com.radolyn.ayugram.ai;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.radolyn.ayugram.ai.DialogPages.Step.*;

public class DialogPagesTest {
    @Test public void cacheAndArchive() {
        int count=0;
        for (int page:new int[]{100,100,100,50}) {
            assertEquals(LOAD,DialogPages.step(count,false,false,15000,0));
            assertEquals(WAIT,DialogPages.step(count,false,true,14000,0));
            count+=page;
        }
        assertEquals(350,count);
        assertEquals(DONE,DialogPages.step(count,true,false,12000,0));
    }
    @Test public void keepsPagingBeyondOldCapAndHonoursServerWait() {
        assertEquals(LOAD,DialogPages.step(3001,false,false,45000,0));
        assertEquals(LOAD,DialogPages.step(4999,false,false,1000,0));
        assertEquals(DONE,DialogPages.step(5000,true,false,0,0));
        assertEquals(PARTIAL,DialogPages.step(5001,true,false,1000,0));
    }
    @Test public void retryIncomplete() {
        assertTrue(DialogPages.retry(false,4999));
        assertFalse(DialogPages.retry(true,4999));
        assertFalse(DialogPages.retry(false,5000));
        assertFalse(DialogPages.retry(null,10));
    }
    @Test public void timeoutAndFlood() {
        assertEquals(PARTIAL,DialogPages.step(5000,false,false,5000,0));
        assertEquals(PARTIAL,DialogPages.step(100,false,true,0,0));
        assertEquals(WAIT,DialogPages.step(100,false,false,60000,11000));
        assertEquals(PARTIAL,DialogPages.step(100,false,false,10000,11000));
        assertEquals(WAIT,DialogPages.step(100,false,false,14000,10000));
        assertEquals(LOAD,DialogPages.step(100,false,false,4000,0));
    }
}
