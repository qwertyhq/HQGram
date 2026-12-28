/* Monet palette support adapted from NagramXF, GPL-3.0. See NOTICE. */
package com.radolyn.ayugram.theme;

import android.content.Context;
import android.os.Build;
import android.util.SparseIntArray;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.ui.ActionBar.Theme;

/** Read current system resources every time, so overlay changes never retain stale colors. */
public final class AyuMonetColors {
    private static final String[] FAMILIES = {"a1", "a2", "a3", "n1", "n2"};
    private static final int[] SHADES = {0, 10, 50, 100, 200, 300, 400, 500, 600, 700, 800, 900, 1000};

    private AyuMonetColors() {}

    public static boolean supported() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S;
    }

    public static boolean isMonetAsset(String asset) {
        return "monet_light.attheme".equals(asset) || "monet_dark.attheme".equals(asset) || "monet_black.attheme".equals(asset);
    }

    public static Integer resolve(String token) {
        if (!supported()) return null;
        Context context = ApplicationLoader.applicationContext;
        if (context == null) return null;
        return AyuMonetColorParser.resolve(token, (family, shade) -> systemColor(context, family, shade));
    }

    private static int systemColor(Context context, String family, int shade) {
        String category = family.charAt(0) == 'a' ? "accent" : "neutral";
        int resource = context.getResources().getIdentifier("system_" + category + family.charAt(1) + "_" + shade, "color", "android");
        // Android 12 defines all thirteen shades. A missing resource is an unsupported palette.
        if (resource == 0) throw new IllegalStateException("Missing system Monet color " + family + "_" + shade);
        return context.getColor(resource);
    }

    public static long paletteSignature(Context context) {
        if (!supported() || context == null) return 0;
        long hash = 0xcbf29ce484222325L;
        for (String family : FAMILIES) {
            for (int shade : SHADES) {
                hash = (hash ^ systemColor(context, family, shade)) * 0x100000001b3L;
            }
        }
        return hash;
    }

    /** These four official keys have no serialized name in Telegram 13.4.6. */
    public static void complete(SparseIntArray colors) {
        Integer gray = resolve("n2_500");
        if (gray == null) return;
        colors.put(Theme.key_avatar_backgroundGray, gray);
        colors.put(Theme.key_settings_listSelector, colors.get(Theme.key_listSelector));
        colors.put(Theme.key_starsGradient1, Theme.getDefaultColor(Theme.key_starsGradient1));
        colors.put(Theme.key_starsGradient2, Theme.getDefaultColor(Theme.key_starsGradient2));
    }
}
