package com.radolyn.ayugram.lock;

import android.os.Bundle;
import android.view.View;
import com.radolyn.ayugram.ui.AyuSettingsPage;
import org.telegram.messenger.*;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.*;
import org.telegram.ui.DialogsActivity;
import java.util.ArrayList;
import java.util.Set;
import static org.telegram.messenger.LocaleController.getString;

public final class LockedChats extends AyuSettingsPage {
    private final ArrayList<Long> peers = new ArrayList<>();
    private boolean background;
    private boolean pickerOpen;

    public static void show(BaseFragment f) {
        int a = f.getCurrentAccount();
        Runnable open = () -> {
            LockedChats page = new LockedChats();
            page.setCurrentAccount(a);
            f.presentFragment(page);
        };
        if (SharedConfig.passcodeHash.isEmpty() && ChatLocks.ids(a).isEmpty()) open.run();
        else LockScreen.authenticate(f.getParentActivity(),a,open,null);
    }

    @Override protected CharSequence getTitle() { return getString(R.string.HqLocks); }

    private String[] options() {
        return new String[]{getString(R.string.HqOnLeave),getString(R.string.HqAfterFive),getString(R.string.HqOnBackground)};
    }

    @Override protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asButton(1,R.drawable.msg_add,getString(R.string.HqAddLock)));
        items.add(UItem.asButton(2,R.drawable.msg_autodelete,getString(R.string.HqRelock),options()[ChatLocks.mode(currentAccount)]));
        items.add(UItem.asShadow(getString(R.string.HqLockInfo)));
        peers.clear();
        Set<Long> ids = ChatLocks.ids(currentAccount);
        for (long id : ids) {
            long key = id;
            if (DialogObject.isChatDialog(id)) {
                // The supergroup it became stands for both, and unlocking that one unlocks both.
                var chat = getMessagesController().getChat(-id);
                if (chat != null && chat.migrated_to != null && ids.contains(-chat.migrated_to.channel_id)) continue;
            }
            if (DialogObject.isEncryptedDialog(id)) {
                var secret = getMessagesController().getEncryptedChat(DialogObject.getEncryptedChatId(id));
                if (secret != null) key = secret.user_id;
            }
            String name = DialogObject.getDialogTitle(getMessagesController().getUserOrChat(key));
            if (name == null || name.isEmpty()) name = Long.toString(id);
            items.add(UItem.asButton(10+peers.size(),R.drawable.msg_secret,name,getString(R.string.HqUnlockChat)));
            peers.add(id);
        }
    }

    private void refresh() {
        if (listView != null && listView.adapter != null) listView.adapter.update(true);
    }

    @Override public void onResume() {
        super.onResume();
        if (background && !SharedConfig.passcodeHash.isEmpty()) {
            LockScreen.authenticate(getParentActivity(),currentAccount,() -> {
                fragmentView.setVisibility(View.VISIBLE);
                refresh();
            },this::finishFragment);
        } else { fragmentView.setVisibility(View.VISIBLE); refresh(); }
        pickerOpen = false;
        background = false;
    }

    @Override public void onPause() {
        super.onPause();
        if (fragmentView != null && !SharedConfig.passcodeHash.isEmpty()) {
            background = !pickerOpen;
            fragmentView.setVisibility(View.INVISIBLE);
        }
    }

    @Override protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == 1) {
            Bundle args = new Bundle();
            args.putBoolean("onlySelect",true);
            args.putInt("dialogsType",0);
            DialogsActivity picker = new DialogsActivity(args);
            picker.setCurrentAccount(currentAccount);
            picker.setDelegate((fragment,dids,message,param,notify,date,repeat,topics) -> {
                if (dids.isEmpty()) return false;
                long id = dids.get(0).dialogId;
                fragment.finishFragment();
                AndroidUtilities.runOnUIThread(() -> {
                    if (!ChatLocks.configured(currentAccount,id)) LockScreen.toggle(this,id,this::refresh);
                },350);
                return true;
            });
            pickerOpen = true;
            presentFragment(picker);
        } else if (item.id == 2) {
            showDialog(new AlertDialog.Builder(getParentActivity(),getResourceProvider()).setTitle(getString(R.string.HqRelock))
                .setItems(options(),(dialog,index) -> { ChatLocks.mode(currentAccount,index); refresh(); }).create());
        } else if (item.id >= 10 && item.id-10 < peers.size()) {
            LockScreen.toggle(this,peers.get(item.id-10),this::refresh);
        }
    }

    @Override protected boolean onLongClick(UItem item, View view, int position, float x, float y) { return false; }
}
