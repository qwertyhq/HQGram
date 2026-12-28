package com.radolyn.ayugram.ui;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.view.MotionEvent;
import android.widget.FrameLayout;
import org.telegram.messenger.AndroidUtilities;

/** Invoke on the main thread in the emulator probe. Restores the saved fraction. */
public final class AyuTabletSplitRenderTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    public static String run(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("ayu_tablet_split", Context.MODE_PRIVATE);
        String key = AyuTabletSplitPolicy.key(context.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE);
        boolean had = prefs.contains(key);
        Object previous = prefs.getAll().get(key);
        int width = AndroidUtilities.dp(933), height = AndroidUtilities.dp(704);
        FrameLayout container = new FrameLayout(context);
        AyuTabletSplit split = new AyuTabletSplit(container, new AyuTabletSplit.Callback() {
            @Override public boolean canResize() { return true; }
            @Override public void onResized() {}
        });
        try {
            prefs.edit().remove(key).commit();
            split.update(width, height, 0, 0, true);
            int standard = split.getLeftPaneWidth();
            long now = android.os.SystemClock.uptimeMillis();
            touch(split, MotionEvent.ACTION_DOWN, standard, height / 2f, now);
            touch(split, MotionEvent.ACTION_MOVE, AndroidUtilities.dp(460), height / 2f, now + 30);
            check(AyuTabletSplit.isDragging(), "drag began");
            check(AyuTabletSplit.getLayoutLeftWidth(width, 0, 0) == standard, "text layout frozen during drag");
            check(AyuTabletSplit.getLiveLeftWidth(width, 0, 0) > standard, "live boundary moved");
            touch(split, MotionEvent.ACTION_UP, AndroidUtilities.dp(460), height / 2f, now + 60);
            check(!AyuTabletSplit.isDragging() && prefs.contains(key), "release saved fraction");
            int current = split.getLeftPaneWidth();
            touch(split, MotionEvent.ACTION_DOWN, current, height / 2f, now + 500);
            touch(split, MotionEvent.ACTION_UP, current, height / 2f, now + 520);
            touch(split, MotionEvent.ACTION_DOWN, current, height / 2f, now + 620);
            touch(split, MotionEvent.ACTION_UP, current, height / 2f, now + 640);
            check(!prefs.contains(key) && split.getLeftPaneWidth() == standard, "double tap restored default");
            return "drag start, frozen text width, saved release, double-tap reset";
        } finally {
            SharedPreferences.Editor restore = prefs.edit().remove(key);
            if (had && previous instanceof Float) restore.putFloat(key, (Float) previous);
            if (had && previous instanceof String) restore.putString(key, (String) previous);
            if (had && previous instanceof Integer) restore.putInt(key, (Integer) previous);
            if (had && previous instanceof Long) restore.putLong(key, (Long) previous);
            if (had && previous instanceof Boolean) restore.putBoolean(key, (Boolean) previous);
            restore.commit();
            AyuTabletSplit.deactivate();
        }
    }

    private static void touch(AyuTabletSplit split, int action, float x, float y, long time) {
        MotionEvent event = MotionEvent.obtain(time - 10, time, action, x, y, 0);
        split.onInterceptTouchEvent(event);
        event.recycle();
    }
}
