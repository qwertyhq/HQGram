package com.radolyn.ayugram.forward;

import org.junit.Test;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.Assert.*;

public class AyuForwardQueueTest {
    @Test public void onlyOneItemIsInFlightAndCompletionAdvancesInOrder() {
        ArrayList<String> started = new ArrayList<>();
        AyuForwardQueue<String> queue = new AyuForwardQueue<>(Arrays.asList("a", "b"), started::add);
        assertTrue(queue.start());
        assertEquals(Collections.singletonList("a"), started);
        assertFalse(queue.start());
        assertFalse(queue.complete("b"));
        assertTrue(queue.complete("a"));
        assertEquals(Arrays.asList("a", "b"), started);
        assertEquals(1, queue.completed());
        assertTrue(queue.complete("b"));
        assertTrue(queue.finished());
        assertEquals(2, queue.completed());
    }

    @Test public void cancelledTransferCannotAdvanceOrStartAnotherItem() {
        ArrayList<Object> started = new ArrayList<>();
        Object a = new Object();
        AyuForwardQueue<Object> queue = new AyuForwardQueue<>(Arrays.asList(a, new Object()), started::add);
        queue.start();
        assertSame(a, queue.cancel());
        assertFalse(queue.complete(a));
        assertNull(queue.cancel());
        assertEquals(1, started.size());
        assertTrue(queue.finished());
        assertTrue(queue.cancelled());
    }

    @Test public void queueOwnsItsSelectionAndIgnoresDuplicateCallbacks() {
        ArrayList<String> selection = new ArrayList<>(Arrays.asList("a", "b"));
        AyuForwardQueue<String> queue = new AyuForwardQueue<>(selection, item -> {});
        selection.clear();
        queue.start();
        assertEquals(2, queue.total());
        queue.complete("a");
        assertFalse(queue.complete("a"));
        assertEquals(1, queue.completed());
    }

    @Test public void failureStopsRemainingItemsWithoutReportingSuccess() {
        Object a = new Object();
        AyuForwardQueue<Object> queue = new AyuForwardQueue<>(Arrays.asList(a, new Object()), item -> {});
        queue.start();
        assertTrue(queue.fail(a));
        assertFalse(queue.complete(a));
        assertFalse(queue.start());
        assertTrue(queue.failed());
        assertEquals(0, queue.completed());
    }

    @Test public void emptySelectionCompletesWithoutInvokingSender() {
        AyuForwardQueue<Object> queue = new AyuForwardQueue<>(Collections.emptyList(), item -> fail());
        assertFalse(queue.start());
        assertTrue(queue.finished());
    }
}
