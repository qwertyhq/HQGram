package com.radolyn.ayugram.typing;

import static org.junit.Assert.*;
import org.junit.Test;

public class TypingTest {
    @Test public void limitsAndRestart() {
        TypingClock c = new TypingClock();
        assertTrue(c.allow(1,2,0));
        assertFalse(c.allow(1,2,4999));
        assertTrue(c.allow(1,2,5000));
        assertTrue(c.allow(2,2,5000));
        assertTrue(c.allow(1,3,5000));
        assertFalse(TypingClock.capacity(3,false));
        assertTrue(TypingClock.capacity(3,true));
    }

    @Test public void durations() {
        assertEquals(900100,TypingClock.end(100,0));
        assertEquals(3600100,TypingClock.end(100,1));
        assertEquals(Long.MAX_VALUE,TypingClock.end(100,2));
    }
}