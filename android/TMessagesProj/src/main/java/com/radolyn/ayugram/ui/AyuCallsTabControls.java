package com.radolyn.ayugram.ui;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.Bulletin;
import org.telegram.ui.Components.BulletinFactory;

/** All entry points share the existing account preference and undo action. */
public final class AyuCallsTabControls {
    private AyuCallsTabControls() {}

    public static void setVisible(int account, boolean visible) {
        UserConfig config = UserConfig.getInstance(account);
        if (config.showCallsTab == visible) return;
        config.setShowCallsTab(visible);
        NotificationCenter.getInstance(account).postNotificationName(NotificationCenter.callTabsVisibleToggled);
    }

    public static void change(BaseFragment fragment, boolean visible, boolean global) {
        int account = fragment.getCurrentAccount();
        if (UserConfig.getInstance(account).showCallsTab == visible) return;
        setVisible(account, visible);
        BulletinFactory factory = global ? BulletinFactory.global() : BulletinFactory.of(fragment);
        factory.createSimpleBulletin(R.raw.contact_check,
                AndroidUtilities.replaceTags(LocaleController.getString(visible ? R.string.AyuCallsTabShown : R.string.AyuCallsTabHidden)),
                LocaleController.getString(R.string.UndoNoCaps), Bulletin.DURATION_PROLONG, true,
                () -> setVisible(account, !visible)).setDuration(Bulletin.DURATION_PROLONG).show();
    }
}
