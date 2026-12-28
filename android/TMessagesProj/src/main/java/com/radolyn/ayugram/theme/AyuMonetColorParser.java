/* Monet token conventions adapted from NagramXF, GPL-3.0. See NOTICE. */
package com.radolyn.ayugram.theme;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Platform-free parser for the palette tokens in our bundled Monet themes. */
public final class AyuMonetColorParser {
    public interface Palette {
        int color(String family, int shade);
    }

    private static final Pattern TOKEN = Pattern.compile("(a[123]|n[12])_(0|10|50|[1-9]00|1000)(?:_(\\d+))?(?:\\s*\\(a=(\\d+)\\))?");
    private static final Pattern NAMED = Pattern.compile("(monet[A-Za-z]+|mBlack|mWhite)(?:_(\\d+))?(?:\\s*\\(a=(\\d+)\\))?");

    private AyuMonetColorParser() {}

    public static Integer resolve(String input, Palette palette) {
        if (input == null || palette == null) return null;
        Matcher token = TOKEN.matcher(input.trim());
        if (token.matches()) {
            int color = palette.color(token.group(1), Integer.parseInt(token.group(2)));
            return parameters(color, token.group(3), token.group(4));
        }
        Matcher named = NAMED.matcher(input.trim());
        if (!named.matches()) return null;
        Integer color = named(named.group(1));
        return color == null ? null : parameters(color, named.group(2), named.group(3));
    }

    private static int parameters(int color, String brightness, String alpha) {
        if (brightness != null) {
            double scale = Math.max(1, Math.min(100, Integer.parseInt(brightness))) / 100.0;
            double r0 = ((color >>> 16) & 255) / 255.0;
            double g0 = ((color >>> 8) & 255) / 255.0;
            double b0 = (color & 255) / 255.0;
            double min = Math.min(r0, Math.min(g0, b0));
            double max = Math.max(r0, Math.max(g0, b0));
            double range = max - min;
            double lightness = (max + min) / 2;
            double saturation = range == 0 ? 0 : range / (1 - Math.abs(2 * lightness - 1));
            double nextLightness = lightness * scale;
            double chroma = (1 - Math.abs(2 * nextLightness - 1)) * saturation;
            double offset = nextLightness - chroma / 2;
            int r = (int) Math.round(255 * (offset + (range == 0 ? 0 : (r0 - min) / range * chroma)));
            int g = (int) Math.round(255 * (offset + (range == 0 ? 0 : (g0 - min) / range * chroma)));
            int b = (int) Math.round(255 * (offset + (range == 0 ? 0 : (b0 - min) / range * chroma)));
            color = color & 0xff000000 | r << 16 | g << 8 | b;
        }
        if (alpha != null) {
            color = color & 0x00ffffff | Math.max(0, Math.min(255, Integer.parseInt(alpha))) << 24;
        }
        return color;
    }

    private static Integer named(String token) {
        switch (token) {
            case "mBlack": return 0xff000000;
            case "mWhite": return 0xffffffff;
            case "monetRedLight": return 0xffB3261E;
            case "monetRedDark": return 0xffF2B8B5;
            case "monetRedCall": return 0xffEF5350;
            case "monetGreenCall": return 0xff4CAF50;
            case "monetAvatarRed": return 0xffFF845E;
            case "monetAvatarOrange": return 0xffFEBB5B;
            case "monetAvatarViolet": return 0xffB694F9;
            case "monetAvatarGreen": return 0xff9AD164;
            case "monetAvatarCyan": return 0xff5BCBE3;
            case "monetAvatarBlue": return 0xff5CAFFA;
            case "monetAvatarPink": return 0xffFF8AAC;
            case "monetAvatarNameRed": return 0xffCC5049;
            case "monetAvatarNameOrange": return 0xffD67722;
            case "monetAvatarNameViolet": return 0xff955CDB;
            case "monetAvatarNameGreen": return 0xff40A920;
            case "monetAvatarNameCyan": return 0xff309EBA;
            case "monetAvatarNameBlue": return 0xff368AD1;
            case "monetAvatarNamePink": return 0xffC7508B;
            case "monetAvatarNameDarkRed": return 0xffe78680;
            case "monetAvatarNameDarkOrange": return 0xffe89c65;
            case "monetAvatarNameDarkViolet": return 0xffb995e7;
            case "monetAvatarNameDarkGreen": return 0xff84c46f;
            case "monetAvatarNameDarkCyan": return 0xff79becf;
            case "monetAvatarNameDarkBlue": return 0xff80b5e3;
            case "monetAvatarNameDarkPink": return 0xffdb8fb4;
            default: return null;
        }
    }
}
