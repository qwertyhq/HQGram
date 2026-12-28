package com.radolyn.ayugram.messages;

import java.util.ArrayList;
import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;

public class AyuDeletionTest {
    @Test public void localBatchIsScopedToOriginalIdsAccountAndDialog() {
        ArrayList<Integer> event = AyuDeletion.local(0, -42, Arrays.asList(3, 5));
        assertTrue(AyuDeletion.isPermitted(0, -42, 3, event));
        assertTrue(AyuDeletion.isPermitted(0, -42, 5, event));
        assertFalse(AyuDeletion.isPermitted(1, -42, 3, event));
        assertFalse(AyuDeletion.isPermitted(0, 42, 3, event));
        event.add(7);
        assertFalse(AyuDeletion.isPermitted(0, -42, 7, event));
    }

    @Test public void remoteAndTimerEventsNeverInheritPendingLocalAction() {
        ArrayList<Integer> timer = new ArrayList<>(Arrays.asList(3));
        ArrayList<Integer> action = AyuDeletion.local(0, 42, timer);
        assertFalse(AyuDeletion.isPermitted(0, 42, 3, timer));
        assertFalse(AyuDeletion.isPermitted(0, 42, 3, new ArrayList<>(action)));
        assertTrue(AyuDeletion.isPermitted(0, 42, 3, action));
    }

    @Test public void failedOrCancelledRequestHasNoPermitForLaterServerUpdate() {
        AyuDeletion.local(0, 42, Arrays.asList(3));
        assertFalse(AyuDeletion.isPermitted(0, 42, 3, Arrays.asList(3)));
        assertFalse(AyuDeletion.isPermitted(0, 42, 3, null));
    }

    @Test public void dialogClearRequiresExplicitMatchingEvent() {
        AyuDeletion event = AyuDeletion.dialog(0, -42);
        assertTrue(AyuDeletion.permitsDialog(0, -42, event));
        assertFalse(AyuDeletion.permitsDialog(1, -42, event));
        assertFalse(AyuDeletion.permitsDialog(0, 42, event));
        assertFalse(AyuDeletion.permitsDialog(0, -42, null));
        assertFalse(AyuDeletion.permitsDialog(0, -42, AyuDeletion.local(0, -42, Arrays.asList(3))));
    }

    @Test public void aggregatedCallHistoryDoesNotPermitAdjacentRemoteUpdates() {
        ArrayList<Integer> batch = AyuDeletion.append(0, null, new ArrayList<>(Arrays.asList(1)));
        batch = AyuDeletion.append(0, batch, AyuDeletion.local(0, 0, Arrays.asList(2)));
        batch = AyuDeletion.append(0, batch, new ArrayList<>(Arrays.asList(3)));
        assertEquals(Arrays.asList(1, 2, 3), batch);
        assertFalse(AyuDeletion.isPermitted(0, 0, 1, batch));
        assertTrue(AyuDeletion.isPermitted(0, 0, 2, batch));
        assertFalse(AyuDeletion.isPermitted(0, 0, 3, batch));
        assertFalse(AyuDeletion.isPermitted(0, -42, 2, batch));
    }
}
