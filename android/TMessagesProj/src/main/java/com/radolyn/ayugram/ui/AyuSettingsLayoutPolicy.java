package com.radolyn.ayugram.ui;

/** Dimensions are relative to the owning app window and its current pane. */
public final class AyuSettingsLayoutPolicy {
    private AyuSettingsLayoutPolicy() {}

    public static int contentWidth(int paneWidth,float density) {
        return Math.max(0,Math.min(paneWidth,Math.round(560*density)));
    }

    public static int dialogWidth(int paneWidth,float density) {
        return contentWidth(Math.max(0,paneWidth-Math.round(32*density)),density);
    }

    public static int dialogLeft(int paneLeft,int paneWidth,int width,int windowWidth) {
        int centered=paneLeft+(paneWidth-width)/2;
        return Math.max(0,Math.min(centered,Math.max(0,windowWidth-width)));
    }
}
