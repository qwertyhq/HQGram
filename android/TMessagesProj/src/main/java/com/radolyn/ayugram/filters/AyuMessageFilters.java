/* HQGram account-local message filtering, GNU GPL version 3 or later. */
package com.radolyn.ayugram.filters;

import android.content.Context;
import android.content.SharedPreferences;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.R;
import org.telegram.messenger.LocaleController;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;

public final class AyuMessageFilters {
    private static final HashMap<Long, Cached> cache = new HashMap<>();
    private static final java.util.WeakHashMap<MessageObject, Match> matches = new java.util.WeakHashMap<>();
    private static final class Match {
        final int account;
        final AyuFilterSet filters;
        final String text;
        final long dialogId;
        final boolean hidden;
        Match(int account, AyuFilterSet filters, String text, long dialogId, boolean hidden) {
            this.account = account; this.filters = filters; this.text = text; this.dialogId = dialogId; this.hidden = hidden;
        }
    }
    private static final class Cached {
        final String document;
        final AyuFilterSet filters;
        Cached(String document) {
            this.document = document;
            AyuFilterSet parsed;
            try { parsed = new AyuFilterSet(AyuFilterCodec.decode(document)); }
            catch (IllegalArgumentException error) { parsed = new AyuFilterSet(Collections.emptyList()); }
            filters = parsed;
        }
    }
    private AyuMessageFilters() {}
    private static SharedPreferences preferences(int account) {
        return ApplicationLoader.applicationContext.getSharedPreferences("ayu_filters_" + UserConfig.getInstance(account).getClientUserId(), Context.MODE_PRIVATE);
    }
    public static boolean enabled(int account) { return preferences(account).getBoolean("enabled", false); }
    public static void setEnabled(int account, boolean enabled) {
        preferences(account).edit().putBoolean("enabled", enabled).apply();
        changed(account);
    }
    public static synchronized AyuFilterSet get(int account) {
        long userId = UserConfig.getInstance(account).getClientUserId();
        String document = preferences(account).getString("rules", "HQGram filters 1\n");
        Cached value = cache.get(userId);
        if (value == null || !value.document.equals(document)) {
            value = new Cached(document);
            cache.put(userId, value);
        }
        return value.filters;
    }
    public static void save(int account, List<AyuFilterRule> rules) {
        new AyuFilterSet(rules);
        preferences(account).edit().putString("rules", AyuFilterCodec.encode(rules)).apply();
        synchronized (AyuMessageFilters.class) { cache.remove(UserConfig.getInstance(account).getClientUserId()); }
        changed(account);
    }
    private static void changed(int account) {
        NotificationCenter.getInstance(account).postNotificationName(NotificationCenter.updateInterfaces, MessagesController.UPDATE_MASK_ALL);
        NotificationCenter.getInstance(account).postNotificationName(NotificationCenter.dialogsNeedReload);
    }
    public static boolean hide(int account, MessageObject message) {
        return HiddenPeers.hide(account, message) || hideText(account, message);
    }
    public static boolean hideText(int account, MessageObject message) {
        if (message == null || message.messageOwner == null || message.messageOwner instanceof org.telegram.tgnet.TLRPC.TL_messageService || !enabled(account)) return false;
        AyuFilterSet filters = get(account);
        String text = message.messageOwner.message;
        long did = message.getDialogId();
        synchronized (matches) {
            Match previous = matches.get(message);
            if (previous != null && previous.account == account && previous.filters == filters && previous.dialogId == did
                    && java.util.Objects.equals(previous.text, text)) return previous.hidden;
        }
        boolean hidden = filters.hides(did, text);
        synchronized (matches) { matches.put(message, new Match(account, filters, text, did, hidden)); }
        return hidden;
    }
    public static ArrayList<MessageObject> visible(int account, List<MessageObject> messages) {
        ArrayList<MessageObject> out = new ArrayList<>(messages.size());
        for (MessageObject message : messages) if (!hide(account, message)) out.add(message);
        return out;
    }
    public static CharSequence preview(int account, MessageObject message, CharSequence original) {
        return hide(account, message) ? LocaleController.getString(R.string.AyuFilterHidden) : original;
    }
}
