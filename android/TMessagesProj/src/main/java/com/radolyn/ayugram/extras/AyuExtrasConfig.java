/* AyuGram local display options, GNU GPL version 3 or later. */
package com.radolyn.ayugram.extras;

import android.content.Context;
import android.content.SharedPreferences;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import static org.telegram.messenger.LocaleController.getString;

public final class AyuExtrasConfig {
    private AyuExtrasConfig() {}

    public enum Option {
        SECONDS(R.string.AyuExtraSeconds),
        MESSAGE_IDS(R.string.AyuExtraMessageIds),
        REGISTRATION(R.string.AyuExtraRegistration),
        RESTRICTED_COPY(R.string.AyuExtraRestrictedCopy),
        DELETED_MARK(R.string.AyuExtraCustomDeleted),
        EDITED_MARK(R.string.AyuExtraCustomEdited);

        public final int label;
        Option(int label) { this.label = label; }
        public boolean get(int account) { return preferences(account).getBoolean(name(), false); }
        public void toggle(int account) { preferences(account).edit().putBoolean(name(), !get(account)).apply(); }
    }

    private static SharedPreferences preferences(int account) {
        return ApplicationLoader.applicationContext.getSharedPreferences("ayu_extras_" + UserConfig.getInstance(account).getClientUserId(), Context.MODE_PRIVATE);
    }

    public static boolean restrictedCopy(int account) { return Option.RESTRICTED_COPY.get(account); }
    public static boolean deletedIcon(int account) {
        return !AyuDeletedMarkPolicy.usesText(preferences(account).contains("deleted_text"), Option.DELETED_MARK.get(account));
    }
    public static void useDeletedIcon(int account, boolean icon) {
        SharedPreferences.Editor editor = preferences(account).edit().putBoolean("DELETED_MARK", !icon);
        if (!icon && !preferences(account).contains("deleted_text")) editor.putString("deleted_text", getString(R.string.AyuDeletedMark));
        editor.apply();
    }
    public static String savedDeletedMark(int account) {
        return preferences(account).getString("deleted_text", getString(R.string.AyuDeletedMark));
    }
    public static String deletedMark(int account) { return mark(account, true); }
    public static String editedMark(int account) { return mark(account, false); }
    public static String mark(int account, boolean deleted) {
        String fallback = getString(deleted ? R.string.AyuDeletedMark : R.string.EditedMessage);
        if (!(deleted ? Option.DELETED_MARK : Option.EDITED_MARK).get(account)) return fallback;
        return preferences(account).getString(deleted ? "deleted_text" : "edited_text", fallback);
    }
    public static void setMark(int account, boolean deleted, String text) {
        preferences(account).edit().putString(deleted ? "deleted_text" : "edited_text", AyuExtrasPolicy.cleanMark(text)).apply();
    }
}
