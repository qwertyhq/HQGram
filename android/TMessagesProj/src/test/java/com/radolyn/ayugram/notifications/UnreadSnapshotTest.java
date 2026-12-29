package com.radolyn.ayugram.notifications;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class UnreadSnapshotTest {
    private static final class Push {
        final int account, id;
        final long dialog, random;
        Push(int account, long dialog, int id, long random) {
            this.account = account;
            this.dialog = dialog;
            this.id = id;
            this.random = random;
        }
    }

    private UnreadSnapshot<Push> tracker() {
        return new UnreadSnapshot<>((a, b) -> a == b || UnreadSnapshot.isSamePushMessage(
            a.account, a.dialog, a.id, a.random, b.account, b.dialog, b.id, b.random));
    }

    @Test public void pushesBeforeDuringAndAfterDatabaseRead() {
        UnreadSnapshot<Push> tracker = tracker();
        Push before = new Push(0, 10, 1, 0), during = new Push(0, 10, 2, 0), after = new Push(0, 10, 3, 0);
        tracker.track(before);
        int snapshot = tracker.queue();
        tracker.track(during);
        ArrayList<Push> visible = new ArrayList<>(List.of(during, before));
        List<Push> missing = tracker.apply(snapshot, visible);
        List<Push> merged = tracker.merge(List.of(before), missing, List.of());
        assertEquals(List.of(before, during), merged);
        tracker.track(after);
        visible = new ArrayList<>(merged);
        visible.add(after);
        assertEquals(3, visible.size());
        assertFalse(tracker.shouldApply(snapshot));
        assertEquals(List.of(), tracker.apply(snapshot, visible));
    }

    @Test public void loadedPushAndRegularMessageAreNotAddedTwice() {
        UnreadSnapshot<Push> tracker = tracker();
        int snapshot = tracker.queue();
        Push push = new Push(0, -20, 7, 0), database = new Push(0, -20, 7, 0);
        tracker.track(push);
        tracker.track(push);
        List<Push> retained = tracker.apply(snapshot, List.of(push));
        assertEquals(List.of(database), tracker.merge(List.of(database, database), retained, List.of()));
        assertEquals(List.of(), tracker.merge(List.of(database), retained, List.of(database)));
    }

    @Test public void snapshotCannotRestoreReadOrDismissedPush() {
        UnreadSnapshot<Push> tracker = tracker();
        int snapshot = tracker.queue();
        tracker.track(new Push(0, 10, 7, 0));
        assertEquals(List.of(), tracker.apply(snapshot, List.of()));
    }

    @Test public void replacementKeepsCurrentMessageObject() {
        UnreadSnapshot<Push> tracker = tracker();
        int snapshot = tracker.queue();
        Push fcm = new Push(0, 10, 7, 0), replacement = new Push(0, 10, 7, 0);
        tracker.track(fcm);
        assertEquals(List.of(replacement), tracker.apply(snapshot, List.of(replacement)));
    }

    @Test public void overlappingSnapshotsRetainPushUntilBothApplied() {
        UnreadSnapshot<Push> tracker = tracker();
        int first = tracker.queue(), second = tracker.queue();
        Push push = new Push(0, 10, 7, 0);
        tracker.track(push);
        assertEquals(List.of(push), tracker.apply(first, List.of(push)));
        assertEquals(List.of(push), tracker.apply(second, List.of(push)));
        assertFalse(tracker.shouldApply(first));
        int third = tracker.queue();
        assertEquals(List.of(), tracker.apply(third, List.of(push)));
    }

    @Test public void sameIdsInDifferentAccountsAndChatsStayDistinct() {
        UnreadSnapshot<Push> account0 = tracker(), account1 = tracker();
        int first = account0.queue(), second = account1.queue();
        Push a = new Push(0, -10, 7, 0), b = new Push(1, -10, 7, 0), c = new Push(0, -11, 7, 0);
        account0.track(a);
        account1.track(b);
        assertEquals(List.of(a), account0.apply(first, List.of(a)));
        assertEquals(List.of(b), account1.apply(second, List.of(b)));
        assertEquals(List.of(a, b, c), account0.merge(List.of(a, b, c), List.of(), List.of()));
        assertFalse(UnreadSnapshot.isSamePushMessage(0, 10, 0, 0, 0, 10, 0, 0));
        assertTrue(UnreadSnapshot.isSamePushMessage(0, 10, 0, 15, 0, 10, 0, 15));
        assertFalse(UnreadSnapshot.isSamePushMessage(0, 10, 0, 15, 0, 10, 7, 15));
    }

    @Test public void cleanupDiscardsPendingPushesAndOldSnapshots() {
        UnreadSnapshot<Push> tracker = tracker();
        int old = tracker.queue();
        Push push = new Push(0, 10, 7, 0);
        tracker.track(push);
        tracker.clear();
        assertFalse(tracker.shouldApply(old));
        int next = tracker.queue();
        assertEquals(List.of(), tracker.apply(next, List.of(push)));
    }
}
