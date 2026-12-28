package com.radolyn.ayugram;

import static org.telegram.messenger.LocaleController.getString;

import android.view.View;

import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import com.radolyn.ayugram.ui.AyuSettingsPage;
import com.radolyn.ayugram.updates.HqUpdates;

import java.util.ArrayList;

public final class AyuSettingsActivity extends AyuSettingsPage implements NotificationCenter.NotificationCenterDelegate {
    @Override
    protected CharSequence getTitle() {
        return getString(R.string.AyuTitle);
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asButton(1, R.drawable.ayu_ghost, getString(R.string.AyuGhost)));
        items.add(UItem.asButton(2, R.drawable.msg_archive, getString(R.string.AyuArchiveSection)));
        items.add(UItem.asButton(3, R.drawable.msg_search, getString(R.string.AyuFilters)));
        items.add(UItem.asButton(4, R.drawable.msg_theme, getString(R.string.AyuAppearanceSection)));
        items.add(UItem.asCheck(5, getString(R.string.HqAutoUpdate)).setChecked(HqUpdates.enabled()));
        items.add(UItem.asButton(6, R.drawable.msg_download, getString(R.string.HqCheckUpdate), updateState()));
        items.add(UItem.asShadow(org.telegram.messenger.AndroidUtilities.premiumText(
                getString(R.string.AyuCredits), () -> org.telegram.messenger.browser.Browser.openUrl(
                        getContext(), "https://github.com/exteraSquad/exteraGram"))));
    }

    private static CharSequence updateState() {
        if (HqUpdates.checking) return getString(R.string.HqChecking);
        if (HqUpdates.verifying) return getString(R.string.HqVerifying);
        return HqUpdates.downloading ? HqUpdates.percent + "%" : null;
    }

    @Override
    public boolean onFragmentCreate() {
        NotificationCenter.getGlobalInstance().addObserver(this, NotificationCenter.appUpdateAvailable);
        return super.onFragmentCreate();
    }

    @Override
    public void onFragmentDestroy() {
        NotificationCenter.getGlobalInstance().removeObserver(this, NotificationCenter.appUpdateAvailable);
        super.onFragmentDestroy();
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.appUpdateAvailable && listView != null && listView.adapter != null) listView.adapter.update(false);
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        AyuSettingsPage page = null;
        if (item.id == 1) page = new AyuGhostSettingsActivity();
        else if (item.id == 2) page = new AyuArchiveSettingsActivity();
        else if (item.id == 3) page = new com.radolyn.ayugram.filters.AyuFilterSettingsActivity(currentAccount);
        else if (item.id == 4) page = new AyuAppearanceSettingsActivity();
        else if (item.id == 5) {
            HqUpdates.toggle();
            listView.adapter.update(true);
        } else if (item.id == 6) {
            org.telegram.ui.LaunchActivity.instance.checkAppUpdate(true, null);
        }
        if (page != null) { page.setCurrentAccount(currentAccount); presentFragment(page); }
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }
}
