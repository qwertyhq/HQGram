package com.radolyn.ayugram;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.R;
import android.content.SharedPreferences;

public final class ProfileId {
    public static final int[] LABEL = {R.string.HqIdShow, R.string.HqIdApi, R.string.HqIdHide};
    private static SharedPreferences prefs(int a) {
        return ApplicationLoader.applicationContext.getSharedPreferences("hq_id_" + UserConfig.getInstance(a).getClientUserId(), 0);
    }
    public static int mode(int a) { return prefs(a).getInt("mode", 0); }
    public static void set(int a, int mode) { prefs(a).edit().putInt("mode", mode).apply(); }
    public static String format(long user, long chat, int mode) {
        if (mode == 2) return null;
        if (user > 0) return Long.toString(user);
        if (chat <= 0) return null;
        return Long.toString(mode == 1 ? chat : -1000000000000L - chat);
    }
}
