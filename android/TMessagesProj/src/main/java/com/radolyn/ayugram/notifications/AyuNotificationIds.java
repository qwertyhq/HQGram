package com.radolyn.ayugram.notifications;

public final class AyuNotificationIds {
    private AyuNotificationIds() {}

    // Positive low numbers are also used by foreground services.
    public static int summary(int slot) { return 74600 + slot; }
    public static int stories(int slot) { return 74700 + slot; }
    public static boolean belongsTo(int slot, int id) {
        return id == summary(slot) || id == stories(slot) || id < 0 && ((id >>> 27) & 15) == slot;
    }
    public static int dialog(int slot, long id) {
        return Integer.MIN_VALUE | (slot << 27) | (Long.hashCode(id) & 0x07ffffff);
    }
}
