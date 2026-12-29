package com.radolyn.ayugram.quick;

import org.junit.Test;
import static org.junit.Assert.*;

public class QuickGestureTest {
    @Test public void tapAndStationaryHoldKeepOriginalAction() {
        assertFalse(QuickGesture.starts(499,500,40,8,true));
        assertFalse(QuickGesture.starts(500,500,7,8,true));
        assertFalse(QuickGesture.starts(800,500,40,8,false));
        assertTrue(QuickGesture.starts(500,500,8,8,true));
    }
    @Test public void cancelAndLeavingTilesNeverSelects() {
        assertEquals(-1,QuickGesture.tile(-1,20,5,56,10));
        assertEquals(-1,QuickGesture.tile(58,20,5,56,10));
        assertEquals(-1,QuickGesture.tile(10,-1,5,56,10));
        assertEquals(-1,QuickGesture.tile(10,56,5,56,10));
        assertEquals(1,QuickGesture.tile(70,20,5,56,10));
        assertEquals(-1,QuickGesture.release(true,1));
        assertEquals(-1,QuickGesture.release(false,-1));
        assertEquals(1,QuickGesture.release(false,1));
    }
    @Test public void dialogBoundariesAndAccountChangesCloseMenu() {
        assertTrue(QuickGesture.allowed(true,false,false,false,false,false,true));
        for (int i=0;i<6;i++) {
            boolean[] deny=new boolean[6];deny[i]=true;
            assertFalse(QuickGesture.allowed(true,deny[0],deny[1],deny[2],deny[3],deny[4],!deny[5]));
        }
        assertFalse(QuickGesture.allowed(false,false,false,false,false,false,true));
    }
}
