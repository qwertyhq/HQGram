package com.radolyn.ayugram.ghost;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class StoryPrivacyTest {
    @Test public void showingOneAuthorDoesNotShowTheOthers() {
        StoryPrivacy.Choice shown = new StoryPrivacy.Choice(false, 5);
        assertTrue(shown.applies(5));
        assertFalse(shown.applies(6));
        StoryPrivacy.Choice hidden = new StoryPrivacy.Choice(true, 0);
        assertTrue(hidden.applies(5));
        assertTrue(hidden.applies(6));
    }

    @Test public void delayedMixedBatchCannotReplayHiddenViews() {
        ArrayList<Integer> ids = new ArrayList<>(Arrays.asList(10,11,10,12));
        StoryPrivacy.filter(ids, id -> id == 10);
        assertEquals(Arrays.asList(11,12), ids);
        StoryPrivacy.filter(ids, id -> true);
        assertTrue(ids.isEmpty());
    }
}
