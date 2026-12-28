package com.radolyn.ayugram;

import android.view.View;
import java.util.ArrayList;
import com.radolyn.ayugram.ui.AyuSettingsPage;
import com.radolyn.ayugram.ui.AyuCallsTabControls;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import static org.telegram.messenger.LocaleController.getString;

public final class AyuAppearanceSettingsActivity extends AyuSettingsPage implements NotificationCenter.NotificationCenterDelegate {
    @Override protected CharSequence getTitle() { return getString(R.string.AyuAppearanceSection); }
    @Override protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asButton(14, getString(R.string.HqProfileId), getString(ProfileId.LABEL[ProfileId.mode(currentAccount)])));
        items.add(UItem.asButton(1, R.drawable.msg_colors, getString(R.string.AyuExtrasTitle)));
        items.add(UItem.asShadow(null));
        items.add(UItem.asCheck(16, getString(R.string.HqOnlineNow)).setChecked(com.radolyn.ayugram.online.OnlineNow.enabled(currentAccount)));
        items.add(UItem.asShadow(getString(R.string.HqOnlineInfo)));
        items.add(UItem.asCheck(15, getString(R.string.HqNewsTab)).setChecked(com.radolyn.ayugram.ui.NewsTab.enabled(currentAccount)));
        items.add(UItem.asCheck(4, getString(R.string.AyuShowCallsTab)).setChecked(UserConfig.getInstance(currentAccount).showCallsTab));
        items.add(UItem.asShadow(getString(R.string.AyuShowCallsTabInfo)));
        items.add(UItem.asHeader(getString(R.string.HqAsk)));
        for (int type = 0; type < SendConfirmation.LABEL.length; type++) {
            items.add(UItem.asCheck(10 + type, getString(SendConfirmation.LABEL[type])).setChecked(SendConfirmation.enabled(currentAccount, type)));
        }
        items.add(UItem.asShadow(null));
        items.add(UItem.asHeader(getString(R.string.AyuLocal)));
        items.add(UItem.asCheck(2, getString(R.string.AyuHideSponsored)).setChecked(AyuConfig.hideSponsored(currentAccount)));
        items.add(UItem.asCheck(3, getString(R.string.AyuForward)).setChecked(AyuConfig.forward(currentAccount)));
        items.add(UItem.asShadow(getString(R.string.AyuForwardHelp)));
    }
    @Override protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == 16) {
            com.radolyn.ayugram.online.OnlineNow.toggle(currentAccount);
            listView.adapter.update(true);
        } else if (item.id == 15) {
            com.radolyn.ayugram.ui.NewsTab.change(this,!com.radolyn.ayugram.ui.NewsTab.enabled(currentAccount));
        } else if (item.id == 14) {
            CharSequence[] choices = new CharSequence[ProfileId.LABEL.length];
            for (int i = 0; i < choices.length; i++) choices[i] = getString(ProfileId.LABEL[i]);
            showDialog(new org.telegram.ui.ActionBar.AlertDialog.Builder(getContext(), getResourceProvider())
                    .setTitle(getString(R.string.HqProfileId)).setItems(choices, (dialog, i) -> {
                        ProfileId.set(currentAccount, i);
                        listView.adapter.update(true);
                    }).create());
        } else if (item.id >= 10 && item.id < 13) {
            SendConfirmation.toggle(currentAccount, item.id - 10);
            listView.adapter.update(true);
        } else if (item.id == 1) {
            com.radolyn.ayugram.extras.AyuExtrasSettingsActivity page = new com.radolyn.ayugram.extras.AyuExtrasSettingsActivity();
            page.setCurrentAccount(currentAccount);
            presentFragment(page);
        } else if (item.id == 4) {
            AyuCallsTabControls.change(this, !UserConfig.getInstance(currentAccount).showCallsTab, false);
            listView.adapter.update(true);
        } else if (item.id == 2 || item.id == 3) {
            (item.id == 2 ? AyuConfig.Option.HIDE_SPONSORED : AyuConfig.Option.FORWARD).toggle(currentAccount);
            listView.adapter.update(true);
        }
    }
    @Override public boolean onFragmentCreate() {
        NotificationCenter.getInstance(currentAccount).addObserver(this, NotificationCenter.callTabsVisibleToggled);
        return super.onFragmentCreate();
    }
    @Override public void onFragmentDestroy() {
        NotificationCenter.getInstance(currentAccount).removeObserver(this, NotificationCenter.callTabsVisibleToggled);
        super.onFragmentDestroy();
    }
    @Override public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.callTabsVisibleToggled && listView != null && listView.adapter != null) listView.adapter.update(true);
    }
    @Override public void onResume() {
        super.onResume();
        if (listView != null && listView.adapter != null) listView.adapter.update(true);
    }
    @Override protected boolean onLongClick(UItem item, View view, int position, float x, float y) { return false; }
}
