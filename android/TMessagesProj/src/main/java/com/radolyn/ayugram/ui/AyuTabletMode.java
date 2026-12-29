package com.radolyn.ayugram.ui;

/**
 * Whose configuration chooses between the phone and the tablet layout.
 * After a fold the window and the application learn about the new screen separately and in any order,
 * so a visible main window answers for itself. Platform-free.
 */
public final class AyuTabletMode {
    private volatile Boolean window;

    /** The main window is about to be visible, or its configuration has changed. */
    public void shown(boolean tablet) { window = tablet; }

    /** A hidden window is not told about folds, only the application is. */
    public void hidden() { window = null; }

    public boolean resolve(boolean application) {
        Boolean own = window;
        return own != null ? own : application;
    }
}
