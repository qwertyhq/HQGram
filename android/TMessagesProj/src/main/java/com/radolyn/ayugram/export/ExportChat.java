package com.radolyn.ayugram.export;

import android.app.Activity;
import android.app.DatePickerDialog;
import android.content.Intent;
import android.view.View;
import android.widget.Toast;
import androidx.core.content.ContextCompat;
import com.radolyn.ayugram.lock.*;
import com.radolyn.ayugram.ui.AyuSettingsPage;
import org.telegram.messenger.*;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.*;
import java.util.ArrayList;
import java.util.Calendar;
import java.text.DateFormat;
import static org.telegram.messenger.LocaleController.getString;

public final class ExportChat extends AyuSettingsPage implements LockScreen.ProtectedScreen {
    public static final int ACTION = 9748;
    private static final int PICK = 7472;
    private static final int[] LABEL = {R.string.HqExportPhotos,R.string.HqExportVideos,R.string.HqExportVoice,
        R.string.HqExportRound,R.string.HqExportStickers,0,R.string.HqExportFiles};
    private Runnable pending;
    private final long peer,owner;
    private final String title,type;
    private int mask = 1, format = 3, limit = 50;
    private int start, end = Integer.MAX_VALUE;

    public static void show(BaseFragment f, long id) {
        if (id == 0 || DialogObject.isEncryptedDialog(id) || ChatLocks.closed(f.getCurrentAccount(),id)) return;
        f.presentFragment(new ExportChat(f.getCurrentAccount(),id));
    }

    private ExportChat(int account,long id) {
        setCurrentAccount(account);
        peer = id;
        owner = UserConfig.getInstance(account).getClientUserId();
        title = DialogObject.getName(account,id);
        var chat = id < 0 ? getMessagesController().getChat(-id) : null;
        var user = id > 0 ? getMessagesController().getUser(id) : null;
        String access = chat != null && ChatObject.isPublic(chat) ? "public_" : "private_";
        type = id == owner ? "saved_messages" : id > 0 ? user != null && user.bot ? "bot_chat" : "personal_chat"
            : ChatObject.isChannel(chat) ? access + (ChatObject.isMegagroup(chat) ? "supergroup" : "channel") : "private_group";
    }

    @Override public long lockDialogId() { return peer; }
    @Override protected CharSequence getTitle() { return getString(R.string.HqChatExport); }

    private String date(int time) {
        return time == 0 || time == Integer.MAX_VALUE ? getString(R.string.HqExportAll)
            : DateFormat.getDateInstance().format(new java.util.Date(time*1000L));
    }

    @Override protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asHeader(title));
        String status = ExportService.status();
        if (status != null) {
            items.add(UItem.asButton(8,R.drawable.msg_delete,getString(R.string.Cancel),status));
            return;
        }
        items.add(UItem.asRadio(1,"HTML").setChecked(format == 1));
        items.add(UItem.asRadio(2,"JSON").setChecked(format == 2));
        items.add(UItem.asRadio(3,getString(R.string.HqExportBoth)).setChecked(format == 3));
        items.add(UItem.asButton(4,getString(R.string.HqExportFrom),date(start)));
        items.add(UItem.asButton(5,getString(R.string.HqExportUntil),date(end == Integer.MAX_VALUE ? end : end-1)));
        items.add(UItem.asShadow(null));
        for (int i=0; i<LABEL.length; i++) items.add(UItem.asCheck(i+10,LABEL[i] == 0 ? "GIF" : getString(LABEL[i])).setChecked((mask & (1<<i)) != 0));
        items.add(UItem.asButton(6,getString(R.string.HqExportLimit),Integer.toString(limit)));
        items.add(UItem.asShadow(getString(R.string.HqExportZipInfo)));
        items.add(UItem.asButton(7,R.drawable.msg_view_file,getString(R.string.HqExportStart)));
    }

    private void pickDate(boolean first) {
        Calendar day = Calendar.getInstance();
        if (first && start != 0) day.setTimeInMillis(start*1000L);
        if (!first && end != Integer.MAX_VALUE) day.setTimeInMillis((end-1)*1000L);
        DatePickerDialog picker = new DatePickerDialog(getParentActivity(),(v,y,m,d) -> {
            day.clear();
            day.set(y,m,d);
            if (!first) day.add(Calendar.DAY_OF_MONTH,1);
            int seconds = (int)(day.getTimeInMillis()/1000);
            if (first) { start = seconds; if (start >= end) end = Integer.MAX_VALUE; }
            else { end = seconds; if (end <= start) start = 0; }
            listView.adapter.update(false);
        },day.get(Calendar.YEAR),day.get(Calendar.MONTH),day.get(Calendar.DAY_OF_MONTH));
        picker.getDatePicker().setMaxDate(System.currentTimeMillis());
        picker.setButton(-3,getString(R.string.Reset),(dialog,w) -> {
            if (first) start = 0; else end = Integer.MAX_VALUE;
            listView.adapter.update(false);
        });
        showDialog(picker);
    }

    @Override protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == 8) { ExportService.cancel(); return; }
        if (item.id >= 1 && item.id <= 3) format = item.id;
        else if (item.id >= 10 && item.id <= 16) mask ^= 1<<(item.id-10);
        else if (item.id == 4 || item.id == 5) pickDate(item.id == 4);
        else if (item.id == 6) {
            String[] options = {"1","5","10","25","50","100","500","1024","2048","4096"};
            showDialog(new AlertDialog.Builder(getParentActivity(),getResourceProvider()).setTitle(getString(R.string.HqExportLimit))
                .setItems(options,(dialog,index) -> {limit = Integer.parseInt(options[index]); listView.adapter.update(false);}).create());
        } else if (item.id == 7) {
            String day = new java.text.SimpleDateFormat("yyyy-MM-dd",java.util.Locale.ROOT).format(new java.util.Date());
            String name = title == null ? "" : title.replaceAll("[^\\p{L}\\p{N} _-]"," ").replaceAll(" +"," ").trim();
            if (name.length() > 40) name = name.substring(0,40).trim();
            try { startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/zip").putExtra(Intent.EXTRA_TITLE,"HQGram " + (name.isEmpty() ? "" : name + " ") + day + ".zip"),PICK); }
            catch (Exception failure) { Toast.makeText(getContext(),getString(R.string.HqExportFailed),Toast.LENGTH_LONG).show(); }
        }
        listView.adapter.update(true);
    }

    @Override public void onActivityResultFragment(int request,int result,Intent data) {
        if (request != PICK || result != Activity.RESULT_OK || data == null || data.getData() == null) return;
        if (owner == 0 || owner != UserConfig.getInstance(currentAccount).getClientUserId()) return;
        Runnable launch = () -> {
            if (getParentActivity() == null || ChatLocks.closed(currentAccount,peer)) return;
            Intent service = new Intent(getContext(),ExportService.class).setData(data.getData())
                .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .putExtra("account",currentAccount).putExtra("peer",peer).putExtra("owner",owner)
                .putExtra("title",title).putExtra("type",type).putExtra("mask",mask).putExtra("format",format)
                .putExtra("from",start).putExtra("until",end).putExtra("limit",limit*1024L*1024L);
            ContextCompat.startForegroundService(getContext(),service);
        };
        if (ChatLocks.closed(currentAccount,peer)) pending = launch;
        else launch.run();
    }

    void refresh() {
        if (listView != null && listView.adapter != null) listView.adapter.update(false);
    }

    @Override public void onPause() {
        ExportService.unregister(this);
        super.onPause();
    }

    @Override public void onResume() {
        super.onResume();
        ExportService.register(this);
        refresh();
        if (pending != null && !ChatLocks.closed(currentAccount,peer)) onChatUnlocked();
    }

    @Override public void onChatUnlocked() {
        Runnable action = pending;
        pending = null;
        if (action != null) action.run();
    }

    @Override protected boolean onLongClick(UItem item, View view, int position, float x, float y) { return false; }
}
