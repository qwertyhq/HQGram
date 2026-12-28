package com.radolyn.ayugram.ui;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;

import androidx.annotation.NonNull;

import org.telegram.messenger.AndroidUtilities;

/** Keeps the existing chat-list logo dimensions through story expansion. */
public final class AyuChatListBrandDrawable extends Drawable {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final String title;

    public AyuChatListBrandDrawable(String title) {
        this.title = title;
        paint.setTypeface(AndroidUtilities.bold());
        paint.setTextSize(AndroidUtilities.dp(20));
        paint.setColor(0xffffffff);
    }

    @Override
    public void draw(@NonNull Canvas canvas) {
        float width = paint.measureText(title);
        float scale = Math.min(1f, getBounds().width() / Math.max(1f, width));
        int save = canvas.save();
        canvas.translate(getBounds().left, getBounds().centerY());
        canvas.scale(scale, scale);
        canvas.drawText(title, 0, -(paint.ascent() + paint.descent()) / 2f, paint);
        canvas.restoreToCount(save);
    }

    @Override public int getIntrinsicWidth() { return AndroidUtilities.dp(90); }
    @Override public int getIntrinsicHeight() { return AndroidUtilities.dp(22); }
    @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
