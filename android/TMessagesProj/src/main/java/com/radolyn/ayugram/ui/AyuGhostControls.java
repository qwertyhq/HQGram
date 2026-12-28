package com.radolyn.ayugram.ui;

import static org.telegram.messenger.LocaleController.getString;

import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.drawable.Drawable;

import com.radolyn.ayugram.AyuConfig;
import com.radolyn.ayugram.AyuGhostSettingsActivity;

import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.ItemOptions;

/** Shared account-scoped controls for Telegram's existing menus. */
public final class AyuGhostControls {
    private AyuGhostControls() {}

    public static boolean showStatus(int account) {
        return AyuConfig.enabled(account) && AyuConfig.displayGhostStatus(account);
    }

    public static AyuChatListStatusPolicy.Status status(int account, boolean hasEmojiStatus, boolean premium) {
        return AyuChatListStatusPolicy.select(AyuConfig.enabled(account),
                AyuConfig.displayGhostStatus(account), hasEmojiStatus, premium);
    }

    public static void openSettings(BaseFragment fragment) {
        AyuGhostSettingsActivity settings = new AyuGhostSettingsActivity();
        settings.setCurrentAccount(fragment.getCurrentAccount());
        fragment.presentFragment(settings);
    }

    public static void addMenuItem(BaseFragment fragment, ItemOptions menu) {
        final int account = fragment.getCurrentAccount();
        menu.add(R.drawable.ayu_ghost, getString(AyuConfig.enabled(account)
                ? R.string.AyuDisableGhostMode : R.string.AyuEnableGhostMode), () -> {
            boolean enabled = AyuConfig.toggle(account);
            Drawable icon = fragment.getContext().getResources().getDrawable(R.drawable.ayu_ghost).mutate();
            icon.setColorFilter(new PorterDuffColorFilter(fragment.getThemedColor(Theme.key_undo_infoColor), PorterDuff.Mode.SRC_IN));
            BulletinFactory.of(fragment).createSimpleBulletin(icon,
                    getString(enabled ? R.string.AyuGhostModeEnabled : R.string.AyuGhostModeDisabled)).show();
        });
        menu.getLast().setOnLongClickListener(view -> {
            menu.dismiss();
            openSettings(fragment);
            return true;
        });
    }
}
