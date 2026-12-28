package com.radolyn.ayugram;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;
import android.util.Log;

import com.google.android.gms.common.ConnectionResult;
import com.google.android.gms.common.GoogleApiAvailability;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.messaging.FirebaseMessaging;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.BuildConfig;
import org.telegram.messenger.PushListenerController;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.ConnectionsManager;

/** Optional owner-provided FCM. Never writes an automatic choice to the user's settings. */
public final class AyuPush {
    private static volatile boolean initialized;
    /** A token is known, possibly from an earlier launch. */
    private static volatile boolean registered;
    /** This launch has received its token. */
    private static volatile boolean confirmed;
    private static int retries;

    private AyuPush() {}

    public static void initialize(Context context) {
        if (BuildConfig.FCM_APP_ID.isEmpty() || !"com.hqgram.messenger".equals(context.getPackageName())) return;
        try {
            if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) != ConnectionResult.SUCCESS) return;
            FirebaseOptions options = new FirebaseOptions.Builder()
                    .setApplicationId(BuildConfig.FCM_APP_ID)
                    .setApiKey(BuildConfig.FCM_API_KEY)
                    .setProjectId(BuildConfig.FCM_PROJECT)
                    .setGcmSenderId(BuildConfig.FCM_SENDER)
                    .build();
            FirebaseApp.initializeApp(context, options);
            // Without this every cold start opened the fallback connection until the token arrived. The server keeps
            // that connection for up to 7 minutes, so a process frozen meanwhile got its pushes late.
            SharedPreferences saved = context.getSharedPreferences("userconfing", Context.MODE_PRIVATE);
            registered = !TextUtils.isEmpty(saved.getString("pushString2", ""))
                    && saved.getInt("pushType", PushListenerController.PUSH_TYPE_FIREBASE) == PushListenerController.PUSH_TYPE_FIREBASE;
            initialized = true;
        } catch (RuntimeException ignored) {
            Log.w("HQGram", "FCM unavailable at initialization");
        }
    }

    public static boolean available() { return initialized; }

    public static boolean defaultBackground() { return !registered; }

    private static SharedPreferences settings(int account) {
        return ApplicationLoader.applicationContext.getSharedPreferences(
                account == 0 ? "Notifications" : "Notifications" + account, Context.MODE_PRIVATE);
    }

    public static boolean background(int account) {
        return settings(account).getBoolean("pushConnection", defaultBackground());
    }

    public static boolean keepAlive() {
        for (int account = 0; account < UserConfig.MAX_ACCOUNT_COUNT; account++) {
            if ((account == UserConfig.selectedAccount || UserConfig.isValidAccount(account))
                    && settings(account).getBoolean("pushService", defaultBackground())) return true;
        }
        return false;
    }

    public static void requestToken() {
        if (!initialized) return;
        try {
            FirebaseMessaging.getInstance().getToken().addOnCompleteListener(task -> {
                if (task.isSuccessful() && !TextUtils.isEmpty(task.getResult())) {
                    received(task.getResult());
                } else {
                    failed(task.getException());
                }
            });
        } catch (RuntimeException failure) {
            failed(failure);
        }
    }

    private static void failed(Exception failure) {
        if (confirmed) return; // onNewToken may have already succeeded.
        // Only a fixed category, never an exception message or a registration identifier.
        String reason = failure instanceof IllegalStateException ? "init" :
                failure instanceof java.io.IOException ? "transport" :
                failure instanceof SecurityException ? "permission" : "registration";
        Log.w("HQGram", "FCM unavailable: " + reason);
        if (!registered) { // An earlier token stays valid through a transient failure.
            SharedConfig.pushStringStatus = "__FIREBASE_FAILED__";
            PushListenerController.sendRegistrationToServer(PushListenerController.PUSH_TYPE_FIREBASE, null);
        }
        if (retries < 3) AndroidUtilities.runOnUIThread(AyuPush::requestToken, 30000L << retries++);
    }

    public static void received(String token) {
        if (!initialized || TextUtils.isEmpty(token)) return;
        if (!confirmed) {
            confirmed = true;
            Log.i("HQGram", "FCM registration ready");
        }
        if (!registered) {
            registered = true;
            for (int account = 0; account < UserConfig.MAX_ACCOUNT_COUNT; account++) {
                if (!UserConfig.isValidAccount(account) && account != UserConfig.selectedAccount) continue;
                ConnectionsManager.getInstance(account).setPushConnectionEnabled(background(account));
            }
            ApplicationLoader.startPushService();
        }
        PushListenerController.sendRegistrationToServer(PushListenerController.PUSH_TYPE_FIREBASE, token);
    }
}
