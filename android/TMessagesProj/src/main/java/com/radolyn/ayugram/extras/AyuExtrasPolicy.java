/* AyuGram local display options, GNU GPL version 3 or later. */
package com.radolyn.ayugram.extras;

public final class AyuExtrasPolicy {
    private AyuExtrasPolicy() {}

    public static String withMessageId(String text, int id, boolean enabled) {
        return enabled && text != null && !text.isEmpty() ? text + " · #" + id : text;
    }

    public static String prefixMark(String mark, String text) {
        return mark == null || mark.isEmpty() ? text : mark + " " + text;
    }

    public static String cleanMark(String text) {
        StringBuilder clean = new StringBuilder();
        if (text == null) return "";
        for (int i = 0; i < text.length() && clean.codePointCount(0, clean.length()) < 32;) {
            int code = text.codePointAt(i);
            i += Character.charCount(code);
            if (Character.getType(code) == Character.FORMAT) continue;
            if (Character.isISOControl(code)) code = ' ';
            clean.appendCodePoint(code);
        }
        return clean.toString().trim();
    }
}
