/* HQGram local filter editor, GNU GPL version 3 or later. */
package com.radolyn.ayugram.filters;

import android.os.Bundle;
import android.view.View;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.Components.AlertsCreator;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import com.radolyn.ayugram.ui.AyuSettingsPage;
import org.telegram.ui.DialogsActivity;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.UUID;
import static org.telegram.messenger.LocaleController.getString;

final class AyuFilterEditorActivity extends AyuSettingsPage {
    private final String id;
    private final boolean existing;
    private String name = "", expression = "";
    private long dialogId;
    private boolean sensitive, enabled = true;
    private final HashSet<Long> excluded = new HashSet<>();

    AyuFilterEditorActivity(int account, long dialogId, AyuFilterRule rule) {
        currentAccount = account;
        this.dialogId = dialogId;
        existing = rule != null;
        id = rule == null ? UUID.randomUUID().toString() : rule.id;
        if (rule != null) {
            name = rule.name; expression = rule.expression; this.dialogId = rule.dialogId;
            sensitive = rule.caseSensitive; enabled = rule.enabled; excluded.addAll(rule.excludedDialogs);
        }
    }
    @Override protected CharSequence getTitle() { return getString(R.string.AyuFilters); }
    private void refresh() { if (listView != null && listView.adapter != null) listView.adapter.update(true); }
    @Override protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asButton(1, getString(R.string.AyuFilterName), name));
        items.add(UItem.asButton(2, getString(R.string.AyuFilterExpression), expression));
        items.add(UItem.asButton(3, getString(R.string.AyuFilterDialog), dialogId == 0 ? getString(R.string.AyuFilterAll) : Long.toString(dialogId)));
        items.add(UItem.asCheck(4, getString(R.string.AyuFilterCase)).setChecked(sensitive));
        items.add(UItem.asButton(5, getString(R.string.AyuFilterExclusions), exclusionText()));
        items.add(UItem.asCheck(6, getString(R.string.AyuFilterEnabled)).setChecked(enabled));
        items.add(UItem.asButton(7, R.drawable.msg_check_s, getString(R.string.Save)));
        if (existing) items.add(UItem.asButton(8, R.drawable.msg_delete, getString(R.string.Delete)).red());
        items.add(UItem.asShadow(getString(R.string.AyuFiltersInfo)));
    }
    private String exclusionText() {
        ArrayList<Long> ids = new ArrayList<>(excluded); java.util.Collections.sort(ids);
        StringBuilder text = new StringBuilder();
        for (Long did : ids) { if (text.length() != 0) text.append(", "); text.append(did); }
        return text.toString();
    }
    private void input(int title, String value, int limit, java.util.function.Consumer<String> done) {
        AlertsCreator.createSimpleTextInputAlert(getParentActivity(), this, getString(title), null, getString(title), value, limit,
                getString(R.string.Save), getResourceProvider(), text -> { done.accept(text); refresh(); });
    }
    @Override protected void onClick(UItem item, View view, int position, float x, float y) {
        switch (item.id) {
            case 1: input(R.string.AyuFilterName, name, 80, text -> name = text); break;
            case 2: input(R.string.AyuFilterExpression, expression, AyuRegex.MAX_EXPRESSION, text -> expression = text); break;
            case 3: chooseScope(); break;
            case 4: sensitive = !sensitive; refresh(); break;
            case 5: input(R.string.AyuFilterExclusions, exclusionText(), 2200, text -> {
                try {
                    HashSet<Long> parsed = new HashSet<>();
                    if (!text.trim().isEmpty()) for (String id : text.split(",")) parsed.add(Long.parseLong(id.trim()));
                    if (parsed.size() > 100) throw new IllegalArgumentException();
                    excluded.clear(); excluded.addAll(parsed);
                } catch (IllegalArgumentException error) { invalid(); }
            }); break;
            case 6: enabled = !enabled; refresh(); break;
            case 7: save(); break;
            case 8:
                showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider()).setTitle(getString(R.string.Delete))
                        .setMessage(name.isEmpty() ? expression : name).setNegativeButton(getString(R.string.Cancel), null)
                        .setPositiveButton(getString(R.string.Delete), (dialog, which) -> {
                            ArrayList<AyuFilterRule> rules = new ArrayList<>(AyuMessageFilters.get(currentAccount).rules);
                            rules.removeIf(rule -> rule.id.equals(id)); AyuMessageFilters.save(currentAccount, rules); finishFragment();
                        }).create());
                break;
        }
    }
    private void chooseScope() {
        showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider()).setTitle(getString(R.string.AyuFilterDialog))
                .setItems(new CharSequence[]{getString(R.string.AyuFilterAll), getString(R.string.AyuFilterChooseChat), getString(R.string.AyuFilterDialog)}, (dialog, which) -> {
                    if (which == 0) { dialogId = 0; refresh(); }
                    else if (which == 2) input(R.string.AyuFilterDialog, Long.toString(dialogId), 22, text -> {
                        try { dialogId = Long.parseLong(text.trim()); } catch (IllegalArgumentException error) { invalid(); }
                    });
                    else {
                        Bundle args = new Bundle(); args.putBoolean("onlySelect", true); args.putBoolean("checkCanWrite", false);
                        DialogsActivity picker = new DialogsActivity(args);
                        picker.setCurrentAccount(currentAccount);
                        picker.setDelegate((fragment, dids, message, param, notify, scheduleDate, scheduleRepeatPeriod, topicsFragment) -> {
                            if (!dids.isEmpty()) dialogId = dids.get(0).dialogId;
                            fragment.finishFragment(); refresh(); return true;
                        });
                        presentFragment(picker);
                    }
                }).create());
    }
    private void save() {
        if (AyuRegex.problem(expression, sensitive) != null) { invalid(); return; }
        try {
            AyuFilterRule next = new AyuFilterRule(id, name, expression, dialogId, sensitive, enabled, excluded);
            ArrayList<AyuFilterRule> rules = new ArrayList<>(AyuMessageFilters.get(currentAccount).rules);
            int index = -1;
            for (int i = 0; i < rules.size(); i++) if (rules.get(i).id.equals(id)) { index = i; break; }
            if (index >= 0) rules.set(index, next); else rules.add(next);
            AyuMessageFilters.save(currentAccount, rules); finishFragment();
        } catch (IllegalArgumentException error) { invalid(); }
    }
    private void invalid() {
        if (getParentActivity() != null) showDialog(new AlertDialog.Builder(getParentActivity(), getResourceProvider())
                .setTitle(getString(R.string.AyuFilters)).setMessage(getString(R.string.AyuFilterInvalid))
                .setPositiveButton(getString(R.string.OK), null).create());
    }
    @Override protected boolean onLongClick(UItem item, View view, int position, float x, float y) { return false; }
}
