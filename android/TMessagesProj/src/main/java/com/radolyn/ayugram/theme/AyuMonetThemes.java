package com.radolyn.ayugram.theme;

import android.app.Activity;
import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.ComponentCallbacks;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.os.Build;
import android.os.Bundle;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.utils.tlutils.TLChatThemeHelper;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ActionBar.EmojiThemes;
import org.telegram.ui.ActionBar.theme.ThemeKey;
import org.telegram.ui.Components.ChatThemeBottomSheet;

import java.util.ArrayList;

/** Live Android palette updates, scoped to the three opt-in built-in themes. */
public final class AyuMonetThemes {
    private static boolean listening;
    private static AyuMonetThemePolicy.RefreshState palette;

    private AyuMonetThemes() {}

    public static void appendPreviews(ArrayList<ChatThemeBottomSheet.ChatThemeItem> target, int account) {
        if (!AyuMonetColors.supported()) return;
        String[] names = {"Monet Light", "Monet Dark", "Monet Black"};
        String[] emoji = {"🌅", "🌙", "⚫"};
        for (int i = 0; i < names.length; i++) {
            Theme.ThemeInfo info = Theme.getTheme(names[i]);
            if (info == null) continue;
            EmojiThemes preview = new EmojiThemes(account) {
                @Override public String getEmoticonOrSlug() { return info.getName(); }
            };
            preview.emoji = emoji[i];
            preview.key = ThemeKey.ofEmoticon(emoji[i]);
            preview.chatTheme = TLChatThemeHelper.ofEmoticon(emoji[i]);
            // Telegram's four preview slots represent Classic, Day, Night and Dark.
            // Each Monet tile always selects the displayed theme in every slot.
            for (int index = 0; index < 4; index++) {
                EmojiThemes.ThemeItem item = new EmojiThemes.ThemeItem();
                item.themeInfo = info;
                item.accentId = info.currentAccentId;
                preview.items.add(item);
            }
            preview.loadPreviewColors(account);
            target.add(new ChatThemeBottomSheet.ChatThemeItem(preview));
        }
    }

    public static void refreshPreviews(java.util.List<ChatThemeBottomSheet.ChatThemeItem> items, int account) {
        if (items == null) return;
        for (int i = 0; i < items.size(); i++) {
            ChatThemeBottomSheet.ChatThemeItem item = items.get(i);
            Theme.ThemeInfo info = item.chatTheme.getThemeInfo(item.themeIndex);
            if (info == null || !AyuMonetColors.isMonetAsset(info.assetName)) continue;
            for (EmojiThemes.ThemeItem variant : item.chatTheme.items) {
                if (variant != null) variant.currentPreviewColors = null;
            }
            item.chatTheme.loadPreviewColors(account);
            ChatThemeBottomSheet.ChatThemeItem refreshed = new ChatThemeBottomSheet.ChatThemeItem(item.chatTheme);
            refreshed.themeIndex = item.themeIndex;
            refreshed.isSelected = item.isSelected;
            items.set(i, refreshed);
        }
    }

    public static void updatePreview(Theme.ThemeInfo theme) {
        if (!AyuMonetColors.isMonetAsset(theme.assetName)) return;
        boolean dark = !"Monet Light".equals(theme.name);
        theme.setPreviewBackgroundColor(color("Monet Black".equals(theme.name) ? "mBlack" : dark ? "n1_900" : "n1_10"));
        theme.setPreviewInColor(color(dark ? "n1_800" : "n1_50"));
        theme.setPreviewOutColor(color(dark ? "a1_200" : "a1_600"));
    }

    private static int color(String token) {
        Integer value = AyuMonetColors.resolve(token);
        return value != null ? value : 0xff808080;
    }

    public static void listen() {
        if (listening || !AyuMonetColors.supported()) return;
        listening = true;
        Context context = ApplicationLoader.applicationContext;
        palette = new AyuMonetThemePolicy.RefreshState(AyuMonetColors.paletteSignature(context));
        context.registerComponentCallbacks(new ComponentCallbacks() {
            @Override public void onConfigurationChanged(Configuration configuration) { scheduleRefresh(); }
            @Override public void onLowMemory() {}
        });
        IntentFilter filter = new IntentFilter(Intent.ACTION_WALLPAPER_CHANGED);
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) { scheduleRefresh(); }
        };
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        else context.registerReceiver(receiver, filter);
        // A palette can change while this process is in the background without an Activity callback.
        ((Application) context).registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity activity) { scheduleRefresh(); }
            @Override public void onActivityCreated(Activity activity, Bundle state) {}
            @Override public void onActivityStarted(Activity activity) {}
            @Override public void onActivityPaused(Activity activity) {}
            @Override public void onActivityStopped(Activity activity) {}
            @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
            @Override public void onActivityDestroyed(Activity activity) {}
        });
    }

    private static final Runnable refresh = () -> {
        if (palette == null || !palette.changed(Build.VERSION.SDK_INT,
                AyuMonetColors.paletteSignature(ApplicationLoader.applicationContext))) return;
        Theme.refreshMonetTheme();
    };

    private static void scheduleRefresh() {
        AndroidUtilities.cancelRunOnUIThread(refresh);
        AndroidUtilities.runOnUIThread(refresh, 150);
    }
}
