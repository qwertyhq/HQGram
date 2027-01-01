/*

 This is the source code of exteraGram for Android.

 We do not and cannot prevent the use of our code,
 but be respectful and credit the original author.

 Copyright @exteraGram, 2022-2026

 Licensed under the GNU GPL v. 3 or later, with the additional terms
 in ADDITIONAL_TERMS.md at the root of the repository.

*/

package com.radolyn.ayugram.camera;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.RectF;

import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.CubicBezierInterpolator;
import org.telegram.ui.Components.blur3.drawable.BlurredBackgroundDrawable;

/**
 * The lenses of a round video on a glass pill under the circle, as in AyuGram and exteraGram: a tap takes a lens, a
 * drag opens the ruler. What is chosen here stays. Only the view and its looks, the recorder owns the zoom.
 */
@SuppressLint("ViewConstructor")
public final class RoundZoomSlider extends ZoomSliderView {
    public static final int PILL_DP = 48;
    /** The pill ends this far above the bottom of the view: the room of its shadow. */
    public static final int PILL_BOTTOM_DP = 16;
    /** The value stands over the recording arc, on the picture: the pill is 32 dp under the circle. */
    private static final float VALUE_GAP_DP = 40f;

    private final Theme.ResourcesProvider resourcesProvider;
    private BlurredBackgroundDrawable glass;
    private float glassRadius = -1f;
    private float[] stops = new float[0];
    private boolean shown;

    public RoundZoomSlider(Context context, Theme.ResourcesProvider resourcesProvider) {
        super(context);
        this.resourcesProvider = resourcesProvider;
        setVisibility(INVISIBLE);
        setAlpha(0f);
    }

    public void setGlass(BlurredBackgroundDrawable drawable) {
        glass = drawable;
        glassRadius = -1f;
        invalidate();
    }

    public void updateColors() {
        if (glass != null) glass.updateColors();
        invalidate();
    }

    @Override
    protected float getBubbleGapDp() {
        return VALUE_GAP_DP;
    }

    @Override
    protected boolean drawPillBackground(Canvas canvas, RectF pill, float radius) {
        if (glass == null) return false;
        if (glassRadius != radius) glass.setRadius(glassRadius = radius);
        glass.setBounds(Math.round(pill.left), Math.round(pill.top), Math.round(pill.right), Math.round(pill.bottom));
        glass.draw(canvas);
        return true;
    }

    /** False when there is nothing to choose from. */
    public boolean bind(Lenses lenses, boolean front, float min, float max, float zoom, OnZoomChangeListener listener) {
        unbind();
        if (!(min > 0f) || !(max > min) || Float.isInfinite(max)) return false;
        float[] optical = new float[lenses == null ? 0 : lenses.stops.length];
        for (int i = 0; i < optical.length; i++) optical[i] = lenses.stops[i].zoom;
        stops = ZoomStops.buildToggleStops(front, min, max, optical);
        if (stops.length < 2) {
            stops = new float[0];
            return false;
        }
        int marks = Theme.getColor(Theme.key_chat_messagePanelText, resourcesProvider);
        int accent = Theme.getColor(Theme.key_featuredStickers_addButton, resourcesProvider);
        setColors(Theme.getColor(Theme.key_chat_messagePanelBackground, resourcesProvider), marks, accent, accent,
                Theme.getColor(Theme.key_chats_actionIcon, resourcesProvider));
        setToggleTextColor(marks);
        setZoomConfiguration(min, max, stops, ZoomStops.buildRulerStops(min, max, stops), zoom, false);
        setExpanded(false, false);
        setOnZoomChangeListener(listener);
        return true;
    }

    public void unbind() {
        setOnZoomChangeListener(null);
        setExternalZoomGestureActive(false);
        stops = new float[0];
        setShown(false);
    }

    /** The number next to this zoom, or the zoom itself when none is near. */
    public float snapped(float zoom) {
        for (float stop : stops) {
            if (Math.abs(Math.log(stop / zoom)) < 0.05) return stop;
        }
        return zoom;
    }

    public void setShown(boolean show) {
        if (shown == show) return;
        shown = show;
        animate().cancel();
        if (show) {
            if (getVisibility() != VISIBLE) {
                setVisibility(VISIBLE);
                setScaleX(0.9f);
                setScaleY(0.9f);
            }
            animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180L).setInterpolator(CubicBezierInterpolator.DEFAULT).start();
        } else {
            animate().alpha(0f).setDuration(120L).setInterpolator(CubicBezierInterpolator.EASE_OUT_QUINT)
                    .withEndAction(() -> setVisibility(INVISIBLE)).start();
        }
    }

    public boolean isShownNow() {
        return shown;
    }

    @Override
    public boolean isEnabled() {
        return super.isEnabled() && shown;
    }
}
