package com.radolyn.ayugram;

import android.view.View;
import java.util.ArrayList;
import java.util.Locale;
import com.radolyn.ayugram.ui.AyuSettingsPage;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.TextCheckCell2;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import static org.telegram.messenger.LocaleController.getString;

public final class AyuGhostSettingsActivity extends AyuSettingsPage {
    private boolean expanded;
    private static final AyuConfig.Option[] OPTIONS = {AyuConfig.Option.READ, AyuConfig.Option.STORIES, AyuConfig.Option.ONLINE, AyuConfig.Option.TYPING};
    private static final int[] LABELS = {R.string.AyuGhostMessages, R.string.AyuGhostStoryViews, R.string.AyuGhostOnlineStatus, R.string.AyuGhostTypingStatus};

    @Override protected CharSequence getTitle() { return getString(R.string.AyuGhost); }
    @Override protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        int selected = 0;
        for (AyuConfig.Option option : OPTIONS) if (option.get(currentAccount)) selected++;
        items.add(UItem.asExpandableSwitch(1, getString(R.string.AyuGhost), String.format(Locale.US, "%d/4", selected))
                .setChecked(AyuConfig.enabled(currentAccount)).setCollapsed(!expanded)
                .setClickCallback(view -> { AyuConfig.toggle(currentAccount); refresh(); }));
        if (expanded) {
            for (int i = 0; i < OPTIONS.length; i++) {
                items.add(UItem.asRoundCheckbox(10 + i, getString(LABELS[i])).setPad(1)
                        .setChecked(OPTIONS[i].get(currentAccount)).setLocked(OPTIONS[i].locked(currentAccount)));
            }
            items.add(UItem.asShadow(getString(R.string.AyuGhostLockHelp)));
        }
        items.add(UItem.asShadow(getString(R.string.AyuGhostInfo)));
        items.add(UItem.asButton(24, getString(R.string.HqChats), String.valueOf(com.radolyn.ayugram.ghost.AyuExclusions.peers(currentAccount).size())));
        items.add(multilineOption(20, AyuConfig.Option.ACTION, R.string.AyuReadOnActionTitle, R.string.AyuReadOnActionHelp));
        items.add(UItem.asCheck(21, getString(R.string.AyuScheduled)).setChecked(AyuConfig.Option.SCHEDULED.get(currentAccount)));
        items.add(UItem.asShadow(getString(R.string.AyuGhostSendingHelp)));
        items.add(multilineOption(22, AyuConfig.Option.SUGGEST_GHOST, R.string.AyuSuggestGhostMode, R.string.AyuSuggestGhostHelp));
        items.add(multilineOption(23, AyuConfig.Option.DISPLAY_GHOST, R.string.AyuDisplayGhostStatus, R.string.AyuDisplayGhostHelp));
        items.add(UItem.asShadow(null));
    }
    private UItem multilineOption(int id, AyuConfig.Option option, int title, int help) {
        TextCheckCell2 cell = new TextCheckCell2(getContext(), getResourceProvider());
        cell.setTextAndValueAndCheck(getString(title), getString(help), option.get(currentAccount), true, true);
        cell.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector, getResourceProvider()), 2));
        cell.setOnClickListener(view -> { option.toggle(currentAccount); refresh(); });
        UItem item = UItem.asCustom(id, cell);
        item.intValue = LayoutHelper.WRAP_CONTENT;
        return item;
    }
    @Override public void onResume() { super.onResume(); refresh(); }
    private void refresh() { if (listView != null && listView.adapter != null) listView.adapter.update(true); }
    @Override protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == 1) { expanded = !expanded; refresh(); }
        else if (item.id >= 10 && item.id < 14) { OPTIONS[item.id - 10].toggle(currentAccount); refresh(); }
        else if (item.id == 24) {
            com.radolyn.ayugram.ghost.ChatGhostSettings page = new com.radolyn.ayugram.ghost.ChatGhostSettings();
            page.setCurrentAccount(currentAccount);
            presentFragment(page);
        }
        else if (item.id == 21) { AyuConfig.Option.SCHEDULED.toggle(currentAccount); refresh(); }
    }
    @Override protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        if (item.id < 10 || item.id >= 14) return false;
        OPTIONS[item.id - 10].toggleLock(currentAccount);
        view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
        refresh();
        return true;
    }
}
