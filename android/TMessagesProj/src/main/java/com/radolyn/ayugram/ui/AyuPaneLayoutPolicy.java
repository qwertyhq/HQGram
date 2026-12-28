package com.radolyn.ayugram.ui;

/** Keeps expensive message layouts stable during a drag and refreshes them on commit. */
public final class AyuPaneLayoutPolicy {
    private AyuPaneLayoutPolicy() {}

    public static boolean rebuild(int previousWidth, int width, int tolerance,
                                  long previousGeneration, long generation, boolean dragging) {
        return !dragging && (previousGeneration != generation || Math.abs(previousWidth - width) > tolerance);
    }

    public static int contentWidth(int width, int previousWidth, boolean dragging) {
        return dragging && previousWidth > 0 ? previousWidth : width;
    }
}
