package com.radolyn.ayugram.ui;

/** Page identities stay stable while optional tabs change their positions. */
public final class AyuMainTabsPolicy {
    public static final int CHATS = 0, NEWS = 1, CONTACTS = 2, SETTINGS = 3, CALLS = 4, PROFILE = 5;
    private static final AyuMainTabsPolicy[] VARIANTS = {new AyuMainTabsPolicy(false, false), new AyuMainTabsPolicy(false, true), new AyuMainTabsPolicy(true, false), new AyuMainTabsPolicy(true, true)};
    private final int[] order;

    public static boolean newsVisible(boolean allowed, boolean enabled) { return allowed && enabled; }

    public static AyuMainTabsPolicy of(boolean news, boolean calls) {
        return VARIANTS[(news ? 2 : 0) + (calls ? 1 : 0)];
    }

    public AyuMainTabsPolicy(boolean news, boolean calls) {
        order = calls ? new int[]{news ? NEWS : CHATS, news ? CHATS : CONTACTS, CALLS, SETTINGS, PROFILE}
                : new int[]{news ? NEWS : CHATS, news ? CHATS : CONTACTS, SETTINGS, PROFILE};
    }

    public int count() { return order.length; }
    public int[] order() { return order.clone(); }
    public int kind(int position) { return position >= 0 && position < order.length ? order[position] : -1; }
    public int position(int kind) {
        for (int i = 0; i < order.length; i++) if (order[i] == kind) return i;
        return -1;
    }
    public int[] positionsIn(AyuMainTabsPolicy next) {
        int[] positions = new int[order.length];
        for (int i = 0; i < order.length; i++) positions[i] = next.position(order[i]);
        return positions;
    }
    public int selectedPositionIn(AyuMainTabsPolicy next, int selected) {
        int position = next.position(kind(selected));
        return position < 0 ? next.position(CHATS) : position;
    }
}
