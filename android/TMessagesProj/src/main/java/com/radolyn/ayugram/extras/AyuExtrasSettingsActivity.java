/* AyuGram display settings using Telegram components, GNU GPL version 3 or later. */
package com.radolyn.ayugram.extras;

import android.view.View;
import java.util.ArrayList;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.Components.AlertsCreator;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import com.radolyn.ayugram.ui.AyuSettingsPage;
import static org.telegram.messenger.LocaleController.getString;

public final class AyuExtrasSettingsActivity extends AyuSettingsPage {
    private static final int DELETED_TEXT = 100;
    private static final int EDITED_TEXT = 101;
    @Override protected CharSequence getTitle() { return getString(R.string.AyuExtrasTitle); }
    @Override protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asHeader(getString(R.string.AyuExtrasTitle)));
        for (AyuExtrasConfig.Option option : AyuExtrasConfig.Option.values()) {
            if (option == AyuExtrasConfig.Option.DELETED_MARK) continue;
            items.add(UItem.asCheck(option.ordinal() + 1, getString(option.label)).setChecked(option.get(currentAccount)));
        }
        items.add(UItem.asButton(DELETED_TEXT, getString(R.string.AyuExtraDeletedText), getString(AyuExtrasConfig.deletedIcon(currentAccount) ? R.string.AyuDeletedTrashIcon : R.string.AyuDeletedOwnText)));
        items.add(UItem.asButton(EDITED_TEXT, getString(R.string.AyuExtraEditedText), AyuExtrasConfig.editedMark(currentAccount)));
        items.add(UItem.asShadow(getString(R.string.AyuExtrasInfo)));
    }
    @Override protected void onClick(UItem item, View view, int position, float x, float y) {
        AyuExtrasConfig.Option[] options = AyuExtrasConfig.Option.values();
        if (item.id > 0 && item.id <= options.length) {
            options[item.id - 1].toggle(currentAccount);
            listView.adapter.update(true);
        } else if (item.id == DELETED_TEXT) {
            showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider())
                    .setTitle(getString(R.string.AyuExtraDeletedText))
                    .setItems(new CharSequence[]{getString(R.string.AyuDeletedTrashIcon), getString(R.string.AyuDeletedOwnText)}, (dialog, selected) -> {
                        if (selected == 0) {
                            AyuExtrasConfig.useDeletedIcon(currentAccount, true);
                            listView.adapter.update(true);
                        } else editMark(true);
                    }).setNegativeButton(getString(R.string.Cancel), null).create());
        } else if (item.id == EDITED_TEXT) editMark(false);
    }
    private void editMark(boolean deleted) {
            AlertsCreator.createSimpleTextInputAlert(getParentActivity(), this,
                    getString(deleted ? R.string.AyuExtraDeletedText : R.string.AyuExtraEditedText),
                    getString(R.string.AyuExtraMarkInfo), null, deleted ? AyuExtrasConfig.savedDeletedMark(currentAccount) : AyuExtrasConfig.editedMark(currentAccount), 64,
                    getString(R.string.Save), getResourceProvider(), text -> {
                        AyuExtrasConfig.setMark(currentAccount, deleted, text);
                        if (deleted) AyuExtrasConfig.useDeletedIcon(currentAccount, false);
                        listView.adapter.update(true);
                    });
    }
    @Override protected boolean onLongClick(UItem item, View view, int position, float x, float y) { return false; }
}
