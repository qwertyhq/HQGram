package com.radolyn.ayugram;

import android.content.SharedPreferences;
import org.telegram.messenger.*;
import org.telegram.ui.LaunchActivity;
import org.telegram.ui.ActionBar.AlertDialog;
import static org.telegram.messenger.LocaleController.getString;

public final class SendConfirmation {
    public static final int VOICE = 0, ROUND = 1, STICKER = 2;
    public static final int[] LABEL = {R.string.HqVoice, R.string.HqRound, R.string.HqSticker};
    private static final int[] QUESTION = {R.string.HqSendVoice, R.string.HqSendRound, R.string.HqSendSticker};
    private static SharedPreferences prefs(int a) {
        return ApplicationLoader.applicationContext.getSharedPreferences("hq_confirm_" + UserConfig.getInstance(a).getClientUserId(), 0);
    }
    public static int recording(boolean video, boolean audio, boolean asText) {
        return video ? ROUND : audio && !asText ? VOICE : -1;
    }
    public static boolean enabled(int a, int type) { return prefs(a).getBoolean("ask" + type, false); }
    public static void toggle(int a, int type) { prefs(a).edit().putBoolean("ask" + type, !enabled(a, type)).apply(); }

    public static void ask(int a, int type, Runnable send) {
        long user = UserConfig.getInstance(a).getClientUserId();
        AndroidUtilities.runOnUIThread(() -> {
            LaunchActivity activity = LaunchActivity.instance;
            if (activity == null || activity.isFinishing() || user == 0 || UserConfig.getInstance(a).getClientUserId() != user) return;
            activity.showAlertDialog(new AlertDialog.Builder(activity)
                    .setTitle(getString(QUESTION[type]))
                    .setNegativeButton(getString(R.string.Cancel), null)
                    .setPositiveButton(getString(R.string.Send), (dialog, which) -> {
                        if (UserConfig.getInstance(a).getClientUserId() == user) send.run();
                    }));
        });
    }
}
