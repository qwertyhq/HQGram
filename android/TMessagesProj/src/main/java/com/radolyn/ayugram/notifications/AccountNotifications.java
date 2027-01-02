/*

 This is the source code of exteraGram for Android.

 We do not and cannot prevent the use of our code,
 but be respectful and credit the original author.

 Copyright @exteraGram, 2022-2026

 Licensed under the GNU GPL v. 3 or later, with the additional terms
 in ADDITIONAL_TERMS.md at the root of the repository.

*/
// Изменено для HQGram
package com.radolyn.ayugram.notifications;

import org.telegram.messenger.*;
import org.telegram.messenger.simbinding.SimBindController;

public final class AccountNotifications {
    private AccountNotifications() {}

    static boolean visible(int slot,int selected,boolean all,boolean enabled,boolean frozen) {
        return !frozen && (slot==selected || all && enabled);
    }

    private static String key(int slot) {
        return "hq_notify_"+UserConfig.getInstance(slot).getClientUserId();
    }

    /** The global notification file also belongs to slot 0: its logout and reset erase everything there. */
    private static android.content.SharedPreferences prefs() { return MessagesController.getGlobalMainSettings(); }

    public static boolean enabled(int slot) {
        return prefs().getBoolean(key(slot),true);
    }

    public static boolean shouldShow(int slot) {
        return visible(slot,UserConfig.selectedAccount,SharedConfig.showNotificationsForAllAccounts,enabled(slot),
            SimBindController.isFrozen(slot));
    }

    public static void toggle(int slot) {
        if (!UserConfig.isValidAccount(slot) || slot==UserConfig.selectedAccount) return;
        prefs().edit().putBoolean(key(slot),!enabled(slot)).apply();
        refresh(slot);
    }

    public static void refresh(int slot) {
        if (!UserConfig.isValidAccount(slot)) return;
        if (shouldShow(slot)) NotificationsController.getInstance(slot).showNotifications();
        else NotificationsController.getInstance(slot).hideNotifications();
    }

    public static void refreshSimState(int slot) {
        if (!UserConfig.isValidAccount(slot)) return;
        refresh(slot);
        NotificationsController controller=NotificationsController.getInstance(slot);
        controller.updateBadge();
        if (SimBindController.isFrozen(slot)) {
            com.radolyn.ayugram.ai.AssistantNotice.freeze(slot);
            controller.popupMessages.clear();
            controller.popupReplyMessages.clear();
            NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.pushMessagesUpdated);
        }
    }
}
