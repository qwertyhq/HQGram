package com.radolyn.ayugram.notifications;

import android.app.Notification;

import androidx.core.app.NotificationCompat;

import org.telegram.messenger.R;

/** HQGram's own status bar icon and accent color for every notification. */
public final class AyuNotificationIcons {
    private AyuNotificationIcons() {}

    public static int smallIcon() {
        return R.drawable.ayu_notification_planet;
    }

    public static int accentColor(int fallback) {
        return 0xff7774d9;
    }

    public static Notification build(NotificationCompat.Builder builder) {
        return builder.setSmallIcon(smallIcon()).setColor(accentColor(Notification.COLOR_DEFAULT)).build();
    }

    public static Notification build(Notification.Builder builder) {
        return builder.setSmallIcon(smallIcon()).setColor(accentColor(Notification.COLOR_DEFAULT)).build();
    }
}
