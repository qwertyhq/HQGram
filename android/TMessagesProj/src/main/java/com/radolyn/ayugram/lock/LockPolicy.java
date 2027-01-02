package com.radolyn.ayugram.lock;

import java.util.*;

final class LockPolicy {
    static final int EXIT = 0, FIVE_MINUTES = 1, BACKGROUND = 2;
    static final long GRACE = 300_000L;
    final Set<Long> protectedIds = new HashSet<>();
    private final Map<Long,Long> deadlines = new HashMap<>();
    int mode;
    boolean unreadable;

    boolean closed(long id, long now) {
        if (!unreadable && !protectedIds.contains(id)) return false;
        Long until = deadlines.get(id);
        return until == null || now >= until;
    }

    void open(long id) {
        if (unreadable || protectedIds.contains(id)) deadlines.put(id,Long.MAX_VALUE);
    }

    void leave(long id, long now) {
        if (closed(id,now)) return;
        if (mode == EXIT) deadlines.remove(id);
        else if (mode == FIVE_MINUTES && Long.valueOf(Long.MAX_VALUE).equals(deadlines.get(id))) deadlines.put(id,now + GRACE);
    }

    void lock(long id) {
        protectedIds.add(id);
        deadlines.remove(id);
    }

    void remove(long id) {
        protectedIds.remove(id);
        deadlines.remove(id);
    }

    /** A group that became a supergroup is locked under both ids, so both go, or the old one locks the new one again. */
    void remove(long id, Collection<Long> former) {
        remove(id);
        for (long old : former) remove(old);
    }

    boolean migrate(long oldId, long newId) {
        if (!protectedIds.contains(oldId) || protectedIds.contains(newId)) return false;
        lock(newId);
        return true;
    }

    /** The app was minimised: the five minutes go on, every other mode closes at once. */
    void minimise(long now) {
        if (mode != FIVE_MINUTES) background();
        else deadlines.replaceAll((id,until) -> until == Long.MAX_VALUE ? now + GRACE : until);
    }

    void background() { deadlines.clear(); }

    /** The list could not be read; after the passcode it starts anew instead of closing every chat for good. */
    void recover() {
        if (unreadable) disablePasscode();
    }

    void passcodeChanged(boolean enabled) {
        background();
        if (!enabled) disablePasscode();
    }

    void disablePasscode() {
        background();
        protectedIds.clear();
        mode = EXIT;
        unreadable = false;
    }
}
