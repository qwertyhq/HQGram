package com.radolyn.ayugram.ghost;

import java.util.HashMap;
import java.util.Map;

/** Viewer-scoped ghost mode. Saved preferences are never changed, so process death restores them. */
public final class AyuTemporaryGhost {
    private static final State process = new State();

    private AyuTemporaryGhost() {}

    public static boolean isActive(long userId) { return process.isActive(userId); }
    public static Lease acquire(long userId) { return process.acquire(userId); }

    public static final class State {
        private final Map<Long, Integer> viewers = new HashMap<>();

        public synchronized boolean isActive(long userId) {
            return userId != 0 && viewers.containsKey(userId);
        }

        public synchronized Lease acquire(long userId) {
            if (userId != 0) viewers.put(userId, viewers.getOrDefault(userId, 0) + 1);
            return new Lease(this, userId);
        }

        private synchronized void release(Lease lease) {
            if (lease.closed) return;
            lease.closed = true;
            Integer count = viewers.get(lease.userId);
            if (count == null) return;
            if (count == 1) viewers.remove(lease.userId);
            else viewers.put(lease.userId, count - 1);
        }
    }

    public static final class Lease implements AutoCloseable {
        private final State state;
        private final long userId;
        private boolean closed;

        private Lease(State state, long userId) {
            this.state = state;
            this.userId = userId;
        }

        @Override public void close() { state.release(this); }
    }
}
