package com.radolyn.ayugram.ghost;

import android.content.Context;
import android.content.SharedPreferences;

import com.radolyn.ayugram.AyuConfig;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.UserConfig;

/** Values describe sending/saving, never hiding. Scope follows the Telegram user. */
public final class AyuExclusions {
    public static final String READ = "read", TYPING = "typing", STORY = "story", SAVE = "save";
    public static final int DEFAULT = 0, NEVER = 1, ALWAYS = 2;

    private AyuExclusions() {}

    private static SharedPreferences prefs(int account) {
        long user = UserConfig.getInstance(account).getClientUserId();
        return ApplicationLoader.applicationContext.getSharedPreferences("ayu_exclusions_" + user, Context.MODE_PRIVATE);
    }

    public static int get(int account, long dialog, String key) {
        return dialog == 0 ? DEFAULT : prefs(account).getInt(key + "_" + dialog, DEFAULT);
    }

    public static void set(int account, long dialog, String key, int value) {
        if (dialog == 0 || value < DEFAULT || value > ALWAYS) return;
        SharedPreferences.Editor editor = prefs(account).edit();
        String name = key + "_" + dialog;
        if (value == DEFAULT) editor.remove(name);
        else editor.putInt(name, value);
        editor.apply();
    }

    public static int state(int a, long peer) {
        return stateOf(get(a, peer, READ), get(a, peer, TYPING), get(a, peer, STORY));
    }
    static int stateOf(int read, int typing, int story) {
        return read == typing && typing == story ? read : 3;
    }
    public static boolean hideStories(int account, long peer) {
        return !allowed(get(account, peer, STORY), !AyuConfig.hideStories(account));
    }
    public static void setAll(int account, java.util.List<Long> ids, int state) {
        if (state < 0 || state > 2) return;
        SharedPreferences.Editor e = prefs(account).edit();
        for (long id : ids) if (id != 0) for (String key : new String[]{READ, TYPING, STORY}) {
            if (state == DEFAULT) e.remove(key + "_" + id);
            else e.putInt(key + "_" + id, state);
        }
        e.apply();
    }
    public static java.util.Set<Long> peers(int account) {
        java.util.Set<Long> result = new java.util.TreeSet<>();
        for (String key : prefs(account).getAll().keySet()) {
            if (key.startsWith("read_") || key.startsWith("typing_") || key.startsWith("story_")) {
                try { result.add(Long.parseLong(key.substring(key.indexOf('_') + 1))); }
                catch (NumberFormatException ignored) {}
            }
        }
        return result;
    }
    public static void migrate(int account, long from, long to) {
        if (from == to || from >= 0 || to >= 0) return;
        SharedPreferences p = prefs(account);
        SharedPreferences.Editor e = p.edit();
        for (String key : new String[]{READ, TYPING, STORY, SAVE}) {
            String old = key + "_" + from, next = key + "_" + to;
            if (!p.contains(old)) continue;
            if (!p.contains(next)) e.putInt(next, p.getInt(old, DEFAULT));
            e.remove(old);
        }
        e.apply();
    }

    static boolean allowed(int rule, boolean fallback) {
        return rule == ALWAYS || rule == DEFAULT && fallback;
    }

    public static boolean hideRead(int account, long dialog) {
        return !allowed(get(account, dialog, READ), !AyuConfig.hideRead(account));
    }

    static boolean hideTyping(int account, long dialog) {
        return !allowed(get(account, dialog, TYPING), !AyuConfig.hideTyping(account));
    }

    public static boolean saveDeleted(int account, long dialog) {
        return allowed(get(account, dialog, SAVE), AyuConfig.saveDeleted(account) && com.radolyn.ayugram.messages.ArchivePolicy.allows(account, dialog));
    }

    public static boolean saveHistory(int account, long dialog) {
        return allowed(get(account, dialog, SAVE), AyuConfig.saveHistory(account) && com.radolyn.ayugram.messages.ArchivePolicy.allows(account, dialog));
    }
}
