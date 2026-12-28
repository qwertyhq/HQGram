/*

 This is the source code of exteraGram for Android.

 We do not and cannot prevent the use of our code,
 but be respectful and credit the original author.

 Copyright @exteraGram, 2022-2026

 Licensed under the GNU GPL v. 3 or later, with the additional terms
 in ADDITIONAL_TERMS.md at the root of the repository.

*/

// Modified for HQGram. The upstream implementation is credited in NOTICE.
package com.radolyn.ayugram.ui;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.view.MotionEvent;
import android.view.PointerIcon;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.Theme;

import static org.telegram.messenger.AndroidUtilities.dp;

/** A narrow visual divider with a finger-sized central hit target. */
public final class AyuTabletSplit {
    public interface Callback {
        boolean canResize();
        void onResized();
    }

    private static volatile boolean resizing;
    private static volatile int layoutRightWidth;
    private static volatile boolean activeCustom;
    private static volatile boolean customAllowed;
    private static volatile long revision;
    private static float frozenFraction = Float.NaN;
    private static float liveFraction = Float.NaN;
    private static boolean dragLandscape;

    public static void deactivate() { customAllowed = activeCustom = false; }
    public static boolean isDragging() { return resizing; }
    public static long generation() { return revision; }
    public static int getCustomChatWidth() { return activeCustom ? layoutRightWidth : 0; }

    private static SharedPreferences preferences() {
        Context context = ApplicationLoader.applicationContext;
        return context == null ? null : context.getSharedPreferences("ayu_tablet_split", Context.MODE_PRIVATE);
    }

    private static float fraction(boolean landscape) {
        SharedPreferences prefs = preferences();
        if (prefs == null) return Float.NaN;
        try { return prefs.getFloat(AyuTabletSplitPolicy.key(landscape), Float.NaN); }
        catch (ClassCastException ignored) { return Float.NaN; }
    }

    private static boolean landscape() {
        Context context = ApplicationLoader.applicationContext;
        return context != null ? context.getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                : AndroidUtilities.displaySize.x > AndroidUtilities.displaySize.y;
    }

    public static int getLayoutLeftWidth(int fullWidth, int insetLeft, int insetRight) {
        boolean landscape = landscape();
        float value = !customAllowed ? Float.NaN : resizing && dragLandscape == landscape ? frozenFraction : fraction(landscape);
        return insetLeft + AyuTabletSplitPolicy.width(fullWidth - insetLeft - insetRight, AndroidUtilities.density, value);
    }

    public static int getLiveLeftWidth(int fullWidth, int insetLeft, int insetRight) {
        boolean landscape = landscape();
        float value = !customAllowed ? Float.NaN : resizing && dragLandscape == landscape ? liveFraction : fraction(landscape);
        return insetLeft + AyuTabletSplitPolicy.width(fullWidth - insetLeft - insetRight, AndroidUtilities.density, value);
    }

    private final ViewGroup container;
    private final Callback callback;
    private final HandleView handle;
    private final int touchSlop;
    private int contentWidth, fullWidth, insetLeft, insetRight, height, leftWidth;
    private boolean enabled, tracking, dragging, snapped, halfOpen, split;
    private float startX, startY;
    private int startWidth, dragWidth, standard;
    private long lastTap;
    private float lastTapX;

    public AyuTabletSplit(ViewGroup container, Callback callback) {
        this.container = container;
        this.callback = callback;
        handle = new HandleView(container.getContext());
        touchSlop = ViewConfiguration.get(container.getContext()).getScaledTouchSlop();
    }

    public View getHandleView() { return handle; }
    public int getLeftPaneWidth() { return leftWidth; }

    public void update(int width, int height, int left, int right, boolean split) {
        if (dragging && (this.fullWidth != width || this.insetLeft != left || this.insetRight != right)) finish(false);
        this.split = split;
        fullWidth = width;
        this.height = height;
        insetLeft = left;
        insetRight = right;
        contentWidth = Math.max(0, width - left - right);
        boolean orientation = landscape();
        float saved = AyuTabletSplitPolicy.effectiveFraction(split, halfOpen, fraction(orientation));
        enabled = split && !halfOpen && AyuTabletSplitPolicy.canFit(contentWidth, AndroidUtilities.density);
        customAllowed = enabled;
        if (!enabled) saved = Float.NaN;
        if (!enabled && dragging) finish(false);
        leftWidth = insetLeft + (dragging ? dragWidth : AyuTabletSplitPolicy.width(contentWidth, AndroidUtilities.density, saved));
        if (!dragging) {
            activeCustom = enabled && Float.isFinite(saved) && saved > 0 && saved <= 1;
            layoutRightWidth = width - right - leftWidth;
        }
        handle.setVisibility(enabled && callback.canResize() ? View.VISIBLE : View.GONE);
    }

    public void measureHandle() {
        handle.measure(View.MeasureSpec.makeMeasureSpec(dp(40), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(dp(96), View.MeasureSpec.EXACTLY));
    }

    public void layoutHandle() {
        int x = leftWidth - handle.getMeasuredWidth() / 2;
        int y = Math.max(0, (height - handle.getMeasuredHeight()) / 2);
        handle.layout(x, y, x + handle.getMeasuredWidth(), y + handle.getMeasuredHeight());
    }

    private boolean overHandle(float x, float y) {
        return enabled && handle.getVisibility() == View.VISIBLE && callback.canResize()
                && Math.abs(x - leftWidth) <= dp(20) && Math.abs(y - height / 2f) <= dp(48);
    }

    public boolean onInterceptTouchEvent(MotionEvent event) { return touch(event, true); }
    public boolean onTouchEvent(MotionEvent event) { return touch(event, false); }
    public PointerIcon pointerIcon(MotionEvent event) {
        return Build.VERSION.SDK_INT >= 24 && (dragging || overHandle(event.getX(), event.getY()))
                ? PointerIcon.getSystemIcon(container.getContext(), PointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW) : null;
    }

    private boolean touch(MotionEvent event, boolean intercept) {
        if (event.getPointerCount() > 1) {
            tracking = false;
            if (dragging) finish(false);
            return false;
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                tracking = overHandle(event.getX(), event.getY());
                startX = event.getX();
                startY = event.getY();
                return tracking && !intercept;
            case MotionEvent.ACTION_MOVE:
                if (!tracking) return false;
                if (!dragging) {
                    float dx = event.getX() - startX, dy = event.getY() - startY;
                    if (Math.abs(dy) > touchSlop && Math.abs(dy) >= Math.abs(dx)) { tracking = false; return false; }
                    if (Math.abs(dx) <= touchSlop) return !intercept;
                    dragging = true;
                    startWidth = leftWidth - insetLeft;
                    dragWidth = startWidth;
                    standard = AyuTabletSplitPolicy.defaultWidth(contentWidth, AndroidUtilities.density);
                    snapped = startWidth == standard;
                    dragLandscape = landscape();
                    frozenFraction = fraction(dragLandscape);
                    liveFraction = (float) startWidth / contentWidth;
                    layoutRightWidth = fullWidth - insetRight - leftWidth;
                    resizing = true;
                    ViewParent parent = container.getParent();
                    if (parent != null) parent.requestDisallowInterceptTouchEvent(true);
                }
                int next = AyuTabletSplitPolicy.clampWidth(contentWidth, AndroidUtilities.density,
                        Math.round(startWidth + event.getX() - startX));
                boolean snap = AyuTabletSplitPolicy.snap(next, standard, AndroidUtilities.density, snapped);
                if (snap && !snapped) AndroidUtilities.vibrateCursor(handle);
                snapped = snap;
                dragWidth = snap ? standard : next;
                liveFraction = (float) dragWidth / contentWidth;
                container.requestLayout();
                handle.invalidate();
                return true;
            case MotionEvent.ACTION_UP:
                if (dragging) { finish(true); tracking = false; return true; }
                if (tracking) {
                    if (event.getEventTime() - lastTap < ViewConfiguration.getDoubleTapTimeout()
                            && Math.abs(event.getX() - lastTapX) < touchSlop * 2) reset();
                    lastTap = event.getEventTime();
                    lastTapX = event.getX();
                    handle.performClick();
                }
                tracking = false;
                return false;
            case MotionEvent.ACTION_CANCEL:
                tracking = false;
                if (dragging) { finish(false); return true; }
        }
        return false;
    }

    private void reset() {
        SharedPreferences prefs = preferences();
        if (prefs != null) prefs.edit().remove(AyuTabletSplitPolicy.key(landscape())).apply();
        AndroidUtilities.vibrateCursor(handle);
        update(fullWidth, height, insetLeft, insetRight, split);
        revision++;
        container.requestLayout();
        container.post(callback::onResized);
    }

    private void finish(boolean save) {
        if (!dragging) return;
        dragging = false;
        resizing = false;
        SharedPreferences prefs = preferences();
        if (save && prefs != null) {
            SharedPreferences.Editor edit = prefs.edit();
            String key = AyuTabletSplitPolicy.key(dragLandscape);
            if (snapped) edit.remove(key); else edit.putFloat(key, (float) dragWidth / contentWidth);
            edit.apply();
        }
        update(fullWidth, height, insetLeft, insetRight, split);
        revision++;
        container.requestLayout();
        handle.invalidate();
        container.post(callback::onResized);
    }

    private final class HandleView extends View implements SensorEventListener {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private SensorManager sensors;
        HandleView(Context context) {
            super(context);
            setContentDescription(org.telegram.messenger.LocaleController.getString(R.string.AyuResizePanes));
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
            setClickable(true);
        }
        @Override public boolean performClick() { return super.performClick(); }
        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (Build.VERSION.SDK_INT >= 30) {
                sensors = (SensorManager) getContext().getSystemService(Context.SENSOR_SERVICE);
                Sensor hinge = sensors == null ? null : sensors.getDefaultSensor(Sensor.TYPE_HINGE_ANGLE);
                if (hinge != null) sensors.registerListener(this, hinge, SensorManager.SENSOR_DELAY_UI);
            }
        }
        @Override protected void onDetachedFromWindow() {
            if (sensors != null) sensors.unregisterListener(this);
            if (dragging) finish(false);
            super.onDetachedFromWindow();
        }
        @Override public void onSensorChanged(SensorEvent event) {
            boolean next = event.values[0] > 15 && event.values[0] < 165;
            if (next != halfOpen) {
                halfOpen = next;
                update(fullWidth, height, insetLeft, insetRight, split);
                revision++;
                container.requestLayout();
                container.post(callback::onResized);
            }
        }
        @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}
        @Override protected void onDraw(Canvas canvas) {
            paint.setColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayIcon));
            paint.setAlpha(dragging ? 255 : 160);
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float w = dp(dragging ? 5 : 3), h = dp(dragging ? 64 : 40);
            canvas.drawRoundRect(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2, w / 2, w / 2, paint);
        }
    }
}
