package com.radolyn.ayugram.ghost;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.text.TextUtils;

import androidx.core.content.pm.ShortcutInfoCompat;
import androidx.core.content.pm.ShortcutManagerCompat;
import androidx.core.graphics.drawable.IconCompat;

import com.radolyn.ayugram.AyuConfig;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.ui.LaunchActivity;
import org.telegram.ui.LauncherIconController;

public final class AyuGhostShortcut {
    private AyuGhostShortcut() {}

    /** Called before postInitApplication, which constructs the networking controllers. */
    public static void prepare(Intent intent) {
        if (intent == null) return;
        int account = AyuGhostLaunchPolicy.prepare(intent.getAction(), new AyuGhostLaunchPolicy.Runtime() {
            @Override
            public int loadSelectedAccount() {
                UserConfig.getInstance(0).loadConfig();
                int selected = UserConfig.selectedAccount;
                UserConfig.getInstance(selected).loadConfig();
                return selected;
            }

            @Override
            public void enableGhost(int selected) {
                AyuConfig.enableFromShortcut(selected);
            }
        });
        if (account >= 0) intent.putExtra("currentAccount", account);
    }

    private static ComponentName launcher(Context context) {
        for (LauncherIconController.LauncherIcon icon : LauncherIconController.LauncherIcon.values()) {
            if (LauncherIconController.isEnabled(icon)) return icon.getComponentName(context);
        }
        return LauncherIconController.LauncherIcon.DEFAULT.getComponentName(context);
    }

    /** Rebuild for a changed alias or locale, keeping the Android shortcut quota for normal refreshes. */
    public static void publish() {
        if (Build.VERSION.SDK_INT < 25) return;
        Context context = ApplicationLoader.applicationContext;
        if (context == null) return;
        try {
            ComponentName active = launcher(context);
            boolean ghost = false, compose = false;
            for (ShortcutInfoCompat item : ShortcutManagerCompat.getDynamicShortcuts(context)) {
                if (!active.equals(item.getActivity())) continue;
                if (AyuGhostLaunchPolicy.SHORTCUT_ID.equals(item.getId()) && item.getRank() == 0
                        && TextUtils.equals(LocaleController.getString(R.string.AyuEnterAsGhost), item.getShortLabel())) ghost = true;
                if ("compose".equals(item.getId()) && item.getRank() == 1) compose = true;
            }
            if (!ghost || !compose) org.telegram.messenger.MediaDataController.getInstance(UserConfig.selectedAccount).buildShortcuts();
        } catch (RuntimeException error) {
            FileLog.e(error);
        }
    }

    /** Replace one complete ranked list. A refresh never removes the ghost shortcut first. */
    public static void publish(java.util.List<ShortcutInfoCompat.Builder> recent) {
        Context context = ApplicationLoader.applicationContext;
        ComponentName active = launcher(context);
        int limit = ShortcutManagerCompat.getMaxShortcutCountPerActivity(context);
        if (limit < 1) return;
        java.util.ArrayList<ShortcutInfoCompat> items = new java.util.ArrayList<>();
        String label = LocaleController.getString(R.string.AyuEnterAsGhost);
        items.add(new ShortcutInfoCompat.Builder(context, AyuGhostLaunchPolicy.SHORTCUT_ID)
                .setShortLabel(label).setLongLabel(label)
                .setIcon(IconCompat.createWithResource(context, R.drawable.ayu_shortcut_ghost))
                .setActivity(active).setRank(0)
                .setIntent(new Intent(context, LaunchActivity.class).setAction(AyuGhostLaunchPolicy.ACTION)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP)).build());
        if (limit > 1) {
            String compose = LocaleController.getString(R.string.AyuNewChatShortcut);
            items.add(new ShortcutInfoCompat.Builder(context, "compose")
                    .setShortLabel(compose).setLongLabel(compose)
                    .setIcon(IconCompat.createWithResource(context, R.drawable.shortcut_compose))
                    .setActivity(active).setRank(1)
                    .setIntent(new Intent(context, LaunchActivity.class).setAction("new_dialog")).build());
        }
        for (ShortcutInfoCompat.Builder builder : recent) {
            if (items.size() >= limit) break;
            items.add(builder.setActivity(active).setRank(items.size()).build());
        }
        ShortcutManagerCompat.setDynamicShortcuts(context, items);
    }
}
