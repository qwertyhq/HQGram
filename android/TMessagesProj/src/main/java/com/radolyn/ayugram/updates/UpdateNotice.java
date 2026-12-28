package com.radolyn.ayugram.updates;

import android.app.*;
import android.content.*;
import android.os.Build;
import android.os.SystemClock;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import com.radolyn.ayugram.notifications.AyuNotificationIcons;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.R;
import org.telegram.ui.LaunchActivity;
import static org.telegram.messenger.LocaleController.getString;

final class UpdateNotice {
    static final String ACTION = "com.hqgram.messenger.OPEN_UPDATE";
    private static final String CHANNEL = "hqgram_updates";
    private static final int ID = 747009;
    private static long last;
    private static final Runnable publish = UpdateNotice::publish;

    static void cancel() {
        AndroidUtilities.cancelRunOnUIThread(publish);
        try { NotificationManagerCompat.from(ApplicationLoader.applicationContext).cancel(ID); }
        catch (SecurityException denied) { /* Notifications are optional. */ }
    }

    static void changed() {
        AndroidUtilities.cancelRunOnUIThread(publish);
        UpdateState s = HqUpdates.state;
        if (s == UpdateState.NONE || s == UpdateState.AVAILABLE) { cancel(); return; }
        AndroidUtilities.runOnUIThread(publish,Math.max(0,last+1000-SystemClock.elapsedRealtime()));
    }

    private static void publish() {
        Context context = ApplicationLoader.applicationContext;
        NotificationManagerCompat manager = NotificationManagerCompat.from(context);
        if (!manager.areNotificationsEnabled()) return;
        UpdateState s = HqUpdates.state;
        if (s == UpdateState.NONE || s == UpdateState.AVAILABLE) return;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(CHANNEL,getString(R.string.HqUpdateChannel),NotificationManager.IMPORTANCE_LOW);
            channel.setSound(null,null);
            channel.enableVibration(false);
            channel.setShowBadge(false);
            manager.createNotificationChannel(channel);
        }
        Intent intent = new Intent(context,LaunchActivity.class).setAction(ACTION)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        NotificationCompat.Builder note = new NotificationCompat.Builder(context,CHANNEL)
            .setSmallIcon(AyuNotificationIcons.smallIcon()).setSilent(true).setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(context,ID,intent,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT))
            .setOngoing(s.busy()).setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentTitle(getString(s == UpdateState.READY ? R.string.HqUpdateReady :
                    s == UpdateState.FAILED ? R.string.HqUpdateInterrupted : R.string.HqUpdateChannel))
            .setContentText(s == UpdateState.READY ? getString(R.string.HqUpdateTap) :
                    s == UpdateState.FAILED ? getString(HqUpdates.failure) : HqUpdates.label());
        if (s.busy()) note.setProgress(100,HqUpdates.percent,s == UpdateState.VERIFYING);
        try {
            manager.notify(ID,note.build());
            last = SystemClock.elapsedRealtime();
        } catch (SecurityException denied) {
            // Notification permission is optional.
        }
    }
}
