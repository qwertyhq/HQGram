package com.radolyn.ayugram;

import static org.telegram.messenger.LocaleController.getString;
import android.view.View;
import java.util.ArrayList;
import com.radolyn.ayugram.ui.AyuSettingsPage;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.UserObject;
import org.telegram.messenger.camera.CameraView;
import com.radolyn.ayugram.notifications.AccountNotifications;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.utils.settings.SharedSettings;

public final class ExtraSettings extends AyuSettingsPage {
    private static final String[] KEYS={"quick","swipe","forward","search","message_image","pdf","vpn"};
    private static final int[] LABELS={R.string.HqQuick,R.string.HqSwipe,R.string.HqForwardAnonymous,
        R.string.HqSearchByTypeOption,R.string.HqImageExport,R.string.HqPdfReader,R.string.HqPauseProxy};

    @Override protected CharSequence getTitle() { return getString(R.string.HqOptional); }

    @Override protected void fillItems(ArrayList<UItem> items,UniversalAdapter adapter) {
        items.add(UItem.asButton(23,getString(R.string.HqTranslateTitle),
            com.radolyn.ayugram.translator.ChatTranslation.title(currentAccount)));
        for (int i=0;i<KEYS.length;i++) {
            boolean enabled=ExtraOptions.enabled(currentAccount,KEYS[i]);
            items.add(UItem.asCheck(i+1,getString(LABELS[i])).setChecked(enabled));
            if (KEYS[i].equals("swipe") && enabled) items.add(UItem.asButton(21,getString(R.string.HqSwipeOrder)));
        }
        items.add(UItem.asShadow(getString(R.string.HqGestureHelp)));
        items.add(UItem.asCheck(24,getString(R.string.HqCameraLenses)).setChecked(SharedSettings.cameraLenses.get()));
        items.add(UItem.asShadow(getString(R.string.HqCameraLensesInfo)));
        items.add(UItem.asCheck(22,getString(R.string.HqFolderCountUnmuted)).setChecked(
            com.radolyn.ayugram.folders.FolderCounters.isUnmutedOnly(currentAccount)));
        items.add(UItem.asShadow(getString(R.string.HqFolderCountUnmutedInfo)));
        items.add(UItem.asHeader(getString(R.string.HqNotifyAccounts)));
        for (int slot=0;slot<UserConfig.MAX_ACCOUNT_COUNT;slot++) {
            if (!UserConfig.isValidAccount(slot)) continue;
            items.add(UItem.asCheck(100+slot,UserObject.getUserName(UserConfig.getInstance(slot).getCurrentUser()))
                .setChecked(slot==UserConfig.selectedAccount || AccountNotifications.enabled(slot)));
        }
        items.add(UItem.asShadow(getString(R.string.HqNotifyAccountsHelp)));
    }

    @Override protected void onDialogDismiss(android.app.Dialog dialog) {
        super.onDialogDismiss(dialog);
        if (listView!=null) listView.adapter.update(true);
    }

    @Override protected boolean onLongClick(UItem item,View view,int position,float x,float y) { return false; }

    @Override protected void onClick(UItem item,View view,int position,float x,float y) {
        if (item.id>=100 && item.id<100+UserConfig.MAX_ACCOUNT_COUNT) {
            AccountNotifications.toggle(item.id-100);
            listView.adapter.update(true);
            return;
        }
        if (item.id==23) { com.radolyn.ayugram.translator.ChatTranslation.show(this); return; }
        if (item.id==24) {
            if (SharedSettings.cameraLenses.toggle()) CameraView.forgetLensFailures();
            listView.adapter.update(true);
            return;
        }
        if (item.id==22) {
            com.radolyn.ayugram.folders.FolderCounters.setUnmutedOnly(currentAccount,
                !com.radolyn.ayugram.folders.FolderCounters.isUnmutedOnly(currentAccount));
            listView.adapter.update(true);
            return;
        }
        if (item.id==21) { com.radolyn.ayugram.swipe.SwipeSettings.show(this); return; }
        if (item.id<=0 || item.id>KEYS.length) return;
        String key=KEYS[item.id-1];
        ExtraOptions.toggle(currentAccount,key);
        if ("vpn".equals(key)) com.radolyn.ayugram.proxy.ProxyController.onOptionChanged();
        listView.adapter.update(true);
    }
}
