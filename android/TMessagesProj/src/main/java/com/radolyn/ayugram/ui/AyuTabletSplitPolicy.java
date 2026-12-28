package com.radolyn.ayugram.ui;

/** Platform-free bounds for the saved inner-display pane fraction. */
public final class AyuTabletSplitPolicy {
    private AyuTabletSplitPolicy() {}

    public static float effectiveFraction(boolean split, boolean halfOpen, float saved) {
        return split && !halfOpen ? saved : Float.NaN;
    }

    public static String key(boolean landscape) { return landscape ? "left_landscape" : "left_portrait"; }
    private static int dp(float value, float density) { return (int) Math.ceil(value * density); }

    public static int defaultWidth(int width, float density) {
        return Math.max(dp(320, density), width * 35 / 100);
    }

    public static boolean canFit(int width, float density) {
        return width >= dp(256, density) + dp(360, density);
    }

    public static int width(int width, float density, float fraction) {
        if (!Float.isFinite(fraction) || fraction <= 0 || fraction > 1 || !canFit(width, density)) {
            return defaultWidth(width, density);
        }
        return clampWidth(width, density, Math.round(width * fraction));
    }

    public static int clampWidth(int width, float density, int requested) {
        int min = dp(256, density);
        int max = Math.min((int) (width * .6f), width - dp(360, density));
        return Math.max(min, Math.min(max, requested));
    }

    public static boolean snap(int width, int standard, float density, boolean snapped) {
        return Math.abs(width - standard) < dp(snapped ? 32 : 12, density);
    }
}
