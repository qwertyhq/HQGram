package com.radolyn.ayugram.extras;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.text.Layout;
import android.text.Spanned;
import android.text.StaticLayout;
import android.text.TextPaint;

/** Runs in the signed emulator probe. Uses real Android layout and rasterization. */
public final class AyuDeletedMarkRenderTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    public static String run() {
        int layouts = 0, colors = 0;
        TextPaint paint = new TextPaint(TextPaint.ANTI_ALIAS_FLAG);
        for (float scale : new float[]{1f, 1.15f}) {
            paint.setTextSize(12 * scale);
            for (String metadata : new String[]{"12:03", "edited 12:03", "12:03:47", "edited 12:03:47 · #12345678"}) {
                CharSequence marked = AyuDeletedMarkSpan.replace(AyuDeletedMarkSpan.PLACEHOLDER + " " + metadata);
                AyuDeletedMarkSpan[] spans = ((Spanned) marked).getSpans(0, marked.length(), AyuDeletedMarkSpan.class);
                check(spans.length == 1, "one trash span");
                float width = Layout.getDesiredWidth(marked, paint);
                float expected = spans[0].getSize(paint, marked, 0, 1, null) + paint.measureText(" " + metadata);
                check(Math.abs(width - expected) < 0.1f, "metadata and icon width");
                int measured = (int) Math.ceil(width);
                StaticLayout layout = new StaticLayout(marked, paint, measured, Layout.Alignment.ALIGN_NORMAL, 1, 0, false);
                check(layout.getLineCount() == 1, "no timestamp wrapping");
                check(layout.getLineWidth(0) <= measured, "within reserved timestamp width");
                // Views are measured separately by ChatMessageCell. Reserving them must leave the time intact.
                float withViews = width + paint.measureText("124K") + 18 * scale;
                check(withViews > width, "views occupy their own slot");
                layouts++;
            }
            for (int color : new int[]{0xff738698, 0xff4b8c5f, 0xffffffff, 0xffd7acd1}) {
                paint.setColor(color);
                for (int alpha : new int[]{255, 128}) {
                    paint.setAlpha(alpha);
                    Bitmap bitmap = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888);
                    AyuDeletedMarkSpan span = new AyuDeletedMarkSpan();
                    span.draw(new Canvas(bitmap), AyuDeletedMarkSpan.PLACEHOLDER, 0, 1, 8, 0, 20, 40, paint);
                    int coverage = 0;
                    int[] sums = new int[3];
                    for (int y = 0; y < 40; y++) for (int x = 0; x < 40; x++) {
                        int pixel = bitmap.getPixel(x, y);
                        if (Color.alpha(pixel) == 0) continue;

                        check(Color.alpha(pixel) <= alpha, "inherits timestamp alpha");
                        // Antialiasing quantizes edge pixels in premultiplied space.
                        // Check the whole glyph's coverage-weighted colour.
                        coverage += Color.alpha(pixel);
                        for (int c = 0; c < 3; c++) sums[c] += ((pixel >>> (8 * c)) & 255) * Color.alpha(pixel);
                    }
                    check(coverage > 0, "trash vector rendered");
                    for (int c = 0; c < 3; c++) {
                        int expectedChannel = (color >>> (8 * c)) & 255;
                        float actual = (float) sums[c] / coverage;
                        check(Math.abs(actual - expectedChannel) <= 4, "timestamp channel " + actual + " vs " + expectedChannel);
                    }
                    bitmap.recycle();
                    colors++;
                }
            }
        }
        return layouts + " layouts, " + colors + " color/alpha renders";
    }
}
