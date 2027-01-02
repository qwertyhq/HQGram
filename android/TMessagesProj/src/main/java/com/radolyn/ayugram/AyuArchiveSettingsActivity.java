package com.radolyn.ayugram;

import android.view.View;
import java.util.ArrayList;
import com.radolyn.ayugram.messages.AyuMessagesController;
import com.radolyn.ayugram.messages.ArchivePolicy;
import com.radolyn.ayugram.messages.ArchiveTransfer;
import android.content.Intent;
import org.telegram.ui.Components.EditTextBoldCursor;
import com.radolyn.ayugram.ui.AyuArchiveActions;
import com.radolyn.ayugram.ui.AyuSettingsPage;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import static org.telegram.messenger.LocaleController.getString;

public final class AyuArchiveSettingsActivity extends AyuSettingsPage {
    private static final long GIB = 1024L * 1024 * 1024;
    private static final long[] LIMITS = {300L * 1024 * 1024, GIB, 2 * GIB, 5 * GIB, 16 * GIB, 0};
    private static final int[] LIMIT_LABELS = {R.string.AyuArchiveLimit300MB, R.string.AyuArchiveLimit1GB,
            R.string.AyuArchiveLimit2GB, R.string.AyuArchiveLimit5GB, R.string.AyuArchiveLimit16GB,
            R.string.AyuArchiveNoLimit};
    private Long archiveBytes;
    private int sizeRequest;
    private int limitRequest;
    @Override protected CharSequence getTitle() { return getString(R.string.AyuArchiveSection); }
    @Override public void onResume() { super.onResume(); refreshSize(); }
    @Override public void onFragmentDestroy() {
        clearSecret();
        ++sizeRequest;
        ++limitRequest;
        super.onFragmentDestroy();
    }
    private boolean sameAccount(int account, long userId) {
        return !isFinished && !isFinishing() && getParentActivity() != null && currentAccount == account
                && UserConfig.getInstance(account).getClientUserId() == userId;
    }
    private void refreshSize() {
        final int account = currentAccount, request = ++sizeRequest;
        final long userId = UserConfig.getInstance(account).getClientUserId();
        AyuMessagesController.archiveSize(account, bytes -> {
            if (request != sizeRequest || !sameAccount(account, userId)) return;
            archiveBytes = bytes;
            if (listView != null && listView.adapter != null) listView.adapter.update(true);
        });
    }
    private static String limitLabel(long limit) {
        for (int i = 0; i < LIMITS.length; i++) if (LIMITS[i] == limit) return getString(LIMIT_LABELS[i]);
        return AndroidUtilities.formatFileSize(limit);
    }
    @Override protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        long limit = AyuMessagesController.archiveLimit(currentAccount);
        String size = archiveBytes == null ? getString(R.string.Loading) : AndroidUtilities.formatFileSize(archiveBytes);
        if (archiveBytes != null && limit > 0) {
            size = LocaleController.formatString(R.string.AyuArchiveSizeOfLimit, size, limitLabel(limit));
        }
        items.add(UItem.asButton(10, R.drawable.msg_search, getString(R.string.HqFind)));
        items.add(UItem.asButton(11, getString(R.string.HqExport)));
        items.add(UItem.asButton(12, getString(R.string.HqImport)));
        items.add(UItem.asShadow(null));
        int[] types = {R.string.HqPrivate, R.string.HqGroups, R.string.HqChannels, R.string.HqBots};
        for (int i = 0; i < types.length; i++) items.add(UItem.asCheck(20 + i, getString(types[i])).setChecked(ArchivePolicy.enabled(currentAccount, i)));
        for (int i = 0; i < 2; i++) {
            long bytes = ArchivePolicy.limit(currentAccount, i == 0);
            items.add(UItem.asButton(30 + i, getString(i == 0 ? R.string.HqWifi : R.string.HqMobile),
                    bytes == 0 ? getString(R.string.HqCached) : AndroidUtilities.formatFileSize(bytes)));
        }
        items.add(UItem.asShadow(null));
        items.add(UItem.asCheck(1, getString(R.string.AyuKeepDeleted)).setChecked(AyuConfig.saveDeleted(currentAccount)));
        items.add(UItem.asCheck(2, getString(R.string.AyuKeepHistory)).setChecked(AyuConfig.saveHistory(currentAccount)));
        items.add(UItem.asButton(3, getString(R.string.AyuArchiveSize), size));
        items.add(UItem.asButton(5, getString(R.string.AyuArchiveLimit), limitLabel(limit)));
        items.add(UItem.asShadow(getString(R.string.AyuArchiveLimitHelp)));
        items.add(UItem.asButton(4, R.drawable.msg_delete, getString(R.string.AyuClearArchive)).red());
        items.add(UItem.asShadow(getString(R.string.AyuLocalInfo)));
    }
    @Override protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == 1 || item.id == 2) {
            (item.id == 1 ? AyuConfig.Option.DELETED : AyuConfig.Option.HISTORY).toggle(currentAccount);
            listView.adapter.update(true);
        } else if (item.id == 4) {
            AyuArchiveActions.confirm(this, R.string.AyuClearArchive, R.string.AyuClearArchiveInfo,
                    () -> AyuArchiveActions.purge(currentAccount, 0, null, this::refreshSize));
        } else if (item.id == 5) {
            chooseLimit();
        } else if (item.id == 10) {
            com.radolyn.ayugram.ui.ArchiveSearch.prompt(this, 0);
        } else if (item.id == 11 || item.id == 12) {
            password(item.id == 12);
        } else if (item.id >= 20 && item.id < 24) {
            ArchivePolicy.toggle(currentAccount, item.id - 20);
            listView.adapter.update(true);
        } else if (item.id == 30 || item.id == 31) {
            boolean wifi = item.id == 30;
            long[] sizes = {0, 1L << 20, 10L << 20, 50L << 20, 100L << 20, GIB, 4 * GIB};
            CharSequence[] labels = new CharSequence[sizes.length];
            labels[0] = getString(R.string.HqCached);
            for (int i = 1; i < sizes.length; i++) labels[i] = AndroidUtilities.formatFileSize(sizes[i]);
            showDialog(new AlertDialog.Builder(getContext(), getResourceProvider()).setTitle(getString(wifi ? R.string.HqWifi : R.string.HqMobile))
                    .setItems(labels, (d, i) -> {
                        ArchivePolicy.limit(currentAccount, wifi, sizes[i]);
                        listView.adapter.update(true);
                    }).create());
        }
    }
    private char[] secret;
    private long owner;
    private boolean withMedia;
    private void password(boolean importing) {
        EditTextBoldCursor input = new EditTextBoldCursor(getContext());
        input.setSingleLine(true);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setHint(getString(R.string.HqPassword));
        input.setTextColor(getThemedColor(org.telegram.ui.ActionBar.Theme.key_dialogTextBlack));
        input.setHintTextColor(getThemedColor(org.telegram.ui.ActionBar.Theme.key_dialogTextHint));
        input.setPadding(AndroidUtilities.dp(24), 0, AndroidUtilities.dp(24), 0);
        showDialog(new AlertDialog.Builder(getContext(), getResourceProvider())
                .setTitle(getString(importing ? R.string.HqImport : R.string.HqExport))
                .setMessage(getString(R.string.HqPasswordWhy)).setView(input)
                .setNegativeButton(getString(R.string.Cancel), null)
                .setPositiveButton(getString(R.string.Next), (d, w) -> {
                    secret = input.getText().toString().toCharArray();
                    input.setText("");
                    owner = UserConfig.getInstance(currentAccount).getClientUserId();
                    if (importing) picker(true, false);
                    else AndroidUtilities.runOnUIThread(() -> showDialog(new AlertDialog.Builder(getContext(), getResourceProvider())
                            .setItems(new CharSequence[]{getString(R.string.HqMedia), getString(R.string.HqTextOnly)},
                                    (dialog, index) -> picker(false, index == 0)).create()));
                }).create());
    }
    private void picker(boolean importing, boolean media) {
        withMedia = media;
        Intent intent = new Intent(importing ? Intent.ACTION_OPEN_DOCUMENT : Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType(importing ? "*/*" : "application/octet-stream");
        if (!importing) intent.putExtra(Intent.EXTRA_TITLE, "HQGram.hqb");
        try { startActivityForResult(intent, importing ? 7401 : 7402); }
        catch (Exception e) { clearSecret(); toast(R.string.HqBackupError); }
    }
    private void toast(int id) {
        android.widget.Toast.makeText(getContext(), getString(id), android.widget.Toast.LENGTH_LONG).show();
    }
    private void clearSecret() {
        if (secret != null) java.util.Arrays.fill(secret, (char)0);
        secret = null;
    }
    @Override public void onActivityResultFragment(int request, int result, Intent data) {
        if (request != 7401 && request != 7402) { super.onActivityResultFragment(request, result, data); return; }
        if (result != android.app.Activity.RESULT_OK || data == null || data.getData() == null
                || secret == null || !sameAccount(currentAccount, owner)) { clearSecret(); return; }
        ArchiveTransfer transfer = new ArchiveTransfer(currentAccount);
        AlertDialog status = new AlertDialog.Builder(getContext(), getResourceProvider())
                .setTitle(getString(request == 7401 ? R.string.HqImport : R.string.HqExport))
                .setMessage(getString(R.string.Loading)).setNegativeButton(getString(R.string.Cancel), (d, w) -> transfer.cancel()).create();
        status.setOnCancelListener(d -> transfer.cancel());
        showDialog(status);
        long user = owner;
        transfer.run(data.getData(), request == 7401, withMedia, secret,
                n -> AndroidUtilities.runOnUIThread(() -> status.setMessage(AndroidUtilities.formatFileSize(n))),
                ok -> AndroidUtilities.runOnUIThread(() -> {
                    status.dismiss();
                    if (sameAccount(currentAccount, user)) {
                        String text = !ok ? getString(R.string.HqBackupError) : transfer.skippedChats() > 0
                                ? org.telegram.messenger.LocaleController.formatString(R.string.HqLockSkipped, transfer.skippedChats()) : getString(R.string.HqBackupDone);
                        if (ok && transfer.omitted() > 0) text += "\n" + org.telegram.messenger.LocaleController.formatString(R.string.HqBackupOmitted, transfer.omitted());
                        android.widget.Toast.makeText(getContext(), text, android.widget.Toast.LENGTH_LONG).show();
                        refreshSize();
                    }
                }));
        secret = null;
    }
    private void chooseLimit() {
        if (getParentActivity() == null) return;
        final int account = currentAccount, request = ++limitRequest;
        final long userId = UserConfig.getInstance(account).getClientUserId();
        final long previous = AyuMessagesController.archiveLimit(account);
        CharSequence[] labels = new CharSequence[LIMIT_LABELS.length];
        for (int i = 0; i < labels.length; i++) labels[i] = getString(LIMIT_LABELS[i]);
        showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider())
                .setTitle(getString(R.string.AyuArchiveLimit))
                .setItems(labels, (dialog, selected) -> {
                    if (selected < 0 || selected >= LIMITS.length) return;
                    long limit = LIMITS[selected];
                    if (limit == previous || !sameAccount(account, userId) || request != limitRequest) return;
                    AyuMessagesController.previewLimit(account, limit, freed -> {
                        if (!sameAccount(account, userId) || !isLastFragment() || request != limitRequest
                                || AyuMessagesController.archiveLimit(account) != previous) return;
                        Runnable apply = () -> {
                            if (!sameAccount(account, userId) || !isLastFragment() || request != limitRequest
                                    || AyuMessagesController.archiveLimit(account) != previous) return;
                            AyuMessagesController.setArchiveLimit(account, limit, () -> {
                                if (sameAccount(account, userId)) refreshSize();
                            });
                        };
                        if (freed < 0) apply.run();
                        else showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider())
                                .setTitle(getString(R.string.AyuArchiveLimitConfirm))
                                .setMessage(LocaleController.formatString(R.string.AyuArchiveLimitConfirmInfo,
                                        limitLabel(limit), AndroidUtilities.formatFileSize(freed)))
                                .setNegativeButton(getString(R.string.Cancel), null)
                                .setPositiveButton(getString(R.string.Apply), (confirmation, which) -> apply.run())
                                .create());
                    });
                })
                .setNegativeButton(getString(R.string.Cancel), null)
                .create());
    }
    @Override protected boolean onLongClick(UItem item, View view, int position, float x, float y) { return false; }
}
