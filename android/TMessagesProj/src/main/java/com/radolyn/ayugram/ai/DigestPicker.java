package com.radolyn.ayugram.ai;

import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.os.Bundle;
import android.text.InputFilter;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.LinearLayout;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.google.gson.Gson;
import com.radolyn.ayugram.ui.AyuPaneDialogs;
import java.time.*;
import java.time.format.TextStyle;
import java.util.*;
import org.telegram.messenger.*;
import org.telegram.ui.ActionBar.*;
import org.telegram.ui.Cells.TextCheckCell;
import org.telegram.ui.Cells.TextDetailSettingsCell;
import org.telegram.ui.Cells.TextSettingsCell;
import org.telegram.ui.Cells.TextInfoPrivacyCell;
import org.telegram.ui.Cells.HeaderCell;
import org.telegram.ui.Components.NumberPicker;
import org.telegram.ui.Components.EditTextBoldCursor;
import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.getString;
import static org.telegram.messenger.LocaleController.formatString;

/** Drafts stay local until the owner confirms the recipient and schedule. */
public final class DigestPicker {
    private static final List<String> WEEK=List.of("mon","tue","wed","thu","fri","sat","sun");
    private static final Map<BaseFragment,DigestPicker> opened=new IdentityHashMap<>();
    private final BaseFragment host;
    private Dialog active;
    private Runnable reopen,snapshot;
    private Bundle retained;
    private boolean moving;

    /** Called before Telegram moves the same fragment between its two stacks. */
    static void moving(BaseFragment host) {
        DigestPicker picker=opened.get(host);
        if (picker==null || picker.active==null) return;
        picker.moving=true;
        if (picker.snapshot!=null) picker.snapshot.run();
        picker.retained=picker.active.onSaveInstanceState();
        host.dismissCurrentDialog();
    }

    /** Called after the fragment has resumed in its new pane. */
    static void restore(BaseFragment host) {
        DigestPicker picker=opened.get(host);
        if (picker==null || !picker.moving || picker.reopen==null) return;
        Bundle saved=picker.retained;
        picker.moving=false;
        picker.retained=null;
        picker.reopen.run();
        if (saved!=null && picker.active!=null) picker.active.onRestoreInstanceState(saved);
    }

    /** Called on a real fragment close, after the host has distinguished a pane move. */
    static void close(BaseFragment host) { opened.remove(host); }

    private void remember(Runnable open) { reopen=open;snapshot=null; }

    private DigestPicker(BaseFragment host) { this.host=host; }

    static Digest draft(Digest source) { return new Gson().fromJson(new Gson().toJson(source),Digest.class); }
    static boolean needsConsent(String previous,String current) { return previous==null || previous.isEmpty() || !previous.equals(current); }
    static List<String> orderedDays(Set<String> selected) {
        List<String> result=new ArrayList<>();
        if (selected!=null) for (String day:WEEK) if (selected.contains(day)) result.add(day);
        return result;
    }
    static boolean validDays(Set<String> days) { return days!=null && !days.isEmpty() && WEEK.containsAll(days); }
    static String selectedTime(int hour,int minute) {
        LocalTime time=LocalTime.of(hour,minute);
        return String.format(Locale.ROOT,"%02d:%02d",time.getHour(),time.getMinute());
    }

    public static void show(BaseFragment host) {
        if (host!=null && host.getParentActivity()!=null) new DigestPicker(host).list();
    }

    public static void folder(BaseFragment host,MessagesController.DialogFilter filter) {
        if (host==null || host.getParentActivity()==null || filter==null || filter.id==0 || filter.locked) return;
        new DigestPicker(host).folderMenu(filter);
    }

    /** The caller owns the confirmation and the state of the enclosing action card. */
    static void card(BaseFragment host,LinearLayout card,Digest digest,boolean pending,Runnable changed) {
        if (host!=null && host.getParentActivity()!=null) new DigestPicker(host).content(card,digest,pending,changed);
    }

    private Context context() { return host.getParentActivity(); }
    private boolean visible() { return host.getParentActivity()!=null && !host.isRemovingFromStack(); }
    private int color(int key) { return Theme.getColor(key,host.getResourceProvider()); }
    private AlertDialog.Builder builder(int title) { return new AlertDialog.Builder(context(),host.getResourceProvider()).setTitle(getString(title)); }
    private LinearLayout rows() {
        LinearLayout rows=new LinearLayout(context());
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(0,dp(4),0,dp(12));
        return rows;
    }
    private ScrollView scroll(LinearLayout rows) {
        ScrollView scroll=new ScrollView(context());
        scroll.setSaveEnabled(false);
        scroll.setClipToPadding(false);
        scroll.addView(rows,new ScrollView.LayoutParams(-1,-2));
        return scroll;
    }
    private void display(Dialog dialog) { display(dialog,null); }
    private void display(Dialog dialog,Runnable dismissed) {
        if (!visible()) return;
        Runnable[] cleanup={null};
        Dialog shown=host.showDialog(dialog,d->{
            if (cleanup[0]!=null) cleanup[0].run();
            if (moving) return;
            if (active==dialog) opened.remove(host);
            if (dismissed!=null) dismissed.run();
        });
        if (shown!=null) {
            active=shown;
            opened.put(host,this);
            cleanup[0]=dialog instanceof BottomSheet sheet?AyuPaneDialogs.attachSheet(host,sheet):AyuPaneDialogs.attach(host,dialog);
        }
    }
    private View text(LinearLayout rows,CharSequence value,boolean action,boolean red) {
        if (!action) {
            TextInfoPrivacyCell info=new TextInfoPrivacyCell(context(),21,host.getResourceProvider());
            info.setText(value);
            rows.addView(info,new LinearLayout.LayoutParams(-1,-2));
            return info;
        }
        TextSettingsCell cell=new TextSettingsCell(context(),21,host.getResourceProvider()) {
            @Override protected void onMeasure(int widthSpec,int heightSpec) {
                super.onMeasure(widthSpec,heightSpec);
                TextView title=getTextView();
                int width=Math.max(0,MeasureSpec.getSize(widthSpec)-dp(42));
                title.measure(MeasureSpec.makeMeasureSpec(width,MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED));
                int height=Math.max(dp(50),title.getMeasuredHeight()+dp(20));
                setMeasuredDimension(MeasureSpec.getSize(widthSpec),height);
                title.measure(MeasureSpec.makeMeasureSpec(width,MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(height,MeasureSpec.EXACTLY));
            }
        };
        cell.setText(value,false);
        cell.getTextView().setSingleLine(false);
        cell.getTextView().setMaxLines(Integer.MAX_VALUE);
        cell.getTextView().setEllipsize(null);
        cell.setTextColor(color(red?Theme.key_text_RedBold:Theme.key_dialogTextBlack));
        cell.setBackground(Theme.createSelectorDrawable(color(Theme.key_listSelector),0));
        rows.addView(cell,new LinearLayout.LayoutParams(-1,-2));
        return cell;
    }

    private void header(LinearLayout rows,CharSequence title) {
        HeaderCell cell=new HeaderCell(context(),21,host.getResourceProvider());
        cell.setText(title);
        rows.addView(cell,new LinearLayout.LayoutParams(-1,-2));
    }

    /** Native switch row with vertically stacked text even at the largest font size. */
    private TextCheckCell checkCell() {
        return new TextCheckCell(context(),21,true,host.getResourceProvider()) {
            @Override protected void onMeasure(int widthSpec,int heightSpec) {
                TextView value=getValueTextView();
                value.setMaxLines(Integer.MAX_VALUE);
                value.setEllipsize(null);
                super.onMeasure(widthSpec,heightSpec);
                TextView title=(TextView)getChildAt(0);
                title.setSingleLine(false);
                title.setMaxLines(Integer.MAX_VALUE);
                title.setEllipsize(null);
                int width=Math.max(0,MeasureSpec.getSize(widthSpec)-dp(91));
                title.measure(MeasureSpec.makeMeasureSpec(width,MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED));
                FrameLayout.LayoutParams titleParams=(FrameLayout.LayoutParams)title.getLayoutParams();
                titleParams.height=title.getMeasuredHeight();
                titleParams.topMargin=dp(10);
                int bottom=dp(10)+title.getMeasuredHeight();
                if (value.getVisibility()==VISIBLE) {
                    FrameLayout.LayoutParams valueParams=(FrameLayout.LayoutParams)value.getLayoutParams();
                    valueParams.topMargin=bottom+dp(4);
                    value.measure(MeasureSpec.makeMeasureSpec(width,MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED));
                    bottom=valueParams.topMargin+value.getMeasuredHeight();
                }
                setMeasuredDimension(MeasureSpec.getSize(widthSpec),Math.max(dp(50),bottom+dp(10)));
            }
        };
    }
    private void error(String ignored) {
        if (visible()) Toast.makeText(context(),getString(R.string.HqAiDigestError),Toast.LENGTH_LONG).show();
    }
    private void apply(Digest digest,Runnable success) {
        DigestManager.apply(digest,failure->{
            if (!visible()) return;
            if (failure!=null) error(failure);
            else if (success!=null) success.run();
        });
    }
    private String dayLabel(String key) {
        int index=WEEK.indexOf(key);
        return index<0?"":DayOfWeek.of(index+1).getDisplayName(TextStyle.SHORT,LocaleController.getInstance().getCurrentLocale());
    }
    private String days(Digest d) {
        if (d.days!=null && d.days.size()==7) return getString(R.string.HqAiDigestEveryDay);
        List<String> labels=new ArrayList<>();
        for (String day:orderedDays(d.days)) labels.add(dayLabel(day));
        return android.text.TextUtils.join(" · ",labels);
    }
    private String schedule(Digest d) { return d.scheduled?days(d)+" · "+d.time:getString(R.string.HqAiDigestOnDemand); }
    private String caption(Digest d) {
        if (needsConsent(d.provider,AiSettings.account.identity())) return getString(R.string.HqAiDigestProviderPaused);
        if (!d.scheduled) return getString(R.string.HqAiDigestOnDemand);
        if (d.failures>=3) return getString(R.string.HqAiDigestErrorsPaused);
        return getString(d.enabled?R.string.HqAiDigestEnabled:R.string.HqAiDigestPaused);
    }

    private void list() {
        if (!visible()) return;
        remember(this::list);
        List<Digest> digests=DigestManager.list(host.getCurrentAccount());
        LinearLayout rows=rows();
        AlertDialog dialog=builder(R.string.HqAiDigests).setView(scroll(rows)).setNegativeButton(getString(R.string.Close),null).create();
        if (digests.isEmpty()) text(rows,getString(R.string.HqAiDigestEmpty),false,false);
        for (Digest d:digests) {
            TextCheckCell cell=checkCell();
            boolean active=d.scheduled && d.enabled && !needsConsent(d.provider,AiSettings.account.identity());
            String title=DigestManager.title(d);
            cell.setTextAndValueAndCheck(title,place(d)+"\n"+schedule(d)+"\n"+caption(d),active,true,true);
            if (!d.scheduled) cell.setTextAndValue(title,place(d)+"\n"+schedule(d),true,true);
            cell.setOnClickListener(v->{
                dialog.dismiss();
                if (!d.scheduled || d.folders() && d.folderId<0) { manage(d);return; }
                Digest change=draft(d);
                if (active) { change.change="pause"; apply(change,this::list); }
                else { change.change="resume"; editor(change,this::list); }
            });
            rows.addView(cell,new LinearLayout.LayoutParams(-1,-2));
            text(rows,getString(R.string.HqAiDigestManage),true,false).setOnClickListener(v->{dialog.dismiss();manage(d);});
        }
        if (digests.size()<Digest.MAX_COUNT)
            text(rows,getString(R.string.HqAiDigestAdd),true,false).setOnClickListener(v->{dialog.dismiss();add();});
        text(rows,getString(R.string.HqAiDigestAddHelp),false,false);
        display(dialog);
    }

    private String place(Digest d) {
        if (d.folders() && d.folderId<0) return getString(R.string.HqAiDigestMissing);
        return d.news()?getString(R.string.HqAiNewsTab):d.chosen()?formatString(R.string.HqAiDigestChatsCount,d.allowed.size()):
            formatString(R.string.HqAiDigestFolder,d.folder);
    }

    /** The three places a digest can look at. */
    private void add() {
        if (!visible()) return;
        remember(this::add);
        int slot=host.getCurrentAccount();
        LinearLayout rows=rows();
        AlertDialog dialog=builder(R.string.HqAiDigestAdd).setView(scroll(rows)).setNegativeButton(getString(R.string.Cancel),(d,i)->list()).create();
        text(rows,getString(R.string.HqAiDigestOfFolder),true,false).setOnClickListener(v->{dialog.dismiss();folders();});
        text(rows,getString(R.string.HqAiDigestChats),true,false).setOnClickListener(v->{
            dialog.dismiss();
            MissedPicker.choose(host,Collections.emptySet(),Digest.MAX_CHATS,ids->create(DigestManager.fresh(slot,ids)),this::add);
        });
        text(rows,getString(R.string.HqAiNewsTab),true,false).setOnClickListener(v->{
            if (!NewsReader.available(slot)) {
                Toast.makeText(context(),getString(R.string.HqAiDigestNewsMissing),Toast.LENGTH_LONG).show();
                return;
            }
            dialog.dismiss();create(DigestManager.fresh(slot,Collections.emptySet()));
        });
        display(dialog);
    }

    private void create(Digest d) {
        d.change="create";
        editor(d,this::list);
    }

    private void folders() {
        if (!visible()) return;
        remember(this::folders);
        int slot=host.getCurrentAccount();
        LinearLayout rows=rows();
        AlertDialog dialog=builder(R.string.HqAiDigestOfFolder).setView(scroll(rows)).setNegativeButton(getString(R.string.Cancel),(d,i)->add()).create();
        List<Digest> saved=DigestManager.list(slot);
        int count=0;
        for (MessagesController.DialogFilter filter:host.getMessagesController().getDialogFilters()) {
            if (filter.id<=1 || filter.locked || filter.name==null || saved.stream().anyMatch(d->d.folders() && d.scheduled && d.folderId==filter.id)) continue;
            count++;
            text(rows,filter.name,true,false).setOnClickListener(v->{
                dialog.dismiss();
                Digest d=DigestManager.prepare(slot,filter.name);
                if (d==null) { error(null); return; }
                d.scheduled=true;
                create(d);
            });
        }
        if (count==0) text(rows,getString(R.string.HqAiDigestNoFolders),false,false);
        display(dialog);
    }

    private void manage(Digest source) {
        if (!visible()) return;
        remember(()->manage(source));
        LinearLayout rows=rows();
        AlertDialog dialog=builder(R.string.HqAiDigests).setView(scroll(rows)).setNegativeButton(getString(R.string.Close),(d,i)->list()).create();
        header(rows,getString(R.string.HqAiDigest));
        detail(rows,DigestManager.title(source),place(source)+"\n"+schedule(source)+"\n"+caption(source),false,()->{});
        if (source.failures>=3) text(rows,getString(R.string.HqAiDigestErrorsHelp),false,false);
        if (source.issues!=null && !source.issues.isEmpty()) {
            text(rows,getString(R.string.HqAiDigestOpen),true,false).setOnClickListener(v->{dialog.dismiss();DigestManager.open(host,source);});
        } else text(rows,getString(R.string.HqAiDigestNoIssues),false,false);
        if (!source.folders() || source.folderId>1) {
            text(rows,getString(R.string.HqAiDigestEdit),true,false).setOnClickListener(v->{
                dialog.dismiss();Digest d=draft(source);d.change="edit";editor(d,this::list);
            });
            text(rows,getString(R.string.HqAiDigestNow),true,false).setOnClickListener(v->{
                dialog.dismiss();Digest d=draft(source);d.change="run_now";editor(d,()->DigestManager.open(host,d));
            });
        }
        text(rows,getString(R.string.HqAiDigestDelete),true,true).setOnClickListener(v->{dialog.dismiss();remove(source);});
        display(dialog);
    }

    private void remove(Digest source) {
        remember(()->remove(source));
        AlertDialog dialog=builder(R.string.HqAiDigestDelete).setMessage(formatString(R.string.HqAiDigestDeleteAsk,DigestManager.title(source)))
            .setNegativeButton(getString(R.string.Cancel),(d,i)->manage(source))
            .setPositiveButton(getString(R.string.Delete),(d,i)->{
                Digest change=draft(source);change.change="delete";apply(change,this::list);
            }).create();
        display(dialog);
        View delete=dialog.getButton(DialogInterface.BUTTON_POSITIVE);
        if (delete instanceof TextView text) text.setTextColor(color(Theme.key_text_RedBold));
    }

    private void folderMenu(MessagesController.DialogFilter filter) {
        remember(()->folderMenu(filter));
        AlertDialog dialog=builder(R.string.HqAiDigest).setItems(new String[]{getString(R.string.HqAiDigestNow),getString(R.string.HqAiDigestDaily)},(dialogInterface,index)->{
            Digest d=DigestManager.prepare(host.getCurrentAccount(),filter.name);
            if (d==null) { error(null); return; }
            if (index==1 && DigestManager.list(host.getCurrentAccount()).size()>=10) {
                error(null);return;
            }
            d.change=index==0?"run_now":"create";
            d.scheduled=index!=0;
            editor(d,index==0?()->DigestManager.open(host,d):this::list);
        }).setNegativeButton(getString(R.string.Cancel),null).create();
        display(dialog);
    }

    private void editor(Digest d,Runnable after) {
        if (!visible()) return;
        remember(()->editor(d,after));
        String shownIdentity=AiSettings.account.identity();
        LinearLayout rows=rows();
        AlertDialog dialog=builder(R.string.HqAiDigestConsent).setView(scroll(rows))
            .setNegativeButton(getString(R.string.Cancel),null).setPositiveButton(getString(d.change.equals("run_now")?R.string.HqAiDigestMake:d.change.equals("create")?R.string.HqAiCreateDigest:R.string.HqAiDigestConfirm),null).create();
        content(rows,d,true,()->{
            dialog.dismiss();
            AndroidUtilities.runOnUIThread(()->editor(d,after));
        });
        display(dialog);
        View button=dialog.getButton(DialogInterface.BUTTON_POSITIVE);
        if (button!=null) button.setOnClickListener(v->{
            if (!validDays(d.days) || d.focus==null || d.focus.length()>500 || d.time==null || !d.time.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]")) {
                error(null);return;
            }
            if (!immediate(d) && DigestManager.taken(d)) { nameTaken();return; }
            if (!Objects.equals(shownIdentity,AiSettings.account.identity())) {
                dialog.dismiss();editor(d,after);return;
            }
            dialog.dismiss();
            apply(d,after);
        });
    }

    private TextDetailSettingsCell detail(LinearLayout rows,String title,String value,boolean action,Runnable click) {
        TextDetailSettingsCell cell=new TextDetailSettingsCell(context()) {
            @Override protected void onMeasure(int widthSpec,int heightSpec) {
                TextView title=getTextView();
                int width=Math.max(0,MeasureSpec.getSize(widthSpec)-dp(42));
                title.measure(MeasureSpec.makeMeasureSpec(width,MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED));
                FrameLayout.LayoutParams valueParams=(FrameLayout.LayoutParams)getValueTextView().getLayoutParams();
                valueParams.topMargin=dp(10)+title.getMeasuredHeight()+dp(4);
                super.onMeasure(widthSpec,heightSpec);
            }
        };
        cell.setTextAndValue(title,value,true);
        cell.getTextView().setSingleLine(false);
        cell.getTextView().setMaxLines(Integer.MAX_VALUE);
        cell.getTextView().setEllipsize(null);
        cell.getTextView().setTextColor(color(Theme.key_dialogTextBlack));
        cell.getValueTextView().setTextColor(color(Theme.key_dialogTextGray));
        cell.setMultilineDetail(true);
        cell.getValueTextView().setMaxLines(Integer.MAX_VALUE);
        cell.setMinimumHeight(dp(50));
        if (action) {
            cell.setBackground(Theme.createSelectorDrawable(color(Theme.key_listSelector),0));
            cell.setOnClickListener(v->click.run());
        }
        rows.addView(cell,new LinearLayout.LayoutParams(-1,-2));
        return cell;
    }

    private void content(LinearLayout rows,Digest d,boolean pending,Runnable changed) {
        header(rows,getString(R.string.HqAiDigest));
        text(rows,d.folders()?LocaleController.formatPluralString("HqAiDigestFolderCount",DigestManager.memberCount(d),d.folder):place(d),false,false);
        boolean immediate=immediate(d);
        if ("pause".equals(d.change) || "delete".equals(d.change)) {
            text(rows,getString("delete".equals(d.change)?R.string.HqAiDigestDeleteHelp:R.string.HqAiDigestPauseHelp),false,false);
            return;
        }
        boolean daily=d.days!=null && d.days.size()==7;
        int consent=d.news()?immediate?R.string.HqAiDigestNewsNow:daily?R.string.HqAiDigestNewsDaily:R.string.HqAiDigestNewsDays:
            immediate?R.string.HqAiDigestReadNow:daily?R.string.HqAiDigestReadDaily:R.string.HqAiDigestReadDays;
        text(rows,formatString(consent,d.time,DigestManager.recipient()),false,false);
        if (d.chosen()) detail(rows,getString(R.string.HqAiDigestChats),chats(d),pending && !immediate,()->chooseChats(d,changed));
        if (!immediate) {
            detail(rows,getString(R.string.HqAiDigestName),DigestManager.title(d),pending,()->name(d,changed));
            detail(rows,getString(R.string.HqAiDigestTime),d.time,pending,()->time(d,changed));
            detail(rows,getString(R.string.HqAiDigestDays),days(d),pending,()->chooseDays(d,changed));
        }
        detail(rows,getString(R.string.HqAiDigestFocus),d.focus==null || d.focus.isEmpty()?getString(d.news()?R.string.HqAiDigestNewsFocus:R.string.HqAiDigestFocusDefault):d.focus,pending,()->focus(d,changed));
        if (!immediate && d.folders()) {
            TextCheckCell future=checkCell();
            future.setTextAndValueAndCheck(getString(R.string.HqAiDigestFuture),getString(R.string.HqAiDigestFutureHelp),d.future,true,false);
            future.setEnabled(pending);
            if (pending) future.setOnClickListener(v->{d.future=!d.future;future.setChecked(d.future);});
            rows.addView(future,new LinearLayout.LayoutParams(-1,-2));
        }
        if (!immediate) text(rows,getString(R.string.HqAiDigestDeviceOnly),false,false);
        if (d.provider!=null && !d.provider.isEmpty() && needsConsent(d.provider,AiSettings.account.identity())) text(rows,getString(R.string.HqAiDigestProviderHelp),false,false);
    }

    private static boolean immediate(Digest d) { return "run_now".equals(d.change) || !d.scheduled; }

    /** A chat that was deleted or closed since is only counted. */
    private String chats(Digest d) {
        ChatTools tools=new ChatTools(host.getCurrentAccount());
        List<String> names=new ArrayList<>();
        for (long id:d.allowed) if (names.size()<5 && tools.available(id)) names.add(tools.title(id));
        String text=android.text.TextUtils.join(", ",names);
        int more=d.allowed.size()-names.size();
        return more==0?text:names.isEmpty()?formatString(R.string.HqAiDigestChatsCount,more):formatString(R.string.HqAiDigestChatsMore,text,more);
    }

    private void chooseChats(Digest d,Runnable changed) {
        ChatTools tools=new ChatTools(host.getCurrentAccount());
        Set<Long> shown=new LinkedHashSet<>(),hidden=new LinkedHashSet<>();
        for (long id:d.allowed) if (tools.available(id)) shown.add(id); else if (tools.locked(id)) hidden.add(id);
        MissedPicker.choose(host,shown,Math.max(1,Digest.MAX_CHATS-hidden.size()),ids->{
            d.allowed=new LinkedHashSet<>(ids);
            d.allowed.addAll(hidden);
            changed.run();
        },changed);
    }

    private void nameTaken() { if (visible()) Toast.makeText(context(),getString(R.string.HqAiDigestNameTaken),Toast.LENGTH_LONG).show(); }

    private void name(Digest d,Runnable changed) {
        input(R.string.HqAiDigestName,"",1,Digest.MAX_NAME,DigestManager.title(d),value->{
            String old=d.name;
            d.name="";
            // The usual name follows the folder when it is renamed, so it is not saved as the owner's own one.
            if (!value.isEmpty() && !value.equals(DigestManager.title(d))) d.name=value;
            if (DigestManager.taken(d)) { d.name=old;nameTaken(); }
        },changed);
    }

    private void focus(Digest d,Runnable changed) {
        input(R.string.HqAiDigestFocus,getString(R.string.HqAiDigestFocusHint),3,500,d.focus==null?"":d.focus,value->d.focus=value,changed);
    }

    private void input(int title,String hint,int lines,int limit,String initial,java.util.function.Consumer<String> save,Runnable changed) {
        String[] held={initial};
        remember(()->input(title,hint,lines,limit,held[0],save,changed));
        EditTextBoldCursor edit=new EditTextBoldCursor(context());
        edit.setSaveEnabled(false);
        edit.setTextColor(color(Theme.key_dialogTextBlack));
        edit.setHintTextColor(color(Theme.key_dialogTextHint));
        edit.setTextSize(16);
        edit.setHint(hint);
        edit.setText(initial);
        snapshot=()->held[0]=edit.getText().toString();
        edit.setSelection(edit.length());
        edit.setMaxLines(lines==1?1:8);
        edit.setMinLines(lines);
        edit.setSingleLine(lines==1);
        edit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(limit)});
        edit.setPadding(dp(22),dp(8),dp(22),dp(8));
        edit.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING|EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        AlertDialog dialog=builder(title).setView(edit)
            .setNegativeButton(getString(R.string.Cancel),(a,i)->changed.run())
            .setOnCancelListener(a->changed.run())
            .setPositiveButton(getString(R.string.Save),(a,i)->{save.accept(Conversation.text(edit.getText().toString()));changed.run();}).create();
        display(dialog);
    }

    private void chooseDays(Digest d,Runnable changed) { chooseDays(d,changed,new LinkedHashSet<>(d.days==null?WEEK:d.days)); }
    private void chooseDays(Digest d,Runnable changed,Set<String> selected) {
        remember(()->chooseDays(d,changed,selected));
        LinearLayout rows=rows();
        for (String key:WEEK) {
            TextCheckCell cell=checkCell();
            cell.setTextAndCheck(DayOfWeek.of(WEEK.indexOf(key)+1).getDisplayName(TextStyle.FULL,LocaleController.getInstance().getCurrentLocale()),selected.contains(key),true);
            cell.setOnClickListener(v->{
                if (!selected.add(key)) selected.remove(key);
                cell.setChecked(selected.contains(key));
            });
            rows.addView(cell,new LinearLayout.LayoutParams(-1,-2));
        }
        AlertDialog dialog=builder(R.string.HqAiDigestDays).setView(scroll(rows)).setOnCancelListener(a->changed.run()).setNegativeButton(getString(R.string.Cancel),(a,i)->changed.run())
            .setPositiveButton(getString(R.string.Save),null).create();
        display(dialog);
        View button=dialog.getButton(DialogInterface.BUTTON_POSITIVE);
        if (button!=null) button.setOnClickListener(v->{
            if (!validDays(selected)) { error(null); return; }
            d.days=new LinkedHashSet<>(orderedDays(selected));dialog.dismiss();changed.run();
        });
    }

    private void time(Digest d,Runnable changed) {
        LocalTime time;
        try { time=LocalTime.parse(d.time); }
        catch (RuntimeException invalid) { time=LocalTime.of(20,0); }
        time(d,changed,time.getHour(),time.getMinute());
    }

    private void time(Digest d,Runnable changed,int initialHour,int initialMinute) {
        int[] held={initialHour,initialMinute};
        remember(()->time(d,changed,held[0],held[1]));
        NumberPicker hour=new NumberPicker(context(),20,host.getResourceProvider()) {
            @Override protected CharSequence getContentDescription(int value) {
                return LocaleController.formatPluralString("Hours",value);
            }
        };
        NumberPicker minute=new NumberPicker(context(),20,host.getResourceProvider()) {
            @Override protected CharSequence getContentDescription(int value) {
                return LocaleController.formatPluralString("Minutes",value);
            }
        };
        hour.setMinValue(0);
        hour.setMaxValue(23);
        minute.setMinValue(0);
        minute.setMaxValue(59);
        hour.setValue(initialHour);
        minute.setValue(initialMinute);
        View pane=host.getFragmentView();
        int visibleRows=pane!=null && pane.getHeight()<dp(480)?3:5;
        int pickerHeight=dp(54*visibleRows);
        for (NumberPicker picker:new NumberPicker[]{hour,minute}) {
            picker.setItemCount(visibleRows);
            picker.setWrapSelectorWheel(true);
            picker.setTextColor(color(Theme.key_dialogTextBlack));
            picker.setFormatter(value->String.format(Locale.ROOT,"%02d",value));
        }
        snapshot=()->{held[0]=hour.getValue();held[1]=minute.getValue();};
        LinearLayout row=new LinearLayout(context());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        row.setGravity(Gravity.CENTER);
        row.setPadding(dp(20),0,dp(20),0);
        row.addView(hour,new LinearLayout.LayoutParams(0,pickerHeight,1));
        TextView separator=new TextView(context());
        separator.setText(":");
        separator.setTextSize(20);
        separator.setTextColor(color(Theme.key_dialogTextBlack));
        separator.setGravity(Gravity.CENTER);
        row.addView(separator,new LinearLayout.LayoutParams(dp(24),-1));
        row.addView(minute,new LinearLayout.LayoutParams(0,pickerHeight,1));
        boolean[] picked={false};
        AlertDialog dialog=builder(R.string.HqAiDigestTime).setView(row)
            .setNegativeButton(getString(R.string.Cancel),null)
            .setPositiveButton(getString(R.string.Save),(a,i)->{
                picked[0]=true;
                d.time=selectedTime(hour.getValue(),minute.getValue());
                AndroidUtilities.runOnUIThread(changed);
            }).create();
        display(dialog,()->{
            if (!picked[0]) { picked[0]=true;AndroidUtilities.runOnUIThread(changed); }
        });
    }
}
