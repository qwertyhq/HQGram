package com.radolyn.ayugram.camera;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.LinearInterpolator;

import org.telegram.messenger.LocaleController;

import java.math.RoundingMode;
import java.text.NumberFormat;
import java.util.Arrays;
import java.util.Locale;

/** A zoom ruler shared by the camera previews: it slides under a fixed mark, the lenses are its numbers. */
public class LensBar extends View {
    public interface Listener {
        void onZoom(float zoom, boolean dragging);
    }

    private static final int MARK_COLOR = 0xffffcb3d;
    private static final float PRESS_DURATION_MS = 140f;

    private final Paint shadePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RadialGradient shade = new RadialGradient(0f, 0f, 1f, new int[]{0x73000000, 0x5e000000, 0x33000000, 0x0f000000, 0},
            new float[]{0f, 0.3f, 0.6f, 0.85f, 1f}, Shader.TileMode.CLAMP);
    private final Matrix shadeMatrix = new Matrix();
    private final LensBarModel model = new LensBarModel();
    private final int touchSlop;
    private ValueAnimator animator;
    private int clickIndex = -1;
    private float press;
    private long pressFrame;

    public LensBar(Context context) {
        super(context);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        shadePaint.setShader(shade);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTypeface(android.graphics.Typeface.create("sans-serif-medium", 0));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        setVisibility(GONE);
    }

    public void bind(Lenses lenses, Listener listener) {
        stopInput();
        float[] stops = lenses == null ? null : new float[lenses.stops.length];
        if (stops != null) {
            for (int i = 0; i < stops.length; i++) {
                stops[i] = lenses.stops[i].zoom;
            }
        }
        model.bind(stops, lenses == null ? 1f : lenses.min,
                lenses == null ? 1f : lenses.max, listener == null ? null : new LensBarModel.Sink() {
            @Override public void onZoom(float zoom, boolean dragging) {
                listener.onZoom(zoom, dragging);
            }

            @Override public void onBoundary() {
                try {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                } catch (RuntimeException ignored) {
                    // Some camera overlays run before the window can provide haptics.
                }
            }
        });
        setVisibility(model.stops.length >= 2 ? VISIBLE : GONE);
        setClickable(model.active());
        setFocusable(model.active());
        requestLayout();
        invalidate();
    }

    /** Updates from pinch and other controls never write back to the camera. */
    public void setZoom(float zoom, boolean animated) {
        if (!LensBarModel.finite(zoom) || Math.abs(zoom - model.zoom) < 0.0001f) {
            return;
        }
        cancelAnimation();
        if (animated && model.stops.length >= 2 && isShown()) {
            startTransition(zoom, false);
        } else {
            model.setZoom(zoom);
            invalidate();
        }
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        float density = density();
        float fontScale = getResources().getConfiguration().fontScale;
        int width = Math.round(model.desiredWidth(density, fontScale)) + getPaddingLeft() + getPaddingRight();
        int height = Math.round(model.desiredHeight(density, fontScale)) + getPaddingTop() + getPaddingBottom();
        setMeasuredDimension(resolveSize(width, widthMeasureSpec), resolveSize(height, heightMeasureSpec));
        updateLayout();
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        updateLayout();
    }

    @Override protected void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        requestLayout();
        invalidate();
    }

    private float density() {
        return Math.max(0.1f, getResources().getDisplayMetrics().density);
    }

    private boolean isRtl() {
        return LocaleController.isRTL || getLayoutDirection() == LAYOUT_DIRECTION_RTL;
    }

    private void updateLayout() {
        model.layout(Math.max(0, getMeasuredWidth() - getPaddingLeft() - getPaddingRight()),
                Math.max(0, getMeasuredHeight() - getPaddingTop() - getPaddingBottom()), density(),
                getResources().getConfiguration().fontScale, isRtl());
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (model.selected() < 0 || model.rowWidth <= 0f) {
            return;
        }
        updatePress();
        float dp = density(), scale = model.contentScale;
        int saved = canvas.save();
        canvas.translate(getPaddingLeft(), getPaddingTop());
        shadeMatrix.setScale(model.rowWidth / 2f, model.centerY);
        shadeMatrix.postTranslate(model.middle, model.centerY);
        shade.setLocalMatrix(shadeMatrix);
        shadePaint.setAlpha(Math.round(205 + 50 * press));
        canvas.drawRect(model.middle - model.rowWidth / 2f, 0f, model.middle + model.rowWidth / 2f, model.centerY * 2f, shadePaint);
        for (int i = 0; i < model.tickCount; i++) {
            float x = model.position(model.ticks[i]);
            int alpha = Math.round(170 * model.edgeAlpha(x));
            if (alpha > 0) line(canvas, x, 10f * dp * scale, 1.1f * dp, 0xffffff, alpha);
        }
        for (int i = 0; i < model.marks.length; i++) {
            float x = model.centerX(i);
            int alpha = Math.round(255 * model.edgeAlpha(x));
            if (alpha > 0) line(canvas, x, 17f * dp * scale, 1.8f * dp, 0xffffff, alpha);
        }
        line(canvas, model.middle, (24f + 2f * press) * dp * scale, 2.8f * dp, MARK_COLOR & 0xffffff, 255);
        drawLabels(canvas, dp);
        canvas.restoreToCount(saved);
    }

    /** A darker edge keeps the thin lines readable on a white wall or the sky. */
    private void line(Canvas canvas, float x, float height, float width, int color, int alpha) {
        float edge = Math.max(1f, 0.6f * density()), half = width / 2f;
        linePaint.setColor((alpha * 2 / 5) << 24);
        canvas.drawRoundRect(x - half - edge, model.lineY - height / 2f - edge, x + half + edge, model.lineY + height / 2f + edge,
                half + edge, half + edge, linePaint);
        linePaint.setColor(alpha << 24 | color);
        canvas.drawRoundRect(x - half, model.lineY - height / 2f, x + half, model.lineY + height / 2f, half, half, linePaint);
    }

    private void drawLabels(Canvas canvas, float dp) {
        Locale locale = LocaleController.getInstance().getCurrentLocale();
        textPaint.setShadowLayer(3f * dp, 0f, 0f, 0xb3000000);
        textPaint.setTextSize(model.textSize * (1.12f + 0.08f * press));
        textPaint.setColor(MARK_COLOR);
        String value = model.label(model.zoom, true, locale);
        float reserved = textPaint.measureText(value) / 2f;
        canvas.drawText(value, model.middle, baseline(), textPaint);
        textPaint.setTextSize(model.textSize);
        // Outwards from the middle on each side, so that crowded numbers give way to the nearer ones.
        for (int side = -1; side <= 1; side += 2) {
            float busy = reserved;
            for (int n = 0; n < model.marks.length; n++) {
                int i = side > 0 != model.rtl ? n : model.marks.length - 1 - n;
                float distance = (model.centerX(i) - model.middle) * side;
                if (distance <= 0f) continue;
                String label = model.label(model.marks[i], false, locale);
                float half = textPaint.measureText(label) / 2f, gap = distance - half - busy;
                float alpha = Math.min(model.edgeAlpha(model.centerX(i)), Math.max(0f, Math.min(1f, (gap - 2f * dp) / (4f * dp))));
                if (gap > 2f * dp) busy = distance + half;
                if (alpha <= 0f) continue;
                textPaint.setColor(Math.round(255 * alpha) << 24 | 0xffffff);
                canvas.drawText(label, model.centerX(i), baseline(), textPaint);
            }
        }
    }

    private float baseline() {
        return model.textY - (textPaint.ascent() + textPaint.descent()) / 2f;
    }

    private void updatePress() {
        float target = model.pressed ? 1f : 0f;
        long now = SystemClock.uptimeMillis();
        if (press != target) {
            float step = Math.min(32f, pressFrame == 0L ? 16f : now - pressFrame) / PRESS_DURATION_MS;
            press = target > press ? Math.min(target, press + step) : Math.max(target, press - step);
            pressFrame = now;
            postInvalidateOnAnimation();
        } else {
            pressFrame = 0L;
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled() || !model.active()) {
            return false;
        }
        float x = event.getX() - getPaddingLeft();
        float y = event.getY() - getPaddingTop();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (!model.down(x, y)) {
                    return false;
                }
                cancelAnimation();
                disallowParentIntercept(true);
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                model.move(x, y, touchSlop);
                if (!model.pressed) {
                    disallowParentIntercept(false);
                }
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
                clickIndex = model.up(x, y);
                disallowParentIntercept(false);
                if (clickIndex >= 0) {
                    performClick();
                }
                invalidate();
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_CANCEL:
                model.drop();
                disallowParentIntercept(false);
                invalidate();
                return true;
            default:
                return model.pressed;
        }
    }

    @Override public boolean performClick() {
        super.performClick();
        if (!isEnabled() || !model.active()) {
            return false;
        }
        float target = clickIndex >= 0 ? model.marks[clickIndex] : model.stops[(model.selected() + 1) % model.stops.length];
        clickIndex = -1;
        startTransition(target, true);
        return true;
    }

    private void startTransition(float target, boolean notify) {
        cancelAnimation();
        model.transition(target, notify);
        if (!model.animating) {
            invalidate();
            return;
        }
        final ValueAnimator next = ValueAnimator.ofFloat(0f, 1f);
        animator = next;
        next.setDuration(LensBarModel.ANIMATION_DURATION_MS);
        next.setInterpolator(new LinearInterpolator());
        next.addUpdateListener(animation -> {
            if (animator == next) {
                model.tick((float) animation.getAnimatedValue());
                invalidate();
            }
        });
        next.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                if (animator == next) {
                    animator = null;
                }
            }
        });
        next.start();
    }

    private void cancelAnimation() {
        ValueAnimator current = animator;
        animator = null;
        model.animating = false;
        if (current != null) {
            current.cancel();
        }
    }

    private void stopInput() {
        cancelAnimation();
        if (model.pressed) disallowParentIntercept(false);
        model.cancel();
        clickIndex = -1;
        invalidate();
    }

    private void disallowParentIntercept(boolean disallow) {
        if (getParent() != null) {
            getParent().requestDisallowInterceptTouchEvent(disallow);
        }
    }

    @Override protected void onDetachedFromWindow() {
        stopInput();
        super.onDetachedFromWindow();
    }

    @Override protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (model != null && visibility != VISIBLE) {
            stopInput();
        }
    }

    @Override public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        if (model != null && !enabled) {
            stopInput();
        }
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (isEnabled() && model.active() && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            int direction = keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1;
            if (isRtl()) {
                direction = -direction;
            }
            startTransition(model.stops[model.nextStop(direction)], true);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName("android.widget.SeekBar");
        info.setContentDescription(model.label(model.zoom, true, LocaleController.getInstance().getCurrentLocale()));
        info.setRangeInfo(AccessibilityNodeInfo.RangeInfo.obtain(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_FLOAT,
                model.min, model.max, model.zoom));
        if (isEnabled() && model.active()) {
            info.addAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
            info.addAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS);
            }
        }
    }

    @Override public boolean performAccessibilityAction(int action, Bundle arguments) {
        if (isEnabled() && model.active()) {
            if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD || action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
                startTransition(model.stops[model.nextStop(action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ? 1 : -1)], true);
                return true;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && action == android.R.id.accessibilityActionSetProgress && arguments != null) {
                float target = arguments.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, model.zoom);
                if (LensBarModel.finite(target)) {
                    startTransition(target, true);
                    return true;
                }
            }
        }
        return super.performAccessibilityAction(action, arguments);
    }
}

/** The gesture and layout calculations are independent of the Android runtime. */
final class LensBarModel {
    interface Sink {
        void onZoom(float zoom, boolean dragging);
        void onBoundary();
    }

    static final long ANIMATION_DURATION_MS = 200L;
    private static final float MAX_FONT_SCALE = 1.3f;
    /** Octaves around a number where the ruler sticks to it, and where it lets go again. */
    private static final float SNAP = 0.07f, RELEASE = 0.1f;

    float[] stops = new float[0];
    /** The lenses and the end of the scale. */
    float[] marks = new float[0];
    float[] ticks = new float[0];
    int tickCount;
    float min = 1f, max = 1f, zoom = 1f;
    float middle, centerY, rowWidth, octave = 1f, lineY, textY, textSize, contentScale = 1f;
    boolean pressed, dragging, animating, rtl;
    private Sink sink;
    private float density = 1f, height;
    private float downX, downY, anchorX, anchorLog, fromZoom, targetZoom;
    private boolean notifyAnimation;
    private int snapped = -1;
    private Locale labelLocale;
    private NumberFormat format;

    void bind(float[] source, float min, float max, Sink sink) {
        cancel();
        int count = 0;
        float[] valid = new float[source == null ? 0 : source.length];
        if (source != null) {
            for (float value : source) {
                if (finite(value) && value > 0f && (count == 0 || value > valid[count - 1])) {
                    valid[count++] = value;
                }
            }
        }
        stops = Arrays.copyOf(valid, count);
        this.min = finite(min) && min > 0f ? min : 1f;
        this.max = finite(max) && max >= this.min ? max : this.min;
        this.sink = sink;
        zoom = clamp(1f);
        boolean end = count > 0 && this.max > stops[count - 1] * 1.15f;
        marks = Arrays.copyOf(stops, end ? count + 1 : count);
        if (end) marks[count] = this.max;
        buildTicks();
        measureOctave();
    }

    /** About ten short lines per doubling, spread evenly so that each number falls exactly on the scale. */
    private void buildTicks() {
        tickCount = 0;
        ticks = new float[0];
        for (int i = 0; i + 1 < marks.length; i++) {
            float from = log(marks[i]), span = log(marks[i + 1]) - from;
            int parts = Math.max(1, Math.min(60, Math.round(span * 10f)));
            ticks = Arrays.copyOf(ticks, tickCount + parts - 1);
            for (int k = 1; k < parts; k++) {
                ticks[tickCount++] = (float) Math.pow(2, from + span * k / parts);
            }
        }
    }

    boolean active() { return stops.length >= 2 && sink != null; }

    float desiredWidth(float density, float fontScale) {
        return 300f * density;
    }

    float desiredHeight(float density, float fontScale) {
        return (40f + 16f * font(fontScale)) * density;
    }

    private static float font(float fontScale) {
        return Math.max(0.85f, Math.min(MAX_FONT_SCALE, fontScale));
    }

    void layout(float width, float height, float density, float fontScale, boolean rtl) {
        this.density = Math.max(0.1f, density);
        this.height = Math.max(0f, height);
        this.rtl = rtl;
        middle = width / 2f;
        centerY = this.height / 2f;
        rowWidth = Math.max(0f, Math.min(width, desiredWidth(this.density, fontScale)));
        float text = 13f * font(fontScale) * this.density, content = 24f * this.density + text * 1.2f;
        contentScale = Math.max(0f, Math.min(1f, this.height / (content + 4f * this.density)));
        textSize = text * contentScale;
        float top = centerY - content * contentScale / 2f;
        lineY = top + 10f * this.density * contentScale;
        textY = top + (24f * this.density + text * 0.6f) * contentScale;
        measureOctave();
    }

    /** In a narrow round preview the scale shrinks, so that every lens stays in reach from both ends. */
    private void measureOctave() {
        float span = stops.length < 2 ? 1f : Math.max(0.5f, log(stops[stops.length - 1]) - log(stops[0]));
        octave = Math.max(4f * density, Math.min(45f * density, (rowWidth / 2f - 22f * density) / span));
    }

    float position(float value) {
        return middle + (rtl ? -1f : 1f) * (log(value) - log(zoom)) * octave;
    }

    float centerX(int index) { return position(marks[index]); }

    float edgeAlpha(float x) {
        return Math.max(0f, Math.min(1f, (rowWidth / 2f - Math.abs(x - middle)) / Math.max(1f, rowWidth * 0.1f)));
    }

    /** The number meant by a tap: the nearest one on the tapped side, or the current one under the mark. */
    int hit(float x, float y) {
        if (!inside(x, y)) return -1;
        float near = 12f * density;
        int best = -1;
        for (int i = 0; i < marks.length; i++) {
            float mark = centerX(i);
            if (Math.abs(mark - middle) >= rowWidth / 2f) continue;
            boolean candidate = Math.abs(x - middle) <= near ? Math.abs(mark - middle) <= near
                    : Math.signum(x - middle) == Math.signum(mark - middle) || Math.abs(mark - x) <= near;
            if (candidate && (best < 0 || Math.abs(mark - x) < Math.abs(centerX(best) - x))) best = i;
        }
        return best;
    }

    private boolean inside(float x, float y) {
        return stops.length >= 2 && Math.abs(x - middle) < rowWidth / 2f && y >= 0f && y <= height;
    }

    boolean down(float x, float y) {
        pressed = active() && inside(x, y);
        dragging = false;
        downX = x;
        downY = y;
        return pressed;
    }

    void move(float x, float y, float slop) {
        if (!pressed) {
            return;
        }
        float dx = x - downX;
        float dy = y - downY;
        if (!dragging) {
            if (Math.abs(dy) > slop && Math.abs(dy) > Math.abs(dx)) {
                cancel();
                return;
            }
            if (Math.abs(dx) <= slop) {
                return;
            }
            dragging = true;
            anchorX = downX + Math.signum(dx) * slop;
            anchorLog = log(zoom);
            snapped = markAt(zoom);
        }
        // The scale follows the finger, so the zoom grows as the finger goes back.
        float raw = anchorLog - (rtl ? -1f : 1f) * (x - anchorX) / octave;
        float limited = Math.max(log(min), Math.min(log(max), raw));
        if (raw != limited) {
            // Past the end of the scale the way back starts at once.
            anchorX = x;
            anchorLog = limited;
        }
        updateZoom(snap(limited), true, true);
    }

    private float snap(float value) {
        if (snapped >= 0 && Math.abs(value - log(marks[snapped])) <= RELEASE) return marks[snapped];
        snapped = -1;
        for (int i = 0; i < marks.length; i++) {
            if (Math.abs(value - log(marks[i])) <= SNAP) {
                snapped = i;
                return marks[i];
            }
        }
        return (float) Math.pow(2, value);
    }

    private int markAt(float value) {
        for (int i = 0; i < marks.length; i++) if (Math.abs(marks[i] - value) < 0.001f) return i;
        return -1;
    }

    int up(float x, float y) {
        if (!pressed) {
            return -1;
        }
        int clicked = dragging ? -1 : hit(x, y);
        if (dragging && sink != null) {
            sink.onZoom(zoom, false);
        }
        pressed = false;
        dragging = false;
        return clicked;
    }

    void cancel() {
        pressed = false;
        dragging = false;
        animating = false;
        snapped = -1;
    }

    /** The finger is taken away: a listener that waits for the end of a drag hears of it too. */
    void drop() {
        boolean moved = dragging;
        cancel();
        if (moved && sink != null) sink.onZoom(zoom, false);
    }

    void setZoom(float value) {
        if (finite(value)) {
            zoom = clamp(value);
        }
    }

    void transition(float target, boolean notify) {
        if (!finite(target)) {
            return;
        }
        fromZoom = zoom;
        targetZoom = clamp(target);
        notifyAnimation = notify;
        animating = targetZoom != fromZoom;
        if (!animating && notify && sink != null) {
            // Even the selected lens must close a live secondary camera.
            sink.onZoom(zoom, false);
        }
    }

    void tick(float progress) {
        if (!animating) {
            return;
        }
        float fraction = Math.max(0f, Math.min(1f, progress));
        float eased = fraction * fraction * (3f - 2f * fraction);
        float value = fraction == 1f ? targetZoom : (float) (fromZoom * Math.pow(targetZoom / fromZoom, eased));
        updateZoom(value, notifyAnimation, false);
        if (fraction == 1f) {
            animating = false;
        }
    }

    private void updateZoom(float value, boolean notify, boolean dragging) {
        float previous = zoom;
        setZoom(value);
        if (!notify || sink == null) return;
        for (float mark : marks) {
            // Reaching or passing a number is felt once, leaving it is not.
            if (previous < mark && mark <= zoom || zoom <= mark && mark < previous) {
                sink.onBoundary();
                break;
            }
        }
        sink.onZoom(zoom, dragging);
    }

    int selected() {
        if (stops.length == 0) {
            return -1;
        }
        int selected = 0;
        for (int i = 1; i < stops.length; i++) {
            if (zoom >= stops[i]) {
                selected = i;
            }
        }
        return selected;
    }

    int nextStop(int direction) {
        int selected = selected();
        if (direction < 0 && zoom > stops[selected] + 0.0001f) {
            return selected;
        }
        return Math.max(0, Math.min(stops.length - 1, selected + direction));
    }

    private float clamp(float value) { return Math.max(min, Math.min(max, value)); }

    private static float log(float value) { return (float) (Math.log(value) / Math.log(2)); }

    static boolean finite(float value) { return !Float.isNaN(value) && !Float.isInfinite(value); }

    String label(float value, boolean selected, Locale locale) {
        if (locale == null) locale = Locale.getDefault();
        if (!locale.equals(labelLocale)) {
            labelLocale = locale;
            format = NumberFormat.getNumberInstance(locale);
            format.setGroupingUsed(false);
            format.setMinimumFractionDigits(0);
            format.setMaximumFractionDigits(1);
            format.setRoundingMode(RoundingMode.HALF_UP);
        }
        return format.format(value) + (selected ? "×" : "");
    }
}
