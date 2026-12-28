package com.radolyn.ayugram.rotation;

import android.text.SpannableString;
import android.view.*;
import android.widget.Toast;
import com.radolyn.ayugram.ui.AyuSettingsPage;
import org.telegram.messenger.*;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_stars;
import org.telegram.ui.ActionBar.*;
import org.telegram.ui.Components.*;
import org.telegram.ui.SelectAnimatedEmojiDialog;
import java.util.ArrayList;
import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.getString;

public final class RotationSettings extends AyuSettingsPage {
    private long owner;
    private SelectAnimatedEmojiDialog.SelectAnimatedEmojiDialogWindow popup;

    @Override public boolean onFragmentCreate() {
        owner = getUserConfig().getClientUserId();
        Rotation.watch(this,true);
        return super.onFragmentCreate();
    }

    @Override public void onFragmentDestroy() {
        Rotation.watch(this,false);
        if (popup != null) popup.dismiss();
        super.onFragmentDestroy();
    }

    void refresh() { if (listView != null && listView.adapter != null) listView.adapter.update(true); }

    @Override protected CharSequence getTitle() { return getString(R.string.HqRotation); }
    @Override protected void fillItems(ArrayList<UItem> items,UniversalAdapter adapter) {
        section(items,false);
        section(items,true);
    }

    private void section(ArrayList<UItem> items,boolean emoji) {
        items.add(UItem.asHeader(getString(emoji ? R.string.HqEmojiStatus : R.string.HqBio)));
        if (emoji && !getUserConfig().isPremium()) {
            items.add(UItem.asShadow(getString(R.string.HqRotatePremium)));
            return;
        }
        Rotation.State s = Rotation.state(owner,emoji);
        int base = emoji ? 100000 : 0;
        items.add(UItem.asCheck(base+1,getString(R.string.HqRotateOn)).setChecked(s.active));
        items.add(UItem.asButton(base+2,getString(R.string.HqRotateInterval),LocaleController.formatTTLString((int)s.delay())));
        items.add(UItem.asCheck(base+3,getString(R.string.HqRotateRandom)).setChecked(s.random));
        for (int i=0;i<s.values.size();i++) {
            String value = s.values.get(i);
            CharSequence line = value;
            if (emoji) {
                SpannableString span = new SpannableString("⭐  "+(i+1));
                span.setSpan(new AnimatedEmojiSpan(Long.parseLong(value.substring(1,value.indexOf('/'))),null),0,1,0);
                line = span;
            }
            items.add(UItem.asButton(base+10+i,line));
        }
        items.add(UItem.asButton(base+4,R.drawable.msg_add,getString(R.string.HqRotateAdd)));
        items.add(UItem.asShadow(getString(s.restore ? R.string.HqRotateRestore : s.notice != 0 ? s.notice : R.string.HqRotateInfo)));
    }

    @Override protected void onClick(UItem item,View view,int position,float x,float y) {
        if (owner == 0 || getUserConfig().getClientUserId() != owner) return;
        boolean emoji = item.id >= 100000;
        int n = item.id%100000;
        Rotation.State s = Rotation.state(owner,emoji);
        if (s.restore) return;
        if (n == 1) {
            String status = Rotation.status(getUserConfig().getCurrentUser().emoji_status);
            if (emoji && !s.active && status.startsWith("g")) {
                showDialog(new AlertDialog.Builder(getParentActivity()).setMessage(getString(R.string.HqRotateGift))
                    .setPositiveButton(getString(R.string.OK),(d,i) -> Rotation.toggle(currentAccount,owner,true,status))
                    .setNegativeButton(getString(R.string.Cancel),null).create());
            } else Rotation.toggle(currentAccount,owner,emoji,null);
        } else if (n == 2) {
            String[] intervals = new String[RotationPolicy.intervals.length];
            for (int i=0;i<intervals.length;i++) intervals[i]=LocaleController.formatTTLString(RotationPolicy.interval(i));
            showDialog(new AlertDialog.Builder(getParentActivity()).setTitle(getString(R.string.HqRotateInterval))
                .setItems(intervals,(d,i) -> {
                    s.interval = i;
                    s.backoff = 0;
                    Rotation.reschedule(currentAccount,owner,emoji);
                }).create());
        } else if (n == 3) {
            s.random = !s.random;
            Rotation.save(currentAccount,owner,emoji);
        } else if (n == 4) {
            if (emoji) pick(view,s); else edit(s);
        } else if (n >= 10 && n-10 < s.values.size()) {
            showDialog(new AlertDialog.Builder(getParentActivity()).setMessage(getString(R.string.HqRotateRemove))
                .setPositiveButton(getString(R.string.Remove),(d,i) -> {
                    s.values.remove(n-10);
                    if (s.position >= n-10) s.position--;
                    if (s.active && s.values.isEmpty()) Rotation.toggle(currentAccount,owner,emoji,null);
                    else Rotation.save(currentAccount,owner,emoji);
                }).setNegativeButton(getString(R.string.Cancel),null).create());
        }
    }

    private void edit(Rotation.State s) {
        EditTextBoldCursor edit = new EditTextBoldCursor(getContext());
        edit.setTextColor(getThemedColor(Theme.key_dialogTextBlack));
        edit.setPadding(dp(24),dp(8),dp(24),dp(8));
        edit.setSingleLine(true);
        int limit = getMessagesController().getAboutLimit();
        edit.setFilters(new android.text.InputFilter[]{new CodepointsLengthInputFilter(limit)});
        edit.setHint(LocaleController.formatString(R.string.HqRotateLimit,limit));
        edit.setHintTextColor(getThemedColor(Theme.key_dialogTextHint));
        showDialog(new AlertDialog.Builder(getParentActivity()).setTitle(getString(R.string.HqBio))
            .setView(edit).setPositiveButton(getString(R.string.HqRotateAdd),(d,i) -> {
                String value = edit.getText().toString().trim().replace('\n',' ');
                if (value.isEmpty() || value.codePointCount(0,value.length()) > limit) {
                    Toast.makeText(getContext(),LocaleController.formatString(R.string.HqRotateLimit,limit),Toast.LENGTH_LONG).show();
                    return;
                }
                s.values.add(value);
                Rotation.save(currentAccount,owner,false);
            }).setNegativeButton(getString(R.string.Cancel),null).create());
        edit.requestFocus();
        AndroidUtilities.showKeyboard(edit);
    }

    private void pick(View anchor,Rotation.State s) {
        SelectAnimatedEmojiDialog panel = new SelectAnimatedEmojiDialog(this,getContext(),true,dp(22),
                SelectAnimatedEmojiDialog.TYPE_EMOJI_STATUS,getResourceProvider()) {
            @Override protected void onEmojiSelected(View view,Long id,TLRPC.Document document,TL_stars.TL_starGiftUnique gift,Integer until) {
                if (id != null && gift == null && owner == getUserConfig().getClientUserId()) {
                    String value = "e"+id+"/0";
                    if (!s.values.contains(value)) s.values.add(value);
                    Rotation.save(currentAccount,owner,true);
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