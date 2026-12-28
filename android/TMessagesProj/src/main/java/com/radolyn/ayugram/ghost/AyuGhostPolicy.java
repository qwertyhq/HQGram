package com.radolyn.ayugram.ghost;

import java.util.WeakHashMap;
import java.util.HashSet;
import java.util.Set;

/** Decisions shared by the request hook and its JVM tests. */
public final class AyuGhostPolicy {
    public enum Kind { READ, STORY, TYPING, ONLINE, VIEWS, OTHER }
    public enum Action { PASS, BLOCK, OFFLINE, NO_INCREMENT }

    private AyuGhostPolicy() {}

    public static Action decide(Kind kind, boolean hideRead, boolean hideStories,
                                boolean hideOnline, boolean hideTyping) {
        switch (kind) {
            case READ: return hideRead ? Action.BLOCK : Action.PASS;
            case STORY: return hideStories ? Action.BLOCK : Action.PASS;
            case TYPING: return hideTyping ? Action.BLOCK : Action.PASS;
            case ONLINE: return hideOnline ? Action.OFFLINE : Action.PASS;
            case VIEWS: return hideRead ? Action.NO_INCREMENT : Action.PASS;
            default: return Action.PASS;
        }
    }

    public static int scheduleDate(boolean enabled, boolean encrypted, int requested, int now) {
        return enabled && !encrypted && requested == 0 ? now + 12 : requested;
    }

    /** A timed event keeps its privacy decision until its collector releases it. */
    public static final class ReadCapture {
        private final WeakHashMap<Object, Set<Integer>> suppressed = new WeakHashMap<>();

        public synchronized boolean shouldBlock(int account, Object event, boolean hidden, boolean explicitAction) {
            if (explicitAction) return false;
            Set<Integer> accounts = suppressed.get(event);
            if (hidden) {
                if (accounts == null) suppressed.put(event, accounts = new HashSet<>());
                accounts.add(account);
            }
            return hidden || accounts != null && accounts.contains(account);
        }
    }
}
