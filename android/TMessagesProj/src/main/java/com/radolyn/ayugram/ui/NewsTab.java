package com.radolyn.ayugram.ui;

import android.content.SharedPreferences;
import org.telegram.messenger.*;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.Bulletin;
import org.telegram.ui.Components.BulletinFactory;
import static org.telegram.messenger.LocaleController.getString;

public final class NewsTab {
    private static SharedPreferences prefs(long owner) {
        return ApplicationLoader.applicationContext.getSharedPreferences("hq_news_"+owner,0);
    }
    public static boolean enabled(int a) {
        return prefs(UserConfig.getInstance(a).getClientUserId()).getBoolean("visible",true);
    }
    public static boolean visible(int a) {
        return AyuMainTabsPolicy.newsVisible(MessagesController.getInstance(a).newsFeedAllowed(),enabled(a));
    }
    private static void set(int a,long owner,boolean show) {
        if (owner == 0 || UserConfig.getInstance(a).getClientUserId()!=owner) return;
        prefs(owner).edit().putBoolean("visible",show).apply();
        if (!show) FeedReports.loggedOut(a);
        else FeedReports.resume(a);
        NotificationCenter.getInstance(a).postNotificationName(NotificationCenter.callTabsVisibleToggled);
    }
    public static void change(BaseFragment screen,boolean show) {
        int a = screen.getCurrentAccount();
        long owner = UserConfig.getInstance(a).getClientUserId();
        set(a,owner,show);
        BulletinFactory.of(screen).createSimpleBulletin(R.raw.contact_check,getString(show ? R.string.HqNewsOn : R.string.HqNewsOff),
            getString(R.string.UndoNoCaps),Bulletin.DURATION_PROLONG,true,() -> set(a,owner,!show)).show();
    }
}