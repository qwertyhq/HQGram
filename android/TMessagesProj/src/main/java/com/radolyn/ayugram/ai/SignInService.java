package com.radolyn.ayugram.ai;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.net.Uri;
import android.os.*;
import androidx.core.app.NotificationCompat;
import com.radolyn.ayugram.notifications.AyuNotificationIcons;
import org.telegram.messenger.*;
import org.telegram.messenger.support.customtabs.CustomTabsIntent;
import org.telegram.ui.LaunchActivity;
import java.util.*;
import static org.telegram.messenger.LocaleController.getString;

public final class SignInService extends Service {
    private static final int ID = 749001;
    private static final String CANCEL = "cancel";
    private static SignInService active;
    private static boolean starting;
    private Login login;
    private volatile int runId;
    private final Runnable timeout = () -> finish(R.string.HqAiTimeout);

    static boolean busy() { return starting || active != null; }

    static void start(Activity activity, boolean different) {
        if (busy()) return;
        AiSettings.cancelRequest();
        starting = true;
        try {
            Intent intent = new Intent(activity,SignInService.class).putExtra("different",different);
            if (Build.VERSION.SDK_INT >= 26) activity.startForegroundService(intent);
            else activity.startService(intent);
            AiSettings.changed(0);
        } catch (RuntimeException unavailable) {
            starting = false;
            AiSettings.changed(R.string.HqAiLoginError);
        }
    }

    static void cancel() {
        starting = false;
        if (active != null) active.finish(0);
    }

    static boolean browser(Activity activity, String url) {
        try {
            PackageManager pm = activity.getPackageManager();
            Intent generic = new Intent(Intent.ACTION_VIEW,Uri.parse("https://www.example.org/"))
                .addCategory(Intent.CATEGORY_BROWSABLE);
            ResolveInfo preferred = pm.resolveActivity(generic,PackageManager.MATCH_DEFAULT_ONLY);
            String pkg = null;
            for (ResolveInfo browser : pm.queryIntentActivities(generic,PackageManager.MATCH_DEFAULT_ONLY)) {
                if (activity.getPackageName().equals(browser.activityInfo.packageName)) continue;
                String name = browser.activityInfo.packageName;
                boolean chosen = preferred != null && name.equals(preferred.activityInfo.packageName);
                if (pkg == null || chosen) pkg = name;
                if (chosen) break;
            }
            if (pkg == null) return false;
            CustomTabsIntent tab = new CustomTabsIntent.Builder().build();
            tab.intent.setPackage(pkg);
            tab.launchUrl(activity,Uri.parse(url));
            return true;
        } catch (RuntimeException unavailable) { return false; }
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        boolean launch = intent != null && !CANCEL.equals(intent.getAction());
        if (!launch) {
            finish(0);
            return START_NOT_STICKY;
        }
        try {
            // Android stops the app when a service started this way ends without a notification,
            // so it is shown even if the sign-in has already been cancelled.
            promote();
        } catch (RuntimeException e) {
            starting = false;
            finish(R.string.HqAiLoginError);
            return START_NOT_STICKY;
        }
        if (!starting) {
            if (active == null) finish(0);
            return START_NOT_STICKY;
        }
        starting = false;
        active = this;
        AndroidUtilities.runOnUIThread(timeout,300000);
        boolean different = intent.getBooleanExtra("different",false);
        runId=startId;
        new Thread(() -> runLogin(different,startId),"HQGram sign-in").start();
        return START_NOT_STICKY;
    }

    private void promote() {
        NotificationsController.checkOtherNotificationsChannel();
        PendingIntent stop = PendingIntent.getService(this,ID,new Intent(this,SignInService.class).setAction(CANCEL),
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        startForeground(ID,new NotificationCompat.Builder(this,NotificationsController.OTHER_NOTIFICATIONS_CHANNEL)
            .setSmallIcon(AyuNotificationIcons.smallIcon()).setContentTitle(LocaleController.getString(R.string.HqAiWait))
            .setContentIntent(PendingIntent.getActivity(this,ID,new Intent(this,LaunchActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE))
            .setSilent(true).setOnlyAlertOnce(true).setOngoing(true)
            .addAction(0,LocaleController.getString(R.string.Cancel),stop).build());
    }

    private boolean connected() {
        // A browser-only VPN or an unvalidated route can still work.
        try {
            android.net.ConnectivityManager cm=(android.net.ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);
            if (cm==null) return true;
            for (android.net.Network network:cm.getAllNetworks()) {
                android.net.NetworkCapabilities caps=cm.getNetworkCapabilities(network);
                if (caps==null || caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    || caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) return true;
            }
            return false;
        } catch (RuntimeException unknown) { return true; }
    }

    // Cancel owns the listener as soon as it is bound, before the HTTP probe starts.
    private synchronized Login begin(boolean different,int startId) throws java.io.IOException {
        if (runId!=startId) return null;
        login=AiSettings.account.begin(different);
        return login;
    }

    private void runLogin(boolean different,int startId) {
        int result = R.string.HqAiLoginError;
        String why = "";
        try (Login attempt = begin(different,startId)) {
            if (attempt==null) return;
            attempt.reach(connected());
            String url = attempt.url(AiSettings.account.get("host"),!different &&
                AiSettings.account.signedIn() && !AiSettings.account.enabled());
            AndroidUtilities.runOnUIThread(() -> {
                if (active != this || runId!=startId) { attempt.close(); return; }
                if (!browser(LaunchActivity.instance,url)) finish(R.string.HqAiBrowser);
            });
            Map<String,String> callback = attempt.await(LocaleController.getString(R.string.HqAiReturn));
            AndroidUtilities.runOnUIThread(() -> {
                if (active != this || runId!=startId) return;
                try {
                    startActivity(new Intent(this,LaunchActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
                } catch (RuntimeException ignored) { }
            });
            AiSettings.account.exchange(attempt,callback);
            result = 0;
        } catch (Http.Failure e) {
            if ("declined".equals(e.code)) result = R.string.HqAiDeclined;
            if ("save".equals(e.code)) result = R.string.HqAiSave;
            if (e.status == 403) result = R.string.HqAiRegion;
            if (e.status==0 && "offline".equals(e.code)) result = R.string.VoipOfflineTitle;
            else if ("other_account".equals(e.code)) result = R.string.HqAiOtherAccount;
            else why = Http.detail(e);
        } catch (Exception e) { why = Http.detail(e); }
        int message = result;
        String code = why;
        AndroidUtilities.runOnUIThread(() -> {
            if (active == this && runId==startId) finish(message,code);
        });
    }

    private void finish(int message) { finish(message,""); }
    private void finish(int message,String why) {
        AndroidUtilities.cancelRunOnUIThread(timeout);
        synchronized (this) {
            runId=0;
            if (login != null) login.close();
            login=null;
        }
        if (active == this) active = null;
        stopForeground(true);
        stopSelf();
        if (message==0) ChatSession.clear();
        AiSettings.changed(message,why);
    }

    @Override public void onDestroy() {
        if (active == this) finish(R.string.HqAiLoginError);
        super.onDestroy();
    }
}
