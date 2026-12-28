package com.radolyn.ayugram.messages;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class AyuArchiveLimitTest {
    private final AyuArchiveLimit files = new AyuArchiveLimit();
    private final Map<String, Long> owners = new HashMap<>();
    private final Set<String> pending = new HashSet<>();

    private void file(String name, long size, long... times) {
        files.publish(name, size);
        for (long time : times) owners.merge(name, time, Math::max);
    }

    private List<String> plan(long text, long limit) {
        return files.plan(text, limit, owners, pending::contains);
    }

    @Test public void oldestFirstWithNewestSharedOwnerAndHeadroom() {
        file("shared", 91, 1, 5);
        file("b", 5, 3);
        file("c", 5, 2);
        assertEquals(Arrays.asList("c", "b"), plan(0, 100));
    }

    @Test public void orphanBeforeOldestOwnerAndStableTies() {
        file("a", 5, 1); file("b", 5, 1); file("z", 10); file("d", 90, 2);
        assertEquals(Arrays.asList("z", "a"), plan(0, 100));
    }

    @Test public void protectsPendingCapturesAndSnapshots() {
        file("copy", 10); file("snapshot", 10); file("ready", 90, 5);
        pending.add("snapshot"); pending.add("copy");
        assertEquals(Collections.singletonList("ready"), plan(0, 100));
    }

    @Test public void oversizedIsRejectedBeforeAdmission() {
        file("kept", 90, 1);
        assertFalse(AyuArchiveLimit.accepts(101, 100));
        assertTrue(AyuArchiveLimit.accepts(100, 100));
        assertTrue(plan(0, 100).isEmpty());
    }

    @Test public void loweringLimitRemovesOversizedBeforeOrphansAndOlderOwners() {
        file("old", 100, 1);
        file("newest", 400, 2);
        file("orphan", 20);
        assertEquals(Collections.singletonList("newest"), plan(0, 300));
        assertEquals(400, files.freed(plan(0, 300)));
    }

    @Test public void pendingOversizedFileWaitsWithoutDisplacingSmallerFiles() {
        file("old", 100, 1);
        file("pending", 400, 2);
        pending.add("pending");
        assertTrue(plan(0, 300).isEmpty());
        pending.clear();
        assertEquals(Collections.singletonList("pending"), plan(0, 300));
    }

    @Test public void noLimitOrExactBoundary() {
        file("kept", 100, 1);
        assertTrue(AyuArchiveLimit.accepts(Long.MAX_VALUE, 0));
        assertTrue(plan(200, 0).isEmpty());
        assertTrue(plan(0, 100).isEmpty());
    }

    @Test public void overBudgetTextOnlyEvictsAttachments() {
        file("a", 1, 5); file("b", 2);
        assertEquals(Arrays.asList("b", "a"), plan(101, 100));
    }

    @Test public void independentAccountsTrackOverwriteAndRemoval() {
        AyuArchiveLimit other = new AyuArchiveLimit();
        other.publish("x", 42);
        file("x", 99); file("x", 101);
        assertEquals(101, files.bytes());
        assertEquals(101, files.freed(plan(0, 100)));
        files.remove("x"); files.remove("x");
        assertEquals(0, files.bytes());
        assertEquals(42, other.bytes());
    }
}
