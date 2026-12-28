package com.radolyn.ayugram.ui;

/** Width allocation for the optional fifth main tab. Values are in physical pixels. */
public final class AyuTabLabelSizing {
    private static final float[] SIZES = {12, 12, 12, 11, 10, 9};
    private static final float[] PADDINGS = {16, 8, 4, 4, 4, 4};

    public interface Labels {
        float width(int index, float textSizeDp);
    }

    public static final class Layout {
        public final float textSizeDp;
        public final float paddingDp;
        public final int[] widthsPx;
        private Layout(float textSizeDp, float paddingDp, int[] widthsPx) {
            this.textSizeDp = textSizeDp;
            this.paddingDp = paddingDp;
            this.widthsPx = widthsPx;
        }
    }

    private AyuTabLabelSizing() {}

    public static int barDp(int visibleCount) { return visibleCount == 5 ? 384 : 328; }
    public static int innerDp(int visibleCount) { return barDp(visibleCount) - 8; }

    public static Layout fit(int availablePx, int preferredPx, float density, int count, Labels labels) {
        int[] widths = new int[count];
        int last = SIZES.length - 1;
        for (int pass = 0; pass <= last; pass++) {
            float size = SIZES[pass];
            int total = measure(widths, density, size, PADDINGS[pass], labels);
            if (total > availablePx && pass != last) continue;
            // Very long translations can need a smaller font. Preserve every complete label.
            while (total > availablePx && size > 1) {
                size -= 0.25f;
                total = measure(widths, density, size, PADDINGS[pass], labels);
            }
            // Divide space evenly, reserving extra width only where an equal share would clip text.
            int remaining = Math.max(total, Math.min(availablePx, preferredPx));
            measure(widths, density, size, 2, labels);
            int[] allocated = new int[count];
            int slots = count;
            while (slots > 0) {
                int widest = -1;
                for (int i = 0; i < count; i++) {
                    if (allocated[i] == 0 && widths[i] > remaining / slots && (widest < 0 || widths[i] > widths[widest])) widest = i;
                }
                if (widest < 0) break;
                remaining -= widths[widest];
                allocated[widest] = widths[widest];
                slots--;
            }
            for (int i = 0; i < count; i++) {
                if (allocated[i] != 0) continue;
                allocated[i] = remaining / slots--;
                remaining -= allocated[i];
            }
            return new Layout(size, PADDINGS[pass], allocated);
        }
        throw new AssertionError();
    }

    private static int measure(int[] widths, float density, float size, float padding, Labels labels) {
        int total = 0;
        for (int i = 0; i < widths.length; i++) {
            // The one-pixel guard covers glyph rounding and the selected extra-bold face.
            widths[i] = (int) Math.ceil(Math.max(44 * density, labels.width(i, size) + padding * 2 * density + 1));
            total += widths[i];
        }
        return total;
    }
}
