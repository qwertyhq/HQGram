package com.radolyn.ayugram.graffiti;

import static org.junit.Assert.*;
import org.junit.Test;
import java.util.*;

public class HistoryTest {
    @Test public void redoAndBranchDiscardOldStates() {
        List<Integer> removed = new ArrayList<>();
        History<Integer> history = new History<>(removed::add);
        assertFalse(history.has(false));
        history.push(1);
        history.push(2);
        assertTrue(history.has(false));
        assertFalse(history.has(true));
        history.move(false,old -> {assertEquals(2,(int)old); return 3;});
        history.move(true,old -> {assertEquals(3,(int)old); return 2;});
        history.move(false,old -> 3);
        history.push(4);
        history.move(true,old -> {fail(); return 0;});
        history.close();
        assertEquals(Arrays.asList(2,3,2,3,4,1),removed);
    }
}