package com.radolyn.ayugram.swipe;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;
import static com.radolyn.ayugram.swipe.SwipePolicy.Action.*;

public class SwipePolicyTest {
    @Test public void defaultsAndOrderSurviveMalformedSettings() {
        assertEquals(List.of(REPLY),SwipePolicy.parse(""));
        assertEquals(List.of(SAVE,REPLY,COPY),SwipePolicy.parse("SAVE,unknown,REPLY,SAVE,COPY"));
        assertEquals(List.of(REPLY),SwipePolicy.parse("missing"));
        assertEquals(List.of(DELETE,REPLY,SAVE),SwipePolicy.move(List.of(REPLY,DELETE,SAVE),DELETE,-1));
        assertEquals(List.of(REPLY,DELETE,SAVE),SwipePolicy.move(List.of(REPLY,DELETE,SAVE),REPLY,-1));
    }
    @Test public void verticalChoiceNeedsHorizontalArmingAndRelease() {
        SwipePolicy gesture=new SwipePolicy();
        gesture.start(List.of(REPLY,SAVE,DELETE),false);
        gesture.update(-20,200);
        gesture.update(-20,380);
        assertNull(gesture.release(false));
        gesture.start(List.of(REPLY,SAVE,DELETE),false);
        gesture.update(-55,200);
        gesture.update(-55,245);
        assertEquals(SAVE,gesture.selected());
        gesture.update(-55,282);
        assertEquals(DELETE,gesture.selected());
        gesture.update(-55,400);
        assertEquals(DELETE,gesture.selected());
        gesture.update(-55,360);
        assertEquals(SAVE,gesture.release(false));
        assertNull(gesture.release(false));
    }
    @Test public void cancellingOrReturningFingerDoesNotRun() {
        SwipePolicy gesture=new SwipePolicy();
        gesture.start(List.of(REPLY,DELETE),true);
        gesture.update(-60,200);gesture.update(-60,155);
        assertEquals(DELETE,gesture.selected());
        assertNull(gesture.release(true));
        gesture.start(List.of(REPLY,DELETE),false);
        gesture.update(-60,20);gesture.update(-10,90);
        assertNull(gesture.release(false));
    }
    @Test public void authorlessRequiresSelectionAndUnfrozenAccount() {
        assertTrue(SwipePolicy.authorless(true,true,false));
        assertFalse(SwipePolicy.authorless(false,true,false));
        assertFalse(SwipePolicy.authorless(true,false,false));
        assertFalse(SwipePolicy.authorless(true,true,true));
    }
    @Test public void copyRestrictionsAndProtectedChatsCannotExport() {
        assertTrue(SwipePolicy.exportable(false,false,false,false,false,false,false,false,false));
        for (int blocked=0;blocked<9;blocked++) {
            boolean[] b=new boolean[9];b[blocked]=true;
            assertFalse(SwipePolicy.exportable(b[0],b[1],b[2],b[3],b[4],b[5],b[6],b[7],b[8]));
        }
        assertEquals(List.of(REPLY),SwipePolicy.available(List.of(REPLY,DELETE,COPY),EnumSet.allOf(SwipePolicy.Action.class),false));
        assertEquals(List.of(COPY,REPLY),SwipePolicy.available(List.of(SAVE,COPY,REPLY),EnumSet.of(REPLY,COPY),true));
    }
}
