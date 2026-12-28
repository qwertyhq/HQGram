package com.radolyn.ayugram.media;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class AyuMediaReferencesTest {
    @Test public void fileSharedByTwoSnapshotsSurvivesFirstPurge() {
        assertEquals(Collections.singleton("old-thumb"), AyuMediaReferences.unreferenced(
                new HashSet<>(Arrays.asList("video", "old-thumb")),
                Arrays.asList(new HashSet<>(Arrays.asList("video", "new-thumb")))));
    }
    @Test public void fileIsRemovedWhenLastSnapshotAndItsRevisionsAreGone() {
        assertEquals(new HashSet<>(Arrays.asList("video", "thumb")), AyuMediaReferences.unreferenced(
                new HashSet<>(Arrays.asList("video", "thumb")), Collections.emptyList()));
    }
    @Test public void revisionAndOtherDialogKeepSharedMedia() {
        assertTrue(AyuMediaReferences.unreferenced(Collections.singleton("file"),
                Arrays.asList(Collections.singleton("file"), Collections.singleton("other"))).isEmpty());
    }
}
