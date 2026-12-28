package com.radolyn.ayugram.ghost;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AyuGhostPolicyTest {
    @Test
    public void switchesAreIndependent() {
        assertEquals(AyuGhostPolicy.Action.BLOCK,
                AyuGhostPolicy.decide(AyuGhostPolicy.Kind.READ, true, false, false, false));
        assertEquals(AyuGhostPolicy.Action.PASS,
                AyuGhostPolicy.decide(AyuGhostPolicy.Kind.STORY, true, false, false, false));
        assertEquals(AyuGhostPolicy.Action.BLOCK,
                AyuGhostPolicy.decide(AyuGhostPolicy.Kind.STORY, false, true, false, false));
        assertEquals(AyuGhostPolicy.Action.BLOCK,
                AyuGhostPolicy.decide(AyuGhostPolicy.Kind.TYPING, false, false, false, true));
        assertEquals(AyuGhostPolicy.Action.OFFLINE,
                AyuGhostPolicy.decide(AyuGhostPolicy.Kind.ONLINE, false, false, true, false));
        assertEquals(AyuGhostPolicy.Action.NO_INCREMENT,
                AyuGhostPolicy.decide(AyuGhostPolicy.Kind.VIEWS, true, false, false, false));
    }

    @Test
    public void disabledGhostAllowsAllRequests() {
        for (AyuGhostPolicy.Kind kind : AyuGhostPolicy.Kind.values()) {
            assertEquals(AyuGhostPolicy.Action.PASS,
                    AyuGhostPolicy.decide(kind, false, false, false, false));
        }
    }

    @Test
    public void unrelatedRequestsStayUntouched() {
        assertEquals(AyuGhostPolicy.Action.PASS,
                AyuGhostPolicy.decide(AyuGhostPolicy.Kind.OTHER, true, true, true, true));
    }

    @Test
    public void schedulingPreservesExplicitDatesAndSecretChats() {
        assertEquals(1012, AyuGhostPolicy.scheduleDate(true, false, 0, 1000));
        assertEquals(0, AyuGhostPolicy.scheduleDate(false, false, 0, 1000));
        assertEquals(0, AyuGhostPolicy.scheduleDate(true, true, 0, 1000));
        assertEquals(2000, AyuGhostPolicy.scheduleDate(true, false, 2000, 1000));
        assertEquals(0x7FFFFFFE, AyuGhostPolicy.scheduleDate(true, false, 0x7FFFFFFE, 1000));
    }

    @Test
    public void readsCapturedUnderGhostStaySuppressedAfterDisablingIt() {
        AyuGhostPolicy.ReadCapture capture = new AyuGhostPolicy.ReadCapture();
        Object hiddenEvent = new Object();
        assertTrue(capture.shouldBlock(0, hiddenEvent, true, false));
        assertTrue(capture.shouldBlock(0, hiddenEvent, false, false));
        assertFalse(capture.shouldBlock(1, hiddenEvent, false, false));
        assertFalse(capture.shouldBlock(0, new Object(), false, false));
        assertFalse(capture.shouldBlock(0, new Object(), true, true));
    }
}
