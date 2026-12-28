/* AyuGram login branding, GNU GPL version 3 or later. */
package com.radolyn.ayugram.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;

/** Local resources bypass Telegram's downloadable strings for the application brand. */
public final class AyuLoginBranding {
    private AyuLoginBranding() {}

    public static String getString(int resource) {
        return ApplicationLoader.applicationContext.getString(resource);
    }

    public static String brandedMessage(int resource) {
        String message = LocaleController.getString(resource);
        String brand = getString(R.string.AyuBrandName);
        String originalBrand = LocaleController.getString(R.string.Page1Title);
        if (!originalBrand.isEmpty() && !originalBrand.startsWith("LOC_ERR")) {
            message = message.replace(originalBrand, brand);
        }
        return message.replace("Telegram", brand);
    }

    public static Drawable createWordmark(Context context) {
        int width = AndroidUtilities.dp(115);
        int height = AndroidUtilities.dp(35) - AndroidUtilities.dp(8.666f);
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(Color.WHITE);
        paint.setTypeface(AndroidUtilities.bold());
        paint.setTextSize(AndroidUtilities.dp(26));
        String title = getString(R.string.AyuBrandName);
        float availableWidth = width - AndroidUtilities.dp(2);
        if (paint.measureText(title) > availableWidth) {
            paint.setTextSize(paint.getTextSize() * availableWidth / paint.measureText(title));
        }
        Rect bounds = new Rect();
        paint.getTextBounds(title, 0, title.length(), bounds);
        if (bounds.height() > height - 1) {
            paint.setTextSize(paint.getTextSize() * (height - 1) / bounds.height());
            paint.getTextBounds(title, 0, title.length(), bounds);
        }
        Canvas canvas = new Canvas(bitmap);
        canvas.drawText(title, (width - paint.measureText(title)) / 2f,
                (height - bounds.top - bounds.bottom) / 2f, paint);
        return new BitmapDrawable(context.getResources(), bitmap);
    }

    public static Bitmap createLogoBitmap(int size) {
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Drawable logo = ApplicationLoader.applicationContext.getResources()
                .getDrawable(R.drawable.hq_logo).mutate();
        logo.setBounds(0, 0, size, size);
        logo.draw(new Canvas(bitmap));
        return bitmap;
    }
}
