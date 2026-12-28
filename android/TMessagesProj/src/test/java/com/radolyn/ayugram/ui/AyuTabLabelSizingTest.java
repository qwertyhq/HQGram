package com.radolyn.ayugram.ui;

import org.junit.Test;
import static org.junit.Assert.*;

public class AyuTabLabelSizingTest {
    // Deliberately include a label wider than an equal fifth of the narrow pane.
    private static final float[] RUSSIAN_WIDTHS = {51, 28, 43, 69, 53};

    @Test public void fitsFiveRussianLabelsAtBothFoldWidthsAndFontScales() {
        for (float width : new float[]{326, 475}) {
            for (float fontScale : new float[]{1, 1.15f}) {
                float[] labels = RUSSIAN_WIDTHS.clone();
                for (int i = 0; i < labels.length; i++) labels[i] *= fontScale;
                float available = Math.min(width, AyuTabLabelSizing.barDp(5) + 16) - 24;
                AyuTabLabelSizing.Layout result = fit(available, AyuTabLabelSizing.innerDp(5), labels);
                assertTrue(result.textSizeDp >= 10);
                check(result, available, labels);
                assertEquals((int) available, java.util.Arrays.stream(result.widthsPx).sum());
            }
        }
    }

    @Test public void togglingCallsRestoresOriginalFourTabWidth() {
        for (int count : new int[]{4, 5, 4}) {
            assertEquals(count == 5 ? 384 : 328, AyuTabLabelSizing.barDp(count));
            assertEquals(count == 5 ? 376 : 320, AyuTabLabelSizing.innerDp(count));
        }
    }

    @Test public void coverSharesExtraSpaceEvenlyAndRespectsLongLabels() {
        assertArrayEquals(new int[]{75, 75, 75, 75, 76}, fit(376, 376, RUSSIAN_WIDTHS).widthsPx);
        float[] wide = {30, 30, 30, 98, 30};
        AyuTabLabelSizing.Layout result = fit(376, 376, wide);
        check(result, 376, wide);
        assertEquals(376, java.util.Arrays.stream(result.widthsPx).sum());
        assertTrue(Math.abs(result.widthsPx[0] - result.widthsPx[4]) <= 1);
    }

    @Test public void reducesSpacingBeforeTextSize() {
        float[] labels = {50, 50, 50, 50, 50};
        AyuTabLabelSizing.Layout result = fit(300, 300, labels);
        assertEquals(12, result.textSizeDp, 0.001f);
        assertEquals(4, result.paddingDp, 0.001f);
        check(result, 300, labels);
    }

    @Test public void shrinksTextBeforeWidthsCanClipLabels() {
        float[] labels = {72, 72, 72, 72, 72};
        AyuTabLabelSizing.Layout result = fit(302, 302, labels);
        assertTrue(result.textSizeDp < 12);
        check(result, 302, labels);
    }

    @Test public void integerWidthsNeverExceedTheAvailablePixels() {
        float[] labels = {68.4f, 27.1f, 39.9f, 64.2f, 46.7f};
        AyuTabLabelSizing.Layout result = fit(301.6f, 320, labels);
        check(result, 301.6f, labels);
    }

    @Test public void fitsAtFoldPhysicalPixelDensityWithoutRoundingOverflow() {
        final float density = 2.625f;
        final float[] labels = RUSSIAN_WIDTHS.clone();
        AyuTabLabelSizing.Layout result = AyuTabLabelSizing.fit(792, 840, density, labels.length,
                (index, size) -> labels[index] * size / 12 * density);
        int total = 0;
        for (int i = 0; i < labels.length; i++) {
            assertTrue(result.widthsPx[i] >= labels[i] * result.textSizeDp / 12 * density);
            assertTrue(result.widthsPx[i] >= 44 * density);
            total += result.widthsPx[i];
        }
        assertTrue(total <= 792);
    }

    private static AyuTabLabelSizing.Layout fit(float available, int preferred, float[] labels) {
        return AyuTabLabelSizing.fit((int) available, preferred, 1, labels.length, (index, size) -> labels[index] * size / 12);
    }

    private static void check(AyuTabLabelSizing.Layout result, float available, float[] labels) {
        int total = 0;
        for (int i = 0; i < labels.length; i++) {
            assertTrue(result.widthsPx[i] >= labels[i] * result.textSizeDp / 12);
            assertTrue(result.widthsPx[i] >= 44);
            total += result.widthsPx[i];
        }
        assertTrue(total <= available);
    }
}
