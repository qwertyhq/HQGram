package com.radolyn.ayugram.ai;

import android.app.*;
import android.content.*;
import android.os.*;
import androidx.core.app.NotificationCompat;
import com.radolyn.ayugram.notifications.AyuNotificationIcons;
import org.telegram.messenger.*;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.ui.LaunchActivity;
import static org.telegram.messenger.LocaleController.getString;

/** Lets the assistant finish what the owner asked for when they leave the app. Lives only while there is work. UI thread. */
public final class AssistantWork extends Service {
    private static final int ID=751201;
    private static final String STOP="stop";
    /** The connection of a hidden app falls asleep after 30 seconds. */
    private static final int AWAKE=15000;
    private static boolean wanted;
    private static AssistantWork running;
    private PowerManager.WakeLock wake;
    private final Runnable awake=this::keepAwake;

    static boolean active() { return wanted; }
    private static boolean needed() { return ChatSession.anyWorking() || DigestManager.working(); }

    /** The app goes to the background: it is the last moment when Android lets such a service start. */
    public static void left() {
        if (wanted || !needed()) return;
        Context c=ApplicationLoader.applicationContext;
        wanted=true;
        try {
            Intent start=new Intent(c,AssistantWork.class);
            if (Build.VERSION.SDK_INT>=26) c.startForegroundService(start); else c.startService(start);
        } catch (RuntimeException forbidden) {
            // The work waits for the owner then, see ChatSession.round.
            wanted=false;
            FileLog.e(forbidden);
        }
    }

    public static void back() { end(); }

    static void changed() { if (wanted && !needed()) end(); }

    private static void end() {
        wanted=false;
        // A service that has not started yet ends itself in onStartCommand: Android does not forgive an unanswered start.
        if (running!=null) running.finish();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent,int flags,int startId) {
        if (intent!=null && STOP.equals(intent.getAction())) {
            ChatSession.stopAll();
            DigestManager.stopAll();
            end();
            if (running==null) stopSelf();
            return START_NOT_STICKY;
        }
        try { startForeground(ID,note()); }
        catch (RuntimeException forbidden) { wanted=false; FileLog.e(forbidden); }
        if (!wanted || !needed()) { wanted=false; finish(); return START_NOT_STICKY; }
        if (running==this) return START_NOT_STICKY;
        running=this;
        wake=getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"HQGram:Assistant");
        wake.setReferenceCounted(false);
        wake.acquire(6*3600000L);
        keepAwake();
        return START_NOT_STICKY;
    }

    private Notification note() {
        NotificationsController.checkOtherNotificationsChannel();
        PendingIntent stop=PendingIntent.getService(this,ID,new Intent(this,AssistantWork.class).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        return new NotificationCompat.Builder(this,NotificationsController.OTHER_NOTIFICATIONS_CHANNEL)
            .setSmallIcon(AyuNotificationIcons.smallIcon()).setContentTitle(getString(R.string.HqAiNoticeWork))
            .setContentIntent(PendingIntent.getActivity(this,ID,new Intent(this,LaunchActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE))
            // Most answers come sooner than the system shows this one.
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
            .setSilent(true).setOnlyAlertOnce(true).setOngoing(true).setProgress(0,0,true)
            .addAction(0,getString(R.string.HqAiStop),stop).build();
    }

    private void keepAwake() {
        if (running!=this) return;
        if (!needed()) { end(); return; }
        for (int slot:ChatSession.workingSlots()) ConnectionsManager.getInstance(slot).resumeNetworkMaybe();
        for (int slot:DigestManager.workingSlots()) ConnectionsManager.getInstance(slot).resumeNetworkMaybe();
        AndroidUtilities.runOnUIThread(awake,AWAKE);
    }

    private void finish() {
        AndroidUtilities.cancelRunOnUIThread(awake);
        if (wake!=null && wake.isHeld()) wake.release();
        wake=null;
        if (running==this) running=null;
        stopForeground(true);
        stopSelf();
    }

    /** Android gives such a service a few hours a day. */
    @Override public void onTimeout(int startId,int type) { end(); }

    @Override public void onDestroy() {
        if (running==this) { wanted=false; finish(); }
        super.onDestroy();
    }
}
