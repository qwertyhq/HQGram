package com.radolyn.ayugram.extras;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ReplacementSpan;

/** Original vector drawn using the timestamp paint, including its current tint and alpha. */
public final class AyuDeletedMarkSpan extends ReplacementSpan {
    public static final String PLACEHOLDER = "\ufffc";
    private final Paint stroke = new Paint();
    private final Path path = new Path();

    public static CharSequence replace(CharSequence text) {
        if (text == null) return null;
        int index = text.toString().indexOf(PLACEHOLDER);
        if (index < 0) return text;
        SpannableStringBuilder result = new SpannableStringBuilder(text);
        result.setSpan(new AyuDeletedMarkSpan(), index, index + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return result;
    }

    @Override public int getSize(Paint paint, CharSequence text, int start, int end, Paint.FontMetricsInt metrics) {
        if (metrics != null) paint.getFontMetricsInt(metrics);
        return AyuDeletedMarkPolicy.iconWidth(paint.getTextSize());
    }

    @Override public void draw(Canvas canvas, CharSequence text, int start, int end,
                               float x, int top, int baseline, int bottom, Paint paint) {
        stroke.set(paint);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(1.7f);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        float size = paint.getTextSize();
        float width = AyuDeletedMarkPolicy.iconWidth(size);
        float center = baseline + (paint.ascent() + paint.descent()) / 2f;
        // Blend the complete glyph once. Intersecting strokes otherwise darken while fading.
        int saved;
        if (paint.getAlpha() < 255) {
            saved = canvas.saveLayerAlpha(x - 1, center - size, x + width + 1, center + size, paint.getAlpha());
            stroke.setAlpha(255);
        } else {
            saved = canvas.save();
        }
        canvas.translate(x + (width - size * 0.9f) / 2f, center - size * 0.45f);
        canvas.scale(size * 0.9f / 24f, size * 0.9f / 24f);
        path.rewind();
        path.moveTo(4, 6); path.lineTo(20, 6);
        path.moveTo(9, 6); path.lineTo(9, 3); path.lineTo(15, 3); path.lineTo(15, 6);
        path.moveTo(6, 6); path.lineTo(7, 21); path.lineTo(17, 21); path.lineTo(18, 6);
        path.moveTo(10, 10); path.lineTo(10.5f, 17);
        path.moveTo(14, 10); path.lineTo(13.5f, 17);
        canvas.drawPath(path, stroke);
        canvas.restoreToCount(saved);
    }
}
