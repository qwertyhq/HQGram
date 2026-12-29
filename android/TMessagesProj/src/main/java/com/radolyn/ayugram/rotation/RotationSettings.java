package com.radolyn.ayugram.rotation;

import android.view.View;
import android.widget.TextView;
import com.radolyn.ayugram.rotation.RotationSchedule.Entry;
import com.radolyn.ayugram.ui.AyuSettingsPage;
import org.telegram.messenger.*;
import org.telegram.ui.ActionBar.*;
import org.telegram.ui.Business.OpeningHoursActivity.Period;
import org.telegram.ui.Cells.TextDetailSettingsCell;
import org.telegram.ui.Components.*;
import java.time.*;
import java.time.format.TextStyle;
import java.util.ArrayList;
import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.*;

public final class RotationSettings extends AyuSettingsPage {
    private long owner;

    @Override public boolean onFragmentCreate() {
        owner = getUserConfig().getClientUserId();
        Rotation.watch(this,true);
        return super.onFragmentCreate();
    }

    @Override public void onFragmentDestroy() {
        Rotation.watch(this,false);
        super.onFragmentDestroy();
    }

    void refresh() { if (listView != null && listView.adapter != null) listView.adapter.update(true); }

    @Override protected CharSequence getTitle() { return getString(R.string.HqRotation); }
    @Override protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        section(items,false);
        section(items,true);
        items.add(UItem.asShadow(getString(R.string.HqRotateInfo)));
    }

    static String duration(int seconds) {
        if (seconds % 86400 == 0 || seconds < 3600) return formatTTLString(seconds);
        return formatPluralString("Hours",seconds/3600)
                + (seconds%3600 == 0 ? "" : " "+formatTTLString(seconds%3600));
    }

    static String day(int index) {
        String name = DayOfWeek.of(index+1).getDisplayName(TextStyle.SHORT,LocaleController.getInstance().getCurrentLocale());
        return Character.toUpperCase(name.charAt(0))+name.substring(1).replace(".","");
    }

    private static String slot(Entry entry) {
        if (!entry.timed) return getString(R.string.HqRotateSet);
        StringBuilder days = new StringBuilder();
        if (entry.days == RotationSchedule.ALL) days.append(getString(R.string.HqRotateAll));
        else for (int i=0; i<7; i++) {
            if ((entry.days & (1<<i)) == 0) continue;
            if (days.length()>0) days.append(", ");
            days.append(day(i));
            int first = i;
            while (i<6 && (entry.days & (2<<i)) != 0) i++;
            if (i>first) days.append("–").append(day(i));
        }
        return days+", "+Period.timeToString(entry.start)+"–"+Period.timeToString(entry.end);
    }

    private static String time(long seconds) {
        ZonedDateTime t = Instant.ofEpochSecond(seconds).atZone(ZoneId.systemDefault());
        return (t.toLocalDate().equals(LocalDate.now()) ? "" : day(t.getDayOfWeek().getValue()-1)+" ")
                +Period.timeToString(t.getHour()*60+t.getMinute());
    }

    private static String label(Entry entry, boolean emoji, int index) {
        if (emoji) return "#"+(index+1);
        int count = entry.value.codePointCount(0,entry.value.length());
        return count <= 16 ? entry.value : entry.value.substring(0,entry.value.offsetByCodePoints(0,15))+"…";
    }

    private String status(Rotation.State s, boolean emoji) {
        long now = System.currentTimeMillis()/1000;
        if (!s.active) return getString(s.notice != 0 ? s.notice : R.string.HqRotateOff);
        if (s.blocked > now) return formatString(R.string.HqRotatePause,time(s.blocked));
        if (s.restore) return getString(R.string.HqRotateRestore);
        if (s.last == null || Rotation.running(owner,emoji)) return getString(R.string.HqRotatePending);
        int i = s.position;
        long until = s.due;
        if (s.scheduled) {
            var due = RotationSchedule.at(s.entries,now,ZoneId.systemDefault());
            if (i != due.index) return getString(R.string.HqRotatePending);
            until = due.change;
            if (i < 0) return due.next < 0 ? getString(R.string.HqRotateOrdinary)
                    : formatString(R.string.HqRotateNext,label(s.entries.get(due.next),emoji,due.next),time(until));
        }
        if (i < 0 || i >= s.entries.size()) return getString(R.string.HqRotatePending);
        String name = label(s.entries.get(i),emoji,i);
        return until == 0 ? formatString(R.string.HqRotateAlways,name) : formatString(R.string.HqRotateCurrent,name,time(until));
    }

    static void icon(TextView text,String value) {
        var drawable = new AnimatedEmojiDrawable.SwapAnimatedEmojiDrawable(text,dp(22));
        drawable.set(Long.parseLong(value.substring(1,value.indexOf('/'))),false);
        drawable.setBounds(0,0,dp(22),dp(22));
        text.setCompoundDrawables(drawable,null,null,null);
        text.setCompoundDrawablePadding(dp(8));
        text.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) { drawable.attach(); }
            @Override public void onViewDetachedFromWindow(View v) { drawable.detach(); }
        });
    }

    static TextDetailSettingsCell detailCell(android.content.Context context) {
        TextDetailSettingsCell cell = new TextDetailSettingsCell(context) {
            @Override protected void onMeasure(int widthSpec,int heightSpec) {
                android.graphics.Paint.FontMetrics metrics=getTextView().getPaint().getFontMetrics();
                android.widget.FrameLayout.LayoutParams value=(android.widget.FrameLayout.LayoutParams)getValueTextView().getLayoutParams();
                value.topMargin=dp(10)+(int)Math.ceil(metrics.bottom-metrics.top)+dp(4);
                super.onMeasure(widthSpec,heightSpec);
            }
        };
        cell.setMultilineDetail(true);
        cell.setMinimumHeight(dp(64));
        return cell;
    }

    private void section(ArrayList<UItem> items,boolean emoji) {
        items.add(UItem.asHeader(getString(emoji ? R.string.HqEmojiStatus : R.string.HqBio)));
        if (emoji && !getUserConfig().isPremium()) {
            items.add(UItem.asShadow(getString(R.string.HqRotatePremium)));
            return;
        }
        Rotation.State s = Rotation.state(owner,emoji);
        int base = emoji ? 100000 : 0;
        items.add(UItem.asCheck(base+1,getString(R.string.HqRotateOn)).setChecked(s.active && !s.restore));
        items.add(UItem.asShadow(status(s,emoji)));
        items.add(UItem.asButton(base+2,getString(R.string.HqRotateMode),
                getString(s.scheduled ? R.string.HqRotateSchedule : R.string.HqRotateCircle)));
        if (!s.scheduled) items.add(UItem.asCheck(base+3,getString(R.string.HqRotateRandom)).setChecked(s.random));
        for (int i=0; i<s.entries.size(); i++) {
            Entry entry = s.entries.get(i);
            String detail = s.scheduled ? slot(entry) : duration(entry.duration);
            TextDetailSettingsCell cell = detailCell(getContext());
            if (s.scheduled) {
                for (int j=0; j<s.entries.size(); j++) {
                    Entry other = s.entries.get(j);
                    if (i != j && entry.overlaps(other)) {
                        detail += "\n"+formatString(R.string.HqRotateConflict,label(other,emoji,j));
                        cell.setMultilineDetail(true);
                        break;
                    }
                }
            }
            cell.setTextAndValue(emoji ? "#"+(i+1) : entry.value,detail,true);
            if (emoji) icon(cell.getTextView(),entry.value);
            cell.setBackground(Theme.getSelectorDrawable(false));
            cell.setOnClickListener(v -> edit(emoji,entry));
            items.add(UItem.asCustom(cell));
        }
        if (s.entries.size()<RotationSchedule.LIMIT) items.add(UItem.asButton(base+4,R.drawable.msg_add,getString(R.string.HqRotateAdd)));
        items.add(UItem.asShadow(null));
    }

    private void edit(boolean emoji,Entry entry) {
        if (owner == 0 || owner != getUserConfig().getClientUserId() || Rotation.state(owner,emoji).restore) return;
        presentFragment(new RotationEditor(owner,emoji,entry));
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
            s.scheduled = !s.scheduled;
            s.backoff = 0;
            Rotation.changed(currentAccount,owner,emoji,true);
        } else if (n == 3) {
            s.random = !s.random;
            Rotation.save(currentAccount,owner,emoji);
        } else if (n == 4) edit(emoji,null);
    }

    @Override protected boolean onLongClick(UItem item,View view,int position,float x,float y) { return false; }
}
