/* HQGram local filter settings, GNU GPL version 3 or later. */
package com.radolyn.ayugram.filters;

import android.app.Activity;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.view.View;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.Utilities;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import com.radolyn.ayugram.ui.AyuSettingsPage;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import static org.telegram.messenger.LocaleController.getString;

public final class AyuFilterSettingsActivity extends AyuSettingsPage {
    private static final int IMPORT = 8241, EXPORT = 8242;
    private final long dialogId;
    private final ArrayList<AyuFilterRule> visibleRules = new ArrayList<>();
    private String pendingExport;
    private long transferUser;

    public AyuFilterSettingsActivity(int account) { this(account, 0); }
    public AyuFilterSettingsActivity(int account, long dialogId) { currentAccount = account; this.dialogId = dialogId; }
    @Override protected CharSequence getTitle() { return getString(R.string.AyuFilters); }
    @Override public void onResume() { super.onResume(); refresh(); }
    private void refresh() { if (listView != null && listView.adapter != null) listView.adapter.update(true); }
    @Override protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asCheck(4, getString(R.string.HqHideBlocked)).setChecked(HiddenPeers.blocked(currentAccount)));
        items.add(UItem.asButton(5, getString(R.string.HqHiddenList), String.valueOf(HiddenPeers.peers(currentAccount).size())));
        AyuFilterSet filters = AyuMessageFilters.get(currentAccount);
        items.add(UItem.asCheck(1, getString(R.string.AyuFiltersEnable)).setChecked(AyuMessageFilters.enabled(currentAccount)));
        items.add(UItem.asButton(2, R.drawable.msg_add, getString(R.string.AyuFiltersAdd)));
        items.add(UItem.asButton(3, getString(R.string.AyuFiltersTransfer)));
        items.add(UItem.asShadow(getString(R.string.AyuFiltersInfo)));
        visibleRules.clear();
        for (AyuFilterRule rule : filters.rules) {
            if (dialogId != 0 && rule.dialogId != 0 && rule.dialogId != dialogId) continue;
            int id = 1000 + visibleRules.size();
            visibleRules.add(rule);
            String scope = rule.dialogId == 0 ? getString(R.string.AyuFilterAll) : Long.toString(rule.dialogId);
            String value = filters.stopped(rule.id) ? getString(R.string.AyuFilterStopped) : (rule.enabled ? scope : getString(R.string.AyuFilterDisabled));
            items.add(UItem.asButton(id, rule.name.isEmpty() ? rule.expression : rule.name, value));
        }
    }
    @Override protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == 1) { AyuMessageFilters.setEnabled(currentAccount, !AyuMessageFilters.enabled(currentAccount)); refresh(); }
        else if (item.id == 2) presentFragment(new AyuFilterEditorActivity(currentAccount, dialogId, null));
        else if (item.id == 3) transferMenu();
        else if (item.id == 4) { HiddenPeers.toggleBlocked(currentAccount); refresh(); }
        else if (item.id == 5) {
            ArrayList<Long> peers = HiddenPeers.peers(currentAccount);
            CharSequence[] names = new CharSequence[peers.size()];
            for (int i = 0; i < peers.size(); i++) names[i] = HiddenPeers.title(currentAccount, peers.get(i)) + " · " + getString(R.string.HqUnhide);
            AlertDialog.Builder b = new AlertDialog.Builder(getContext(), getResourceProvider()).setTitle(getString(R.string.HqHiddenList));
            if (names.length == 0) b.setMessage(getString(R.string.NoResult));
            else b.setItems(names, (d, i) -> { HiddenPeers.toggle(currentAccount, peers.get(i)); refresh(); });
            showDialog(b.create());
        }
        else if (item.id >= 1000 && item.id - 1000 < visibleRules.size()) presentFragment(new AyuFilterEditorActivity(currentAccount, dialogId, visibleRules.get(item.id - 1000)));
    }
    @Override protected boolean onLongClick(UItem item, View view, int position, float x, float y) { return false; }

    private void transferMenu() {
        showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider()).setTitle(getString(R.string.AyuFiltersTransfer))
                .setItems(new CharSequence[]{getString(R.string.AyuFilterImportClipboard), getString(R.string.AyuFilterExportClipboard), getString(R.string.AyuFilterImportFile), getString(R.string.AyuFilterExportFile)}, (dialog, index) -> {
                    if (index == 0) {
                        ClipboardManager clipboard = (ClipboardManager) getParentActivity().getSystemService(Context.CLIPBOARD_SERVICE);
                        if (clipboard == null || !clipboard.hasPrimaryClip() || clipboard.getPrimaryClip() == null || clipboard.getPrimaryClip().getItemCount() == 0) { error(); return; }
                        CharSequence value = clipboard.getPrimaryClip().getItemAt(0).getText();
                        parse(value == null ? null : value.toString());
                    } else if (index == 1) {
                        AndroidUtilities.addToClipboard(AyuFilterCodec.encode(AyuMessageFilters.get(currentAccount).rules));
                    } else {
                        Intent intent = new Intent(index == 2 ? Intent.ACTION_OPEN_DOCUMENT : Intent.ACTION_CREATE_DOCUMENT);
                        intent.addCategory(Intent.CATEGORY_OPENABLE);
                        intent.putExtra(Intent.EXTRA_LOCAL_ONLY, true);
                        intent.setType("text/plain");
                        transferUser = UserConfig.getInstance(currentAccount).getClientUserId();
                        if (index == 3) {
                            pendingExport = AyuFilterCodec.encode(AyuMessageFilters.get(currentAccount).rules);
                            intent.putExtra(Intent.EXTRA_TITLE, "hqgram-filters.txt");
                        }
                        try { startActivityForResult(intent, index == 2 ? IMPORT : EXPORT); }
                        catch (Exception failure) { error(); }
                    }
                }).create());
    }
    @Override public void onActivityResultFragment(int requestCode, int resultCode, Intent data) {
        if (requestCode != IMPORT && requestCode != EXPORT) { super.onActivityResultFragment(requestCode, resultCode, data); return; }
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) return;
        if (UserConfig.getInstance(currentAccount).getClientUserId() != transferUser) return;
        Uri uri = data.getData();
        String export = pendingExport;
        long user = transferUser;
        Context context = getParentActivity();
        Utilities.globalQueue.postRunnable(() -> {
            try {
                if (requestCode == EXPORT) {
                    if (export == null) throw new IllegalArgumentException();
                    try (OutputStream out = context.getContentResolver().openOutputStream(uri, "wt")) {
                        if (out == null) throw new IllegalArgumentException();
                        out.write(export.getBytes(StandardCharsets.UTF_8));
                    }
                } else {
                    String text;
                    try (InputStream in = context.getContentResolver().openInputStream(uri); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                        if (in == null) throw new IllegalArgumentException();
                        byte[] buffer = new byte[4096]; int count;
                        while ((count = in.read(buffer)) != -1) {
                            if (out.size() + count > AyuFilterCodec.MAX_BYTES) throw new IllegalArgumentException();
                            out.write(buffer, 0, count);
                        }
                        text = new String(out.toByteArray(), StandardCharsets.UTF_8);
                    }
                    AndroidUtilities.runOnUIThread(() -> { if (UserConfig.getInstance(currentAccount).getClientUserId() == user) parse(text); });
                }
            } catch (Exception failure) { AndroidUtilities.runOnUIThread(this::error); }
        });
    }
    private void parse(String text) {
        final List<AyuFilterRule> rules;
        try { rules = AyuFilterCodec.decode(text); } catch (IllegalArgumentException failure) { error(); return; }
        long user = UserConfig.getInstance(currentAccount).getClientUserId();
        if (getParentActivity() == null) return;
        showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider())
                .setTitle(getString(R.string.AyuFilters)).setMessage(getString(R.string.AyuFilterImportConfirm))
                .setPositiveButton(getString(R.string.Import), (dialog, which) -> {
                    if (UserConfig.getInstance(currentAccount).getClientUserId() != user) return;
                    AyuMessageFilters.save(currentAccount, rules); refresh();
                }).setNegativeButton(getString(R.string.Cancel), null).create());
    }
    private void error() {
        if (getParentActivity() != null) showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider())
                .setTitle(getString(R.string.AyuFilters)).setMessage(getString(R.string.AyuFilterTransferError))
                .setPositiveButton(getString(R.string.OK), null).create());
    }
}
