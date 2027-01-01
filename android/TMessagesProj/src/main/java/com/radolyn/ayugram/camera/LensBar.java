package com.radolyn.ayugram.camera;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;

import androidx.annotation.NonNull;

import org.telegram.messenger.AndroidUtilities;

/**
 * The lenses of the attachment and story cameras: the same slider as under a round video. The controls of these screens
 * lie on the picture and are white in every theme, so it is white on a dark pill.
 */
public final class LensBar extends ZoomSliderView {
    private static final int PILL_COLOR = 0x80000000;
    private static final int SELECTED_TEXT_COLOR = 0xff1c1c1e;

    private boolean bound;

    public LensBar(Context context) {
        super(context);
        setColors(PILL_COLOR, Color.WHITE, Color.WHITE, Color.WHITE, SELECTED_TEXT_COLOR);
        setToggleTextColor(Color.WHITE);
        setVisibility(GONE);
    }

    /** Starts at the main lens. Nothing to choose from leaves no slider. */
    public void bind(Lenses lenses, boolean front, OnZoomChangeListener listener) {
        setOnZoomChangeListener(null);
        float[] stops = lenses == null ? new float[0] : ZoomStops.of(lenses, front, lenses.min, lenses.max);
        bound = stops.length >= 2;
        if (bound) {
            setZoomConfiguration(lenses.min, lenses.max, stops, ZoomStops.buildRulerStops(lenses.min, lenses.max, stops), 1f, false);
            setExpanded(false, false);
            setOnZoomChangeListener(listener);
        }
        setVisibility(bound ? VISIBLE : GONE);
    }

    /** The zoom of a pinch or of the finger on the shutter: the ruler opens to show it and never answers the camera. */
    public void follow(float zoom) {
        setZoom(zoom);
        setExpanded(true, true);
    }

    /** A window too low for the pill goes without it. */
    private boolean fits() {
        return bound && getHeight() >= AndroidUtilities.dp(PILL_DP + PILL_BOTTOM_DP);
    }

    @Override
    public boolean isEnabled() {
        return super.isEnabled() && fits();
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        if (fits()) super.onDraw(canvas);
    }
}
