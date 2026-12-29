package com.radolyn.ayugram;

import android.content.SharedPreferences;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.UserConfig;

/** Preferences for optional device features. A reused slot must not inherit another user's gestures. */
public final class ExtraOptions {
    private ExtraOptions() {}

    static String key(long owner,String name) {
        return "hq_optional_"+("vpn".equals(name)?"device":Long.toString(owner))+"_"+name;
    }

    private static SharedPreferences prefs() { return MessagesController.getGlobalMainSettings(); }

    public static boolean enabled(int account,String name) {
        long owner="vpn".equals(name)?0:UserConfig.getInstance(account).getClientUserId();
        return prefs().getBoolean(key(owner,name),false);
    }

    static void toggle(int account,String name) {
        long owner=UserConfig.getInstance(account).getClientUserId();
        if (owner==0) return;
        prefs().edit().putBoolean(key(owner,name),!enabled(account,name)).apply();
    }
}
