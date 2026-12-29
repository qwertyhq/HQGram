package com.radolyn.ayugram;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;

import java.util.concurrent.atomic.AtomicLongArray;

import com.radolyn.ayugram.ghost.AyuGhost;
import com.radolyn.ayugram.ghost.AyuTemporaryGhost;
import com.radolyn.ayugram.ghost.AyuExclusions;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;

/** Preferences follow the Telegram user, even if an account slot is reused. */
public final class AyuConfig {
    private AyuConfig() {}

    // FeedTelemetry uses uptime. Discard intervals that overlap hidden reads.
    private static final AtomicLongArray readsResumedAt = new AtomicLongArray(UserConfig.MAX_ACCOUNT_COUNT);

    public static boolean hideReadInterval(int account, long startedAt) {
        return hideRead(account) || startedAt <= readsResumedAt.get(account);
    }

    public static boolean hideReadInterval(int account, long dialogId, long startedAt) {
        return AyuExclusions.hideRead(account, dialogId) || startedAt <= readsResumedAt.get(account);
    }

    /** Same toggle path as the three visible local settings, with an explicit target value. */
    public static void setAssistantOption(int account, String option, boolean value) {
        Option target = switch (option) {
            case "DELETED" -> Option.DELETED;
            case "HISTORY" -> Option.HISTORY;
            case "HIDE_SPONSORED" -> Option.HIDE_SPONSORED;
            default -> throw new IllegalArgumentException();
        };
        if (target.get(account) != value) target.toggle(account);
    }

    enum Option {
        MASTER(R.string.AyuGhost, false),
        READ(R.string.AyuRead, true),
        STORIES(R.string.AyuStories, true),
        ONLINE(R.string.AyuOnline, true),
        TYPING(R.string.AyuTyping, true),
        ACTION(R.string.AyuAction, false),
        SCHEDULED(R.string.AyuScheduled, false),
        DELETED(R.string.AyuKeepDeleted, true),
        HISTORY(R.string.AyuKeepHistory, true),
        HIDE_SPONSORED(R.string.AyuHideSponsored, true),
        FORWARD(R.string.AyuForward, false),
        DISPLAY_GHOST(R.string.AyuDisplayGhostStatus, true),
        SUGGEST_GHOST(R.string.AyuSuggestGhostMode, false);

        final int label;
        final boolean initial;

        Option(int label, boolean initial) {
            this.label = label;
            this.initial = initial;
        }

        boolean get(int account) {
            int index = ghostIndex();
            if (index >= 0) return AyuGhostSettings.hidden(store(account), index);
            return preferences(account).getBoolean(name(), initial);
        }

        boolean toggle(int account) {
            if (this == MASTER) return AyuConfig.toggle(account);
            boolean next = !get(account);
            if (this == READ && hideRead(account)) readsResumedAt.set(account, SystemClock.uptimeMillis());
            int index = ghostIndex();
            if (index >= 0) {
                PreferenceStore store = store(account);
                AyuGhostSettings.setHidden(store, index, next);
                store.finish(false);
            } else {
                preferences(account).edit().putBoolean(name(), next).apply();
            }
            changed(account);
            return next;
        }

        int ghostIndex() { return this == READ ? 0 : this == STORIES ? 1 : this == ONLINE ? 2 : this == TYPING ? 3 : -1; }
        boolean locked(int account) { return ghostIndex() >= 0 && AyuGhostSettings.locked(store(account), ghostIndex()); }
        void toggleLock(int account) {
            int index = ghostIndex();
            if (index < 0) return;
            PreferenceStore store = store(account);
            AyuGhostSettings.setLocked(store, index, !AyuGhostSettings.locked(store, index));
            store.finish(false);
            changed(account);
        }
    }

    private static final class PreferenceStore implements AyuGhostSettings.Store {
        private final SharedPreferences preferences;
        private SharedPreferences.Editor editor;
        PreferenceStore(SharedPreferences preferences) { this.preferences = preferences; }
        public boolean get(String key, boolean fallback) { return preferences.getBoolean(key, fallback); }
        public void put(String key, boolean value) {
            if (editor == null) editor = preferences.edit();
            editor.putBoolean(key, value);
        }
        void finish(boolean synchronous) {
            if (editor == null) return;
            if (synchronous) editor.commit(); else editor.apply();
            editor = null;
        }
    }

    private static synchronized PreferenceStore store(int account) {
        PreferenceStore store = new PreferenceStore(preferences(account));
        AyuGhostSettings.migrate(store);
        // All migrated flags and the marker become visible together, before interception.
        store.finish(true);
        return store;
    }

    private static SharedPreferences preferences(int account) {
        long userId = UserConfig.getInstance(account).getClientUserId();
        return ApplicationLoader.applicationContext.getSharedPreferences("ayu_" + userId, Context.MODE_PRIVATE);
    }

    public static boolean hideSponsored(int account) { return Option.HIDE_SPONSORED.get(account); }
    public static boolean forward(int account) { return Option.FORWARD.get(account); }
    private static boolean temporary(int account) { return AyuTemporaryGhost.isActive(UserConfig.getInstance(account).getClientUserId()); }
    public static boolean enabled(int account) { return Option.MASTER.get(account) || temporary(account); }
    public static boolean toggle(int account) { boolean next = !enabled(account); setEnabled(account, next); return next; }
    public static void setEnabled(int account, boolean enabled) {
        if (hideRead(account)) readsResumedAt.set(account, SystemClock.uptimeMillis());
        writeMaster(account, enabled, false);
        changed(account);
    }
    private static void writeMaster(int account, boolean enabled, boolean synchronous) {
        PreferenceStore store = store(account);
        AyuGhostSettings.setMaster(store, enabled);
        store.finish(synchronous);
    }
    /** Called before the activity starts Telegram. No callbacks or network work may run here. */
    public static void enableFromShortcut(int account) { writeMaster(account, true, true); }
    public static void onTemporaryGhostChanged(int account) {
        readsResumedAt.set(account, SystemClock.uptimeMillis());
        changed(account);
    }
    private static void changed(int account) {
        AyuGhost.onConfigChanged(account);
        AndroidUtilities.runOnUIThread(() -> NotificationCenter.getInstance(account)
                .postNotificationName(NotificationCenter.updateInterfaces, MessagesController.UPDATE_MASK_STATUS));
    }
    private static boolean hidden(int account, int index) { return AyuGhostSettings.hidden(store(account), index, temporary(account)); }
    public static boolean hideRead(int account) { return hidden(account, 0); }
    public static boolean hideStories(int account) { return temporary(account) || hidden(account, 1); }
    public static boolean hideOnline(int account) { return hidden(account, 2); }
    public static boolean hideTyping(int account) { return hidden(account, 3); }
    public static boolean readOnAction(int account) { return hideRead(account) && Option.ACTION.get(account); }
    public static boolean scheduled(int account) { return enabled(account) && Option.SCHEDULED.get(account); }
    public static boolean saveDeleted(int account) { return Option.DELETED.get(account); }
    public static boolean saveHistory(int account) { return Option.HISTORY.get(account); }
    public static boolean displayGhostStatus(int account) { return Option.DISPLAY_GHOST.get(account); }
    public static boolean suggestGhostMode(int account) { return Option.SUGGEST_GHOST.get(account); }
}
