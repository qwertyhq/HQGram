package com.radolyn.ayugram.ghost;

import android.content.Context;
import android.widget.FrameLayout;

import com.radolyn.ayugram.AyuConfig;

import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.ActionBarMenuItem;
import org.telegram.ui.ActionBar.ActionBarPopupWindow;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.BulletinFactory;

import java.util.function.Consumer;
import java.util.function.BooleanSupplier;

/** Story UI entry points. The temporary choice leaves the account's saved settings intact. */
public final class AyuStoryControls {
    private AyuStoryControls() {}

    public static boolean suggest(int account, Context context, Theme.ResourcesProvider resources,
                                  Consumer<Boolean> choice, Runnable dismissed) {
        if (!AyuConfig.suggestGhostMode(account) || AyuConfig.hideStories(account)) return false;
        AlertDialog dialog = new AlertDialog.Builder(context, resources)
                .setTitle(LocaleController.getString(R.string.AyuStoryGhostPromptTitle))
                .setMessage(LocaleController.getString(R.string.AyuStoryGhostPromptMessage))
                .setPositiveButton(LocaleController.getString(R.string.AyuStoryYes), (d, which) -> choice.accept(true))
                .setNegativeButton(LocaleController.getString(R.string.AyuStoryNo), (d, which) -> choice.accept(false))
                .create();
        dialog.setOnDismissListener(d -> dismissed.run());
        dialog.show();
        return true;
    }

    public static AyuTemporaryGhost.Lease begin(int account) {
        AyuTemporaryGhost.Lease lease = AyuTemporaryGhost.acquire(UserConfig.getInstance(account).getClientUserId());
        AyuConfig.onTemporaryGhostChanged(account);
        return lease;
    }

    public static void end(int account, AyuTemporaryGhost.Lease lease) {
        if (lease == null) return;
        lease.close();
        AyuConfig.onTemporaryGhostChanged(account);
    }

    public static void addMenuItem(int account, ActionBarPopupWindow.ActionBarPopupWindowLayout menu,
                                   FrameLayout container, Theme.ResourcesProvider resources,
                                   BooleanSupplier toggle, Runnable dismiss) {
        ActionBarMenuItem.addItem(menu, R.drawable.ayu_ghost, LocaleController.getString(
                AyuConfig.enabled(account) ? R.string.AyuDisableGhostMode : R.string.AyuEnableGhostMode), false, resources)
                .setOnClickListener(v -> {
                    dismiss.run();
                    boolean enabled = toggle.getAsBoolean();
                    BulletinFactory.of(container, resources).createSimpleBulletin(
                            container.getResources().getDrawable(R.drawable.ayu_ghost).mutate(),
                            LocaleController.getString(enabled ? R.string.AyuGhostModeEnabled : R.string.AyuGhostModeDisabled)).show();
                });
    }
}
