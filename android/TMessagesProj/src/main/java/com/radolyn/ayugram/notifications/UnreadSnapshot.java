package com.radolyn.ayugram.notifications;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiPredicate;

/** Preserves pushes received while the storage queue is reading unread messages. */
public final class UnreadSnapshot<T> {
    private final AtomicInteger queued = new AtomicInteger();
    private final ArrayList<T> pending = new ArrayList<>();
    private final BiPredicate<T, T> same;
    private int applied;

    public UnreadSnapshot(BiPredicate<T, T> same) {
        this.same = same;
    }

    /** Called before posting the database read, from any thread. */
    public int queue() {
        return queued.incrementAndGet();
    }

    /** Other methods run on the account's notification queue. */
    public void track(T push) {
        if (queued.get() != applied && !contains(pending, push)) pending.add(push);
    }

    public boolean shouldApply(int snapshot) {
        return snapshot > applied;
    }

    /** Keep only pushes that are still visible, including replacements by a full message. */
    public List<T> apply(int snapshot, Collection<T> visible) {
        ArrayList<T> missing = new ArrayList<>();
        if (!shouldApply(snapshot)) return missing;
        for (T current : visible) {
            if (contains(pending, current) && !contains(missing, current)) missing.add(current);
        }
        applied = snapshot;
        if (applied == queued.get()) pending.clear();
        return missing;
    }

    /** The loaded regular messages already have their notification counts applied. */
    public ArrayList<T> merge(Collection<T> stored, Collection<T> missing, Collection<T> loaded) {
        ArrayList<T> pushes = new ArrayList<>();
        if (stored != null) {
            for (T push : stored) {
                if (!contains(loaded, push) && !contains(pushes, push)) pushes.add(push);
            }
        }
        for (T push : missing) {
            if (!contains(loaded, push) && !contains(pushes, push)) pushes.add(push);
        }
        return pushes;
    }

    public void clear() {
        pending.clear();
        applied = queued.get();
    }

    private boolean contains(Collection<T> items, T push) {
        for (T item : items) if (same.test(push, item)) return true;
        return false;
    }

    public static boolean isSamePushMessage(int accountA, long dialogA, int idA, long randomA,
                                            int accountB, long dialogB, int idB, long randomB) {
        return accountA == accountB && dialogA == dialogB &&
            (idA != 0 ? idA == idB : idB == 0 && randomA != 0 && randomA == randomB);
    }
}
