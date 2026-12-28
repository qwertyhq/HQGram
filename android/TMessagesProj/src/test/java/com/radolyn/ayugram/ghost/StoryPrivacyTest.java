package com.radolyn.ayugram.ghost;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class StoryPrivacyTest {
    @Test public void delayedMixedBatchCannotReplayHiddenViews() {
        ArrayList<Integer> ids = new ArrayList<>(Arrays.asList(10,11,10,12));
        StoryPrivacy.filter(ids, id -> id == 10);
        assertEquals(Arrays.asList(11,12), ids);
        StoryPrivacy.filter(ids, id -> true);
        assertTrue(ids.isEmpty());
    }
}
