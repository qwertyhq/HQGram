package com.radolyn.ayugram.ghost;

import android.os.Bundle;
import android.view.View;
import java.util.ArrayList;
import com.radolyn.ayugram.filters.HiddenPeers;
import com.radolyn.ayugram.ui.AyuSettingsPage;
import org.telegram.messenger.R;
import org.telegram.ui.Components.*;
import org.telegram.ui.DialogsActivity;
import static org.telegram.messenger.LocaleController.getString;

public final class ChatGhostSettings extends AyuSettingsPage {
    private final ArrayList<Long> peers = new ArrayList<>();
    @Override protected CharSequence getTitle() { return getString(R.string.HqChats); }
    private void refresh() { if (listView != null) listView.adapter.update(true); }
    @Override protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asButton(1, R.drawable.msg_add, getString(R.string.HqAddChat)));
        peers.clear();
        peers.addAll(AyuExclusions.peers(currentAccount));
        for (long id : peers) items.add(UItem.asButton(items.size() + 1, HiddenPeers.title(currentAccount, id), ChatGhost.label(currentAccount, id)));
        items.add(UItem.asShadow(getString(R.string.HqOnlineGlobal)));
    }
    @Override protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == 1) {
            Bundle args = new Bundle();
            args.putBoolean("onlySelect", true);
            args.putBoolean("checkCanWrite", false);
            DialogsActivity picker = new DialogsActivity(args);
            picker.setCurrentAccount(currentAccount);
            picker.setDelegate((fragment, dids, message, param, notify, date, repeat, topics) -> {
                ArrayList<Long> selected = new ArrayList<>();
                for (var did : dids) selected.add(did.dialogId);
                fragment.finishFragment();
                org.telegram.messenger.AndroidUtilities.runOnUIThread(() -> ChatGhost.choose(this, selected, this::refresh), 350);
                return true;
            });
            presentFragment(picker);
        } else if (item.id >= 2 && item.id - 2 < peers.size()) {
            ChatGhost.choose(this, peers.get(item.id - 2), this::refresh);
        }
    }
    @Override protected boolean onLongClick(UItem item, View view, int position, float x, float y) { return false; }
}
