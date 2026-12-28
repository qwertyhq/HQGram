package com.radolyn.ayugram.extras;

/** Preference migration and dimensions shared by the timestamp span and tests. */
public final class AyuDeletedMarkPolicy {
    private AyuDeletedMarkPolicy() {}

    public static boolean usesText(boolean hasSavedText, boolean enabled) {
        return hasSavedText && enabled;
    }

    public static int iconWidth(float textSize) {
        return Math.max(1, (int) Math.ceil(textSize * 0.9f));
    }
}
