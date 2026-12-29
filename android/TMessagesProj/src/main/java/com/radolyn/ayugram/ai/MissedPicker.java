package com.radolyn.ayugram.ai;

import android.content.Context;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import java.util.*;
import java.util.function.Consumer;
import org.telegram.messenger.*;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.HeaderCell;
import org.telegram.ui.Components.*;
import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.getString;

/** Select unread chats, keeping each forum together and preserving selection while the list loads. */
final class MissedPicker extends BottomSheet {
    private static final Map<BaseFragment,MissedPicker> opened=new WeakHashMap<>();
    private static final int[] LABELS={R.string.HqAiPeople,R.string.HqAiGroups,R.string.HqAiChannels,R.string.HqAiBots};
    final MissedSelection selection;
    final EditTextBoldCursor search;
    private final BaseFragment host;
    private final Consumer<List<Long>> accepted;
    private final boolean nativeData;
    private final long owner;
    private final String provider=AiSettings.account.identity();
    private final int slot;
    private final RecyclerListView list;
    private final LinearLayoutManager layout;
    private final Rows adapter=new Rows();
    private final TextView total,all,retell,state;
    private final FilterTabsView tabs;
    private List<Integer> kinds=Collections.emptyList();
    private final List<Object> visible=new ArrayList<>();
    private final Map<Long,Runnable> topicsLoading=new HashMap<>();
    private final Set<Long> topicsDone=new HashSet<>();
    private final Runnable poll=this::scan;
    private boolean closed,scanning,pagesDone,moving,confirmed;
    /** Not zero when any chats are chosen for a digest, not only the unread ones. */
    private final int maximum;
    private final Runnable cancelled;

    static void show(BaseFragment host) {
        if (host==null || host.getParentActivity()==null) return;
        open(host,new MissedSelection(),ids->DigestManager.missed(host,ids),true,0,null);
    }

    static void choose(BaseFragment host,Collection<Long> chosen,int maximum,Consumer<List<Long>> accepted,Runnable cancelled) {
        if (host==null || host.getParentActivity()==null) return;
        MissedSelection selection=new MissedSelection();
        selection.chosen.addAll(chosen);
        open(host,selection,accepted,true,maximum,cancelled);
    }

    /** The caller supplies inert rows for the stand. This entry point makes no network requests. */
    static MissedPicker show(BaseFragment host,List<MissedSelection.Row> rows,Consumer<List<Long>> accepted) {
        MissedSelection selection=new MissedSelection();selection.update(rows);
        return open(host,selection,accepted,false,0,null);
    }

    private static MissedPicker open(BaseFragment host,MissedSelection selection,Consumer<List<Long>> accepted,boolean nativeData,int maximum,Runnable cancelled) {
        MissedPicker picker=new MissedPicker(host,selection,accepted,nativeData,maximum,cancelled);
        opened.put(host,picker);
        host.showDialog(picker,dialog->{
            picker.closeLoad();
            if (!picker.moving && opened.get(host)==picker) opened.remove(host);
            if (!picker.moving && !picker.confirmed && cancelled!=null) AndroidUtilities.runOnUIThread(()->{
                if (host.getParentActivity()!=null && !host.isRemovingFromStack()) cancelled.run();
            });
        });
        if (nativeData) {
            picker.scan();
            DialogPages.ensure(picker.slot,complete->{
                if (picker.closed) return;
                picker.pagesDone=true;picker.scan();
            });
        }
        return picker;
    }

    static void moving(BaseFragment host) {
        MissedPicker picker=opened.get(host);
        if (picker==null) return;
        picker.moving=true;
        host.dismissCurrentDialog();
    }

    static void restore(BaseFragment host) {
        MissedPicker picker=opened.get(host);
        if (picker==null || !picker.moving) return;
        open(host,picker.selection,picker.accepted,picker.nativeData,picker.maximum,picker.cancelled);
    }

    static void close(BaseFragment host) {
        MissedPicker picker=opened.remove(host);
        if (picker!=null) picker.closeLoad();
    }

    private MissedPicker(BaseFragment host,MissedSelection selection,Consumer<List<Long>> accepted,boolean nativeData,int maximum,Runnable cancelled) {
        super(host.getParentActivity(),true,host.getResourceProvider());
        this.host=host;this.selection=selection;this.accepted=accepted;this.nativeData=nativeData;
        this.maximum=maximum;this.cancelled=cancelled;
        owner=host.getUserConfig().getClientUserId();slot=host.getCurrentAccount();
        // Keep the dialog window full-screen so the native dim layer covers the entire app.
        // BottomSheet centers its content on tablets and fills the window on phones.
        fullWidth=!AndroidUtilities.isTablet();
        setCanDismissWithSwipe(false);
        setBackgroundColorKey(Theme.key_dialogBackground);
        Context context=host.getParentActivity();
        LinearLayout root=new LinearLayout(context) {
            @Override protected void onMeasure(int widthSpec,int heightSpec) {
                int height=host.getFragmentView()==null?AndroidUtilities.displaySize.y:host.getFragmentView().getHeight();
                // A low window has no room to leave the conversation in sight above the list.
                int maximum=height<dp(600)?AndroidUtilities.displaySize.y:(int)(height*.88f);
                if (MeasureSpec.getMode(heightSpec)!=MeasureSpec.UNSPECIFIED) maximum=Math.min(maximum,Math.max(0,MeasureSpec.getSize(heightSpec)-getStatusBarHeight()));
                super.onMeasure(widthSpec,MeasureSpec.makeMeasureSpec(maximum,MeasureSpec.EXACTLY));
            }
        };
        root.setOrientation(LinearLayout.VERTICAL);
        TextView title=text(context,20,Theme.key_dialogTextBlack);
        title.setTypeface(AndroidUtilities.bold());title.setText(getString(maximum>0?R.string.HqAiDigestChats:R.string.HqAiMissed));
        title.setPadding(dp(LocaleController.isRTL?4:21),dp(10),dp(LocaleController.isRTL?21:4),dp(8));title.setMinHeight(dp(48));
        title.setSingleLine(true);title.setEllipsize(TextUtils.TruncateAt.END);
        all=button(context,getString(R.string.HqAiMissedGlobalAll),()->selectAll(selection.tab));
        all.setPadding(dp(LocaleController.isRTL?21:4),0,dp(LocaleController.isRTL?4:21),0);
        LinearLayout header=new LinearLayout(context);header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        header.addView(all,LocaleController.isRTL?0:1,new LinearLayout.LayoutParams(-2,-2));
        root.addView(header,new LinearLayout.LayoutParams(-1,-2));
        FrameLayout searchRow=new FrameLayout(context);
        ImageView glass=new ImageView(context);glass.setImageResource(R.drawable.msg_search);
        glass.setColorFilter(color(Theme.key_dialogTextGray2));glass.setScaleType(ImageView.ScaleType.CENTER);
        searchRow.addView(glass,LayoutHelper.createFrame(48,48,Gravity.LEFT|Gravity.CENTER_VERTICAL,5,0,0,0));
        search=new EditTextBoldCursor(context);
        search.setTextSize(16);search.setSingleLine(true);search.setSaveEnabled(false);
        search.setTextColor(color(Theme.key_dialogTextBlack));search.setHintTextColor(color(Theme.key_dialogTextGray2));
        search.setCursorColor(color(Theme.key_dialogTextBlack));search.setBackground(null);
        search.setHint(getString(R.string.HqAiMissedSearch));search.setPadding(0,dp(9),dp(21),dp(9));
        search.setImeOptions(EditorInfo.IME_ACTION_DONE|EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        search.setText(selection.query);
        searchRow.addView(search,LayoutHelper.createFrame(-1,48,Gravity.CENTER_VERTICAL,52,0,0,0));
        root.addView(searchRow,new LinearLayout.LayoutParams(-1,dp(48)));
        tabs=tabs(context);
        root.addView(tabs,new LinearLayout.LayoutParams(-1,-2));
        state=text(context,14,Theme.key_dialogTextGray2);state.setPadding(dp(21),dp(6),dp(21),dp(6));
        state.setText(getString(R.string.HqAiDialogsLoading));state.setVisibility(nativeData?View.VISIBLE:View.GONE);
        root.addView(state,new LinearLayout.LayoutParams(-1,-2));
        FrameLayout viewport=new FrameLayout(context);
        list=new RecyclerListView(context);
        layout=new LinearLayoutManager(context);
        list.setLayoutManager(layout);list.setAdapter(adapter);list.setClipToPadding(false);
        list.setOnTouchListener((v,event)->{
            if (event.getActionMasked()==MotionEvent.ACTION_DOWN) AndroidUtilities.hideKeyboard(search);
            return false;
        });
        list.setOnItemClickListener((view,position)->{
            if (position<visible.size() && visible.get(position) instanceof MissedSelection.Row row) {
                if (maximum>0 && selection.chosen.size()>=maximum && !selection.chosen.contains(row.id)) {
                    Toast.makeText(context,LocaleController.formatString(R.string.HqAiDigestChatsLimit,maximum),Toast.LENGTH_SHORT).show();
                    return;
                }
                selection.toggle(row.id);refresh(false);
            }
        });
        viewport.addView(list,new FrameLayout.LayoutParams(-1,-1));
        root.addView(viewport,new LinearLayout.LayoutParams(-1,0,1));
        View divider=new View(context);divider.setBackgroundColor(color(Theme.key_divider));
        root.addView(divider,new LinearLayout.LayoutParams(-1,1));
        total=text(context,14,Theme.key_dialogTextBlack);total.setPadding(dp(21),dp(9),dp(21),dp(4));
        root.addView(total,new LinearLayout.LayoutParams(-1,-2));
        TextView recipient=text(context,13,Theme.key_dialogTextGray2);
        recipient.setText(AiSettings.destination(getString(R.string.HqAiMissedRecipient)));
        recipient.setVisibility(maximum>0?View.GONE:View.VISIBLE);
        recipient.setPadding(dp(21),0,dp(21),dp(5));root.addView(recipient,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout buttons=new LinearLayout(context);buttons.setGravity(Gravity.CENTER_VERTICAL);
        buttons.setPadding(dp(9),dp(3),dp(9),dp(7));
        TextView cancel=button(context,getString(R.string.HqAiCancel),this::dismiss);
        cancel.setPadding(dp(2),dp(8),dp(2),dp(8));
        buttons.addView(cancel,new LinearLayout.LayoutParams(0,-2,1));
        retell=button(context,getString(maximum>0?R.string.HqAiDigestChoose:R.string.HqAiMissedRetell),this::confirm);
        retell.setTypeface(AndroidUtilities.bold());
        retell.setTextColor(color(Theme.key_featuredStickers_buttonText));
        retell.setBackground(Theme.createRoundRectDrawable(dp(8),color(Theme.key_featuredStickers_addButton)));
        buttons.addView(retell,new LinearLayout.LayoutParams(0,-2,1));
        root.addView(buttons,new LinearLayout.LayoutParams(-1,-2));
        setCustomView(root);
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s,int start,int count,int after) {}
            public void onTextChanged(CharSequence s,int start,int before,int count) { selection.query=s.toString();refresh(true); }
            public void afterTextChanged(Editable s) {}
        });
        refresh(false);
    }

    private int color(int key) { return Theme.getColor(key,host.getResourceProvider()); }
    private TextView text(Context context,int size,int key) {
        TextView view=new TextView(context);view.setTextSize(size);view.setTextColor(color(key));
        view.setGravity((LocaleController.isRTL?Gravity.RIGHT:Gravity.LEFT)|Gravity.CENTER_VERTICAL);return view;
    }
    private TextView button(Context context,String title,Runnable run) {
        TextView view=text(context,14,Theme.key_dialogTextBlue);view.setText(title);view.setGravity(Gravity.CENTER);
        view.setPadding(dp(8),dp(10),dp(8),dp(10));view.setMinHeight(dp(48));
        view.setBackground(Theme.getSelectorDrawable(false));view.setOnClickListener(v->run.run());return view;
    }

    /** The folder tabs of the chat list. Their numbers are chats, not messages. */
    private FilterTabsView tabs(Context context) {
        FilterTabsView view=new FilterTabsView(context,host.getResourceProvider()) {
            @Override protected void onMeasure(int widthSpec,int heightSpec) {
                int free=MeasureSpec.getSize(widthSpec)-dp(23);
                for (int i=0;i<getTabsCount();i++) free-=getTab(i).getWidth(false)+dp(24);
                setExtraTabWidth(getTabsCount()==0?0:Math.max(0,free/getTabsCount()));
                super.onMeasure(widthSpec,heightSpec);
            }
        };
        view.setPadding(0,dp(7),0,dp(7));
        view.setColors(Theme.key_dialogTextBlue,Theme.key_dialogTextBlue,Theme.key_dialogTextGray2,Theme.key_dialogButtonSelector,Theme.key_dialogBackground);
        view.setDelegate(new FilterTabsView.FilterTabsViewDelegate() {
            @Override public void onPageSelected(FilterTabsView.Tab tab,boolean forward) { selection.tab=tab.id-1;refresh(true); }
            @Override public void onSamePageSelected() { list.smoothScrollToPosition(0); }
            @Override public int getTabCounter(int id) { return selection.count(id-1); }
            @Override public boolean canPerformActions() { return true; }
            @Override public boolean didSelectTab(FilterTabsView.TabView view,boolean selected) { return false; }
            @Override public boolean isTabMenuVisible() { return false; }
            @Override public void onPageScrolled(float progress) {}
            @Override public void onDeletePressed(int id) {}
            @Override public void onPageReorder(int from,int to) {}
        });
        return view;
    }

    private void refreshTabs() {
        List<Integer> now=selection.kinds();
        if (selection.tab>=0 && !now.contains(selection.tab)) selection.tab=-1;
        if (now.equals(kinds)) tabs.checkTabsCounter();
        else {
            kinds=now;
            tabs.removeTabs();
            tabs.addTab(0,0,getString(R.string.HqAiMissedAll),false,false,false);
            for (int kind:now) tabs.addTab(kind+1,kind+1,getString(LABELS[kind]),false,false,false);
            tabs.finishAddingTabs(false);
        }
        if (tabs.getCurrentTabId()!=selection.tab+1) tabs.selectTabWithId(selection.tab+1,1f);
        tabs.setVisibility(now.isEmpty()?View.GONE:View.VISIBLE);
    }

    void selectAll(int kind) { selection.selectAll(kind);refresh(false); }

    private boolean live() {
        return !closed && host.getCurrentAccount()==slot && owner!=0 && owner==host.getUserConfig().getClientUserId();
    }

    private void confirm() {
        if (!live() || selection.chosen.isEmpty()) return;
        if (nativeData && !provider.equals(AiSettings.account.identity())) { dismiss(); return; }
        List<Long> ids=new ArrayList<>();
        for (long id:selection.chosen) if (!nativeData || ChatHistory.peer(host,id,host.getMessagesController().getChat(-id))) ids.add(id);
        if (ids.isEmpty()) { scan();return; }
        Consumer<List<Long>> callback=accepted;
        AndroidUtilities.hideKeyboard(search);
        confirmed=true;
        dismiss();
        // Navigation can destroy the picker, so finish the click using only saved values.
        callback.accept(ids);
    }

    private void closeLoad() {
        if (closed) return;
        closed=true;AndroidUtilities.cancelRunOnUIThread(poll);
        for (Runnable cancel:topicsLoading.values()) cancel.run();
        topicsLoading.clear();
    }

    private void scan() {
        if (!live() || scanning) return;
        AndroidUtilities.cancelRunOnUIThread(poll);scanning=true;
        List<TLRPC.Dialog> dialogs=new ArrayList<>(host.getMessagesController().getAllDialogs());
        collect(dialogs,0,new HashSet<>(),new int[4]);
    }

    private static int kind(TLObject peer) {
        return peer instanceof TLRPC.User user?(user.bot?3:0):peer instanceof TLRPC.Chat chat && ChatObject.isChannelAndNotMegaGroup(chat)?2:1;
    }

    private void collect(List<TLRPC.Dialog> dialogs,int start,Set<Long> present,int[] forbidden) {
        if (!live()) { scanning=false;return; }
        MessagesController mc=host.getMessagesController();
        long until=SystemClock.elapsedRealtime()+7;
        int index=start;
        do {
            if (index==dialogs.size()) {
                for (long id:new ArrayList<>(selection.rows.keySet())) if (!present.contains(id)) selection.remove(id);
                scanning=false;selection.closed=forbidden;refresh(false);
                if (!pagesDone || !topicsLoading.isEmpty()) AndroidUtilities.runOnUIThread(poll,500);
                return;
            }
            TLRPC.Dialog dialog=dialogs.get(index++);
            if (maximum==0 && !mc.isForum(dialog.id) && dialog.unread_count<=0) continue;
            TLObject peer=mc.getUserOrChat(dialog.id);
            TLRPC.Chat group=mc.getChat(-dialog.id);
            if (!ChatHistory.peer(host,dialog.id,group)) {
                if ((maximum>0 || dialog.unread_count>0 || mc.getDialogUnreadCount(dialog)>0) && ChatHistory.onlyCopying(host,dialog.id,group)) forbidden[kind(peer)]++;
                continue;
            }
            String title=peer instanceof TLRPC.User user?UserObject.getUserName(user):peer instanceof TLRPC.Chat chat?chat.title:"";
            if (title.isEmpty()) title=getString(R.string.HqAiParticipant);
            int kind=kind(peer);
            int count=dialog.unread_count,topicCount=0;
            if (maximum>0) {
                present.add(dialog.id);
                selection.update(Collections.singletonList(new MissedSelection.Row(dialog.id,title,kind,count,0)));
                continue;
            }
            if (mc.isForum(dialog.id)) {
                MissedTopics.Result snapshot=MissedTopics.snapshot(mc,dialog.id);
                int total=0;
                for (MissedTopics.Topic topic:snapshot.topics) if (topic.unread>0) { topicCount++;total+=topic.unread; }
                count=snapshot.complete?total:Math.max(count,total);
                if (!snapshot.complete && !topicsLoading.containsKey(dialog.id) && !topicsDone.contains(dialog.id) && topicsLoading.size()<4) {
                    long id=dialog.id;
                    topicsLoading.put(id,()->{});
                    Runnable cancel=MissedTopics.load(host,id,result->{
                        topicsLoading.remove(id);topicsDone.add(id);
                        if (live()) AndroidUtilities.runOnUIThread(poll);
                    });
                    if (topicsLoading.containsKey(id)) topicsLoading.put(id,cancel);
                }
            }
            if (count<=0) continue;
            present.add(dialog.id);
            selection.update(Collections.singletonList(new MissedSelection.Row(dialog.id,title,kind,count,topicCount)));
        } while (SystemClock.elapsedRealtime()<until);
        // All chats may be thousands of rows: show the first ones at once and the rest together.
        if (maximum==0 || start==0) refresh(false);
        int next=index;AndroidUtilities.runOnUIThread(()->collect(dialogs,next,present,forbidden),1);
    }

    private long key(Object row) { return row instanceof MissedSelection.Row item?item.id:Long.MIN_VALUE+(row instanceof Integer kind?kind:4); }

    private void refresh(boolean searchChanged) {
        int first=layout==null?-1:layout.findFirstVisibleItemPosition();
        View anchor=first<0?null:layout.findViewByPosition(first);
        long anchorId=first>=0 && first<visible.size()?key(visible.get(first)):0;
        int top=anchor==null?0:anchor.getTop();
        refreshTabs();
        visible.clear();
        if (selection.tab>=0) visible.addAll(selection.visible(selection.tab));
        else for (int kind=0;kind<4;kind++) {
            List<MissedSelection.Row> rows=selection.visible(kind);
            if (rows.isEmpty()) continue;
            visible.add(kind);visible.addAll(rows);
        }
        boolean empty=visible.isEmpty();
        if (selection.closed()>0) visible.add(LocaleController.formatString(R.string.HqAiMissedCopying,selection.closed()));
        adapter.notifyDataSetChanged();
        if (searchChanged) layout.scrollToPositionWithOffset(0,0);
        else if (anchorId!=0) for (int i=0;i<visible.size();i++) if (key(visible.get(i))==anchorId) { layout.scrollToPositionWithOffset(i,top);break; }
        total.setText(maximum>0?LocaleController.formatString(R.string.HqAiDigestChosen,selection.chosen.size(),maximum):LocaleController.formatString(R.string.HqAiMissedSelected,
            count(selection.chosen.size(),true),count(selection.selectedMessages(),false)));
        boolean found=!selection.query.trim().isEmpty(),chosen=selection.allSelected(selection.tab);
        all.setText(getString(found?(chosen?R.string.HqAiMissedGlobalFoundNone:R.string.HqAiMissedGlobalFoundAll):
            selection.tab>=0?(chosen?R.string.HqAiDeselectAll:R.string.HqAiSelectAll):
            (chosen?R.string.HqAiMissedGlobalNone:R.string.HqAiMissedGlobalAll)));
        all.setVisibility(empty || maximum>0?View.GONE:View.VISIBLE);
        retell.setEnabled(!selection.chosen.isEmpty());retell.setAlpha(selection.chosen.isEmpty()?.5f:1f);
        boolean loading=nativeData && (!pagesDone || !topicsLoading.isEmpty());
        state.setText(getString(loading?R.string.HqAiDialogsLoading:selection.rows.isEmpty()?R.string.HqAiEmpty:R.string.HqAiMissedNotFound));
        state.setVisibility(empty?View.VISIBLE:View.GONE);
    }

    private static String count(long number,boolean chats) {
        int value=(int)Math.min(Integer.MAX_VALUE,number);
        int form=Selection.form(value,"ru".equals(LocaleController.getInstance().getCurrentLocale().getLanguage()));
        return number+" "+getString(chats?(form==0?R.string.HqAiChatNoun:form==1?R.string.HqAiChatSeveral:R.string.HqAiChatMany):
            (form==0?R.string.HqAiOne:form==1?R.string.HqAiFew:R.string.HqAiMany));
    }

    private String detail(MissedSelection.Row row) {
        if (maximum>0) return row.unread==0?"":LocaleController.formatString(R.string.HqAiDigestUnread,row.unread);
        String messages=count(row.unread,false);
        if (row.topics==0) return messages;
        int form=Selection.form(row.topics,"ru".equals(LocaleController.getInstance().getCurrentLocale().getLanguage()));
        return row.topics+" "+getString(form==0?R.string.HqAiMissedTopicOne:form==1?R.string.HqAiMissedTopicFew:R.string.HqAiMissedTopicMany)+" · "+messages;
    }

    private final class Rows extends RecyclerListView.SelectionAdapter {
        Rows() { setHasStableIds(true); }
        @Override public int getItemCount() { return visible.size(); }
        @Override public long getItemId(int position) { return key(visible.get(position)); }
        @Override public int getItemViewType(int position) { return visible.get(position) instanceof Integer?0:visible.get(position) instanceof MissedSelection.Row?1:2; }
        @Override public boolean isEnabled(RecyclerView.ViewHolder holder) { return holder.getItemViewType()==1; }
        @Override public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent,int type) {
            if (type<2) return new RecyclerListView.Holder(type==0?new Section(parent.getContext()):new ChatRow(parent.getContext()));
            TextView note=text(parent.getContext(),13,Theme.key_dialogTextGray2);
            note.setPadding(dp(21),dp(12),dp(21),dp(12));
            note.setLayoutParams(new RecyclerView.LayoutParams(-1,-2));
            return new RecyclerListView.Holder(note);
        }
        @Override public void onBindViewHolder(RecyclerView.ViewHolder holder,int position) {
            Object row=visible.get(position);
            if (row instanceof String note) ((TextView)holder.itemView).setText(note);
            else if (row instanceof Integer kind) ((Section)holder.itemView).bind(kind);
            else ((ChatRow)holder.itemView).bind((MissedSelection.Row)row);
        }
    }

    private final class Section extends FrameLayout {
        final HeaderCell header;
        final TextView choose;
        int kind;
        Section(Context context) {
            super(context);
            header=new HeaderCell(context,21,host.getResourceProvider());
            header.setHeight(48);
            addView(header,LayoutHelper.createFrame(-1,48));
            choose=button(context,getString(R.string.HqAiSelectAll),()->selectAll(kind));
            addView(choose,LayoutHelper.createFrame(-2,48,(LocaleController.isRTL?Gravity.LEFT:Gravity.RIGHT)|Gravity.TOP,LocaleController.isRTL?9:0,0,LocaleController.isRTL?0:9,0));
            setLayoutParams(new RecyclerView.LayoutParams(-1,dp(48)));
        }
        void bind(int kind) {
            this.kind=kind;
            header.setText(getString(LABELS[kind]));
            choose.setVisibility(maximum>0?GONE:VISIBLE);
            choose.setText(getString(selection.allSelected(kind)?R.string.HqAiDeselectAll:R.string.HqAiSelectAll));
        }
    }

    private final class ChatRow extends FrameLayout {
        final BackupImageView avatar;
        final AvatarDrawable placeholder=new AvatarDrawable();
        final CheckBox2 check;
        final TextView title,subtitle;
        final LinearLayout words;
        ChatRow(Context context) {
            super(context);
            setBackground(Theme.getSelectorDrawable(false));
            avatar=new BackupImageView(context);avatar.setRoundRadius(dp(23));
            addView(avatar,LayoutHelper.createFrame(46,46,(LocaleController.isRTL?Gravity.RIGHT:Gravity.LEFT)|Gravity.CENTER_VERTICAL,LocaleController.isRTL?0:17,0,LocaleController.isRTL?17:0,0));
            check=new CheckBox2(context,21,host.getResourceProvider());
            check.setColor(-1,Theme.key_dialogBackground,Theme.key_checkboxCheck);
            check.setDrawUnchecked(false);check.setDrawBackgroundAsArc(3);check.setClickable(false);
            addView(check,LayoutHelper.createFrame(24,24,(LocaleController.isRTL?Gravity.RIGHT:Gravity.LEFT)|Gravity.CENTER_VERTICAL,LocaleController.isRTL?0:43,15,LocaleController.isRTL?43:0,0));
            words=new LinearLayout(context);words.setOrientation(LinearLayout.VERTICAL);
            title=text(context,16,Theme.key_dialogTextBlack);title.setTypeface(AndroidUtilities.bold());
            title.setMaxLines(2);title.setEllipsize(TextUtils.TruncateAt.END);
            subtitle=text(context,14,Theme.key_dialogTextGray2);subtitle.setMaxLines(2);
            words.addView(title,new LinearLayout.LayoutParams(-1,-2));
            LinearLayout.LayoutParams below=new LinearLayout.LayoutParams(-1,-2);below.topMargin=dp(3);words.addView(subtitle,below);
            addView(words,LayoutHelper.createFrame(-1,-2,Gravity.CENTER_VERTICAL,LocaleController.isRTL?21:79,10,LocaleController.isRTL?79:21,10));
            setMinimumHeight(dp(68));
            setLayoutParams(new RecyclerView.LayoutParams(-1,-2));
        }
        @Override protected void onMeasure(int widthSpec,int heightSpec) {
            int width=MeasureSpec.getSize(widthSpec);
            words.measure(MeasureSpec.makeMeasureSpec(Math.max(0,width-dp(100)),MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED));
            int height=Math.max(dp(68),words.getMeasuredHeight()+dp(20));
            super.onMeasure(widthSpec,MeasureSpec.makeMeasureSpec(height,MeasureSpec.EXACTLY));
        }
        void bind(MissedSelection.Row row) {
            TLObject peer=host.getMessagesController().getUserOrChat(row.id);
            if (peer==null) placeholder.setInfo(row.id,row.title,"");else placeholder.setInfo(slot,peer);
            if (peer==null) avatar.setImageDrawable(placeholder);else avatar.setForUserOrChat(peer,placeholder);
            title.setText(row.title);subtitle.setText(detail(row));subtitle.setVisibility(subtitle.length()==0?GONE:VISIBLE);
            boolean selected=selection.chosen.contains(row.id);
            check.setChecked(selected,false);title.setTextColor(color(selected?Theme.key_dialogTextBlue:Theme.key_dialogTextBlack));
            setContentDescription(row.title+", "+detail(row));
        }
    }
}
