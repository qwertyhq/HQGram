package com.radolyn.ayugram.rotation;

import android.view.*;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.radolyn.ayugram.rotation.RotationSchedule.Entry;
import com.radolyn.ayugram.ui.AyuSettingsPage;
import org.telegram.messenger.*;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_stars;
import org.telegram.ui.ActionBar.*;
import org.telegram.ui.Business.OpeningHoursActivity.Period;
import org.telegram.ui.Cells.*;
import org.telegram.ui.Components.*;
import org.telegram.ui.SelectAnimatedEmojiDialog;
import java.util.ArrayList;
import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.getString;

final class RotationEditor extends AyuSettingsPage {
    private final long owner;
    private final boolean emoji;
    private final Entry original, draft;
    private int index;
    private EditTextSettingsCell bio;
    private SelectAnimatedEmojiDialog.SelectAnimatedEmojiDialogWindow popup;
    private int error;

    RotationEditor(long owner, boolean emoji, Entry original) {
        this.owner = owner;
        this.emoji = emoji;
        this.original = original;
        Rotation.State s = Rotation.state(owner,emoji);
        index = original == null ? s.entries.size() : s.entries.indexOf(original);
        draft = original == null ? new Entry("",10800) : new Entry(original);
        if (original == null) draft.timed = s.scheduled;
    }

    @Override public void onFragmentDestroy() {
        if (popup != null) popup.dismiss();
        super.onFragmentDestroy();
    }

    @Override protected CharSequence getTitle() {
        return getString(emoji ? R.string.HqEmojiStatus : R.string.HqBio);
    }

    private void update(int message) {
        error = message;
        listView.adapter.update(false);
    }

    @Override protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        Rotation.State s = Rotation.state(owner,emoji);
        if (emoji) {
            TextDetailSettingsCell cell = new TextDetailSettingsCell(getContext());
            cell.setTextAndValue(getString(R.string.HqRotatePick),getString(R.string.HqEmojiStatus),false);
            if (!draft.value.isEmpty()) RotationSettings.icon(cell.getTextView(),draft.value);
            cell.setOnClickListener(this::pick);
            items.add(UItem.asCustom(cell));
        } else {
            if (bio == null || bio.getContext() != getContext()) {
                if (bio != null) draft.value = bio.getText();
                bio = new EditTextSettingsCell(getContext());
                bio.setTextAndHint(draft.value,getString(R.string.HqBio),false);
            }
            items.add(UItem.asCustom(bio));
        }
        if (error == R.string.HqRotateLimit) items.add(UItem.asShadow(LocaleController.formatString(error,getMessagesController().getAboutLimit())).red());
        if (error == R.string.HqRotatePick) items.add(UItem.asShadow(getString(error)).red());
        if (s.scheduled) {
            items.add(UItem.asCheck(1,getString(R.string.HqRotateSet)).setChecked(draft.timed));
            if (draft.timed) {
                items.add(UItem.asButton(2,getString(R.string.HqRotateStart),Period.timeToString(draft.start)));
                items.add(UItem.asButton(3,getString(R.string.HqRotateEnd),Period.timeToString(draft.end)));
                if (draft.start == draft.end) items.add(UItem.asShadow(getString(R.string.HqRotateFull)));
                if (error == R.string.HqRotateShort) items.add(UItem.asShadow(getString(error)).red());
                items.add(UItem.asHeader(getString(R.string.HqRotateDays)));
                items.add(UItem.asCustom(days()));
                if (error == R.string.HqRotateDayError) items.add(UItem.asShadow(getString(error)).red());
            }
        } else {
            items.add(UItem.asButton(4,getString(R.string.HqRotateInterval),RotationSettings.duration(draft.duration)));
        }
        items.add(UItem.asShadow(null));
        if (index > 0) items.add(UItem.asButton(5,getString(R.string.HqRotateUp),String.valueOf(index+1)));
        if (index < s.entries.size()-(original == null ? 0 : 1))
            items.add(UItem.asButton(6,getString(R.string.HqRotateDown),String.valueOf(index+1)));
        if (original != null) items.add(UItem.asButton(7,getString(R.string.Delete)).red());
        items.add(UItem.asButton(8,getString(R.string.Save)));
        items.add(UItem.asButton(9,getString(R.string.Cancel)));
    }

    private View days() {
        LinearLayout row = new LinearLayout(getContext());
        row.setPadding(dp(6),dp(6),dp(6),dp(12));
        for (int i=0; i<7; i++) {
            int bit = 1<<i;
            boolean selected = (draft.days & bit) != 0;
            TextView chip = new TextView(getContext());
            chip.setGravity(Gravity.CENTER);
            chip.setText(RotationSettings.day(i));
            chip.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP,13);
            chip.setSelected(selected);
            chip.setTextColor(getThemedColor(selected ? Theme.key_featuredStickers_buttonText : Theme.key_windowBackgroundWhiteBlackText));
            chip.setBackground(Theme.createRoundRectDrawable(dp(18),getThemedColor(selected ? Theme.key_featuredStickers_addButton : Theme.key_windowBackgroundGray)));
            chip.setOnClickListener(v -> {
                draft.days ^= bit;
                update(draft.days == 0 ? R.string.HqRotateDayError : 0);
            });
            row.addView(chip,LayoutHelper.createLinear(0,36,1f,2,0,2,0));
        }
        return row;
    }

    @Override protected void onClick(UItem item, View view, int position, float x, float y) {
        switch (item.id) {
            case 1 -> { draft.timed = !draft.timed; update(0); }
            case 2,3 -> {
                boolean start = item.id == 2;
                AlertsCreator.createTimePickerDialog(getContext(),getString(start ? R.string.HqRotateStart : R.string.HqRotateEnd),
                        start ? draft.start : draft.end,0,1439,time -> {
                            if (start) draft.start = time; else draft.end = time;
                            update(draft.minutes()<30 ? R.string.HqRotateShort : 0);
                        });
            }
            case 4 -> presets();
            case 5 -> { index--; update(0); }
            case 6 -> { index++; update(0); }
            case 7 -> showDialog(new AlertDialog.Builder(getParentActivity()).setMessage(getString(R.string.HqRotateRemove))
                    .setPositiveButton(getString(R.string.Delete),(d,i) -> save(true))
                    .setNegativeButton(getString(R.string.Cancel),null).create());
            case 8 -> save(false);
            case 9 -> finishFragment();
        }
    }

    private void save(boolean delete) {
        if (owner == 0 || getUserConfig().getClientUserId()!=owner) return;
        Rotation.State s = Rotation.state(owner,emoji);
        if (s.restore || original == null && s.entries.size() >= RotationSchedule.LIMIT
                || original != null && !s.entries.contains(original)) return;
        if (!delete) {
            if (!emoji) draft.value = bio.getText().trim().replace('\n',' ');
            if (draft.value.isEmpty() || !emoji && draft.value.codePointCount(0,draft.value.length()) > getMessagesController().getAboutLimit()) {
                update(emoji ? R.string.HqRotatePick : R.string.HqRotateLimit);
                return;
            }
            if (draft.timed && draft.minutes()<30) { update(R.string.HqRotateShort); return; }
            if (draft.timed && draft.days == 0) { update(R.string.HqRotateDayError); return; }
        }
        Entry current = s.position < 0 ? null : s.entries.get(s.position);
        boolean showing = current != null && current == original;
        if (original != null) s.entries.remove(original);
        if (!delete) s.entries.add(index,draft);
        if (showing && delete) s.position = -1;
        else s.position = s.entries.indexOf(showing ? draft : current);
        Rotation.changed(currentAccount,owner,emoji,showing);
        finishFragment();
    }

    private void presets() {
        int[] values = {1800,3600,10800,21600,43200,86400};
        String[] names = new String[values.length+1];
        for (int i=0;i<values.length;i++) names[i]=RotationSettings.duration(values[i]);
        names[values.length]=getString(R.string.HqRotateCustom);
        showDialog(new AlertDialog.Builder(getParentActivity()).setTitle(getString(R.string.HqRotateInterval))
                .setItems(names,(d,i) -> {
                    if (i == values.length) AndroidUtilities.runOnUIThread(this::custom);
                    else { draft.duration = values[i]; update(0); }
                }).create());
    }

    private void custom() {
        LinearLayout box = new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row = new LinearLayout(getContext());
        NumberPicker hours = picker(row,168,draft.duration/3600,R.string.HqRotateHours);
        NumberPicker minutes = picker(row,59,draft.duration/60%60,R.string.HqRotateMinutes);
        box.addView(row);
        TextView hint = new TextView(getContext());
        hint.setGravity(Gravity.CENTER);
        hint.setText(getString(R.string.HqRotateRange));
        hint.setTextColor(getThemedColor(Theme.key_dialogTextGray));
        box.addView(hint);
        AlertDialog dialog = new AlertDialog.Builder(getParentActivity()).setView(box)
                .setPositiveButton(getString(R.string.OK),null).setNegativeButton(getString(R.string.Cancel),null).create();
        showDialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            int seconds = hours.getValue()*3600+minutes.getValue()*60;
            if (seconds<1800 || seconds>604800) {
                hint.setTextColor(getThemedColor(Theme.key_text_RedRegular));
                return;
            }
            draft.duration = seconds;
            dialog.dismiss();
            update(0);
        });
    }

    private NumberPicker picker(LinearLayout row,int max,int value,int title) {
        LinearLayout column = new LinearLayout(getContext());
        column.setOrientation(LinearLayout.VERTICAL);
        TextView label = new TextView(getContext());
        label.setGravity(Gravity.CENTER);
        label.setText(getString(title));
        label.setTextColor(getThemedColor(Theme.key_dialogTextBlack));
        column.addView(label,LayoutHelper.createLinear(-1,-2));
        NumberPicker picker = new NumberPicker(getContext());
        picker.setMinValue(0);
        picker.setMaxValue(max);
        picker.setValue(value);
        column.addView(picker,LayoutHelper.createLinear(-1,160));
        row.addView(column,LayoutHelper.createLinear(0,-2,1f));
        return picker;
    }

    private void pick(View anchor) {
        SelectAnimatedEmojiDialog panel = new SelectAnimatedEmojiDialog(this,getContext(),true,dp(22),
                SelectAnimatedEmojiDialog.TYPE_EMOJI_STATUS,getResourceProvider()) {
            @Override protected void onEmojiSelected(View view,Long id,TLRPC.Document document,TL_stars.TL_starGiftUnique gift,Integer until) {
                if (id != null && gift == null && owner == getUserConfig().getClientUserId()) {
                    String value = "e"+id+"/0";
                    draft.value = value;
                    update(0);
                }
                if (popup != null) popup.dismiss();
            }
        };
        popup = new SelectAnimatedEmojiDialog.SelectAnimatedEmojiDialogWindow(panel,LayoutHelper.WRAP_CONTENT,LayoutHelper.WRAP_CONTENT);
        popup.showAsDropDown(anchor,dp(8),0,Gravity.TOP);
        popup.dimBehind();
    }

    @Override protected boolean onLongClick(UItem item,View view,int position,float x,float y) { return false; }
}