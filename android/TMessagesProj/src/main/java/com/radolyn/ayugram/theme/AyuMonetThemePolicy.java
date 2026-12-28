package com.radolyn.ayugram.theme;

/** Stable identities are preference keys, independent of translated display names. */
public final class AyuMonetThemePolicy {
    private AyuMonetThemePolicy() {}

    public static Boolean isDark(String name) {
        if ("Monet Light".equals(name)) return false;
        if ("Monet Dark".equals(name) || "Monet Black".equals(name)) return true;
        return null;
    }

    public static final class RefreshState {
        private long signature;

        public RefreshState(long signature) {
            this.signature = signature;
        }

        public boolean changed(int sdk, long next) {
            if (sdk < 31 || signature == next) return false;
            signature = next;
            return true;
        }
    }
}
