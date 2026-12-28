/* AyuGram offline-after-action scheduling, GNU GPL version 3 or later. */
package com.radolyn.ayugram.ghost;

import java.util.HashMap;
import java.util.Map;

/** Accessed on the UI thread. A burst cannot postpone the first offline packet indefinitely. */
final class AyuOfflineDebouncer {
    interface Runtime {
        long userId(int account);
        boolean hideOnline(int account);
        void sendOffline(int account);
        void post(Runnable action, long delay);
        void cancel(Runnable action);
    }

    private final Runtime runtime;
    private final Map<Integer, Pending> pending = new HashMap<>();

    AyuOfflineDebouncer(Runtime runtime) {
        this.runtime = runtime;
    }

    private final class Pending implements Runnable {
        final int account;
        final long userId;

        Pending(int account, long userId) {
            this.account = account;
            this.userId = userId;
        }

        @Override public void run() {
            if (pending.get(account) != this) return;
            pending.remove(account);
            if (runtime.userId(account) == userId && runtime.hideOnline(account)) {
                runtime.sendOffline(account);
            }
        }
    }

    void completed(int account, long userId, boolean successful) {
        if (!successful || userId == 0 || runtime.userId(account) != userId || !runtime.hideOnline(account)) return;
        Pending existing = pending.get(account);
        if (existing != null && existing.userId == userId) return;
        cancel(account);
        Pending next = new Pending(account, userId);
        pending.put(account, next);
        runtime.post(next, 350L);
    }

    void cancel(int account) {
        Pending old = pending.remove(account);
        if (old != null) runtime.cancel(old);
    }
}
