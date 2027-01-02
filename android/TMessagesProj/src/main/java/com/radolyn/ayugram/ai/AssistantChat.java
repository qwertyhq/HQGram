package com.radolyn.ayugram.ai;

import android.animation.ObjectAnimator;
import android.content.Context;
import android.graphics.Rect;
import android.os.SystemClock;
import org.telegram.ui.Components.chat.ChatInputViewsContainer;
import org.telegram.ui.Dictation.Dictation;
import org.telegram.ui.Dictation.DictationAsr;
import org.telegram.ui.Dictation.DictationController;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.text.*;
import android.text.style.*;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.LinearLayoutManager;
import org.telegram.ui.Cells.ChatMessageCell;
import org.telegram.ui.Components.*;
import org.telegram.ui.DialogsActivity;
import org.telegram.ui.iv.*;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_iv;
import org.telegram.tlgen.*;
import android.view.*;
import android.widget.*;
import android.widget.CheckBox;
import static org.telegram.messenger.LocaleController.formatString;
import java.util.*;
import java.util.regex.*;
import org.telegram.messenger.*;
import org.telegram.ui.ActionBar.*;
import org.telegram.ui.Components.LayoutHelper;
import static org.telegram.messenger.LocaleController.getString;
import static org.telegram.messenger.AndroidUtilities.dp;
import static com.radolyn.ayugram.ai.ChatTools.Job;

public final class AssistantChat extends BaseFragment {
    private final Map<android.app.Dialog,Runnable> bindings=new IdentityHashMap<>();
    @Override public android.app.Dialog showDialog(android.app.Dialog dialog,boolean allow,android.app.Dialog.OnDismissListener dismiss) {
        android.app.Dialog shown=super.showDialog(dialog,allow,dismiss);
        if (shown!=null) bindings.put(shown,com.radolyn.ayugram.ui.AyuPaneDialogs.attach(this,shown));
        return shown;
    }

    @Override protected void onDialogDismiss(android.app.Dialog dialog) {
        Runnable clear=bindings.remove(dialog);
        if (clear!=null) clear.run();
        super.onDialogDismiss(dialog);
    }

    private final Runnable observer=this::render;
    private ChatSession s;
    private boolean fromChat,moving,restoreMenu;
    private String retained="";
    private int caret,first=-1,offset;
    private ScrollView sidebar;
    private int historyStamp;
    private android.app.Dialog plusDialog;

    public void movingPane() {
        moving=true;
        stopMotion();
        DigestPicker.moving(this);
        MissedPicker.moving(this);
        rememberLayout();
        // Telegram reuses this fragment when moving it between the two stacks.
        AndroidUtilities.runOnUIThread(()->{
            if (moving && (getParentLayout()==null || !isLastFragment())) {
                moving=false;
                if (voice!=null) voice.interrupt();
            }
        },1000);
    }

    private void rememberLayout() {
        if (field==null || layout==null) return;
        retained=field.getText().toString();
        caret=field.getSelectionStart();
        restoreMenu|=plusDialog!=null && plusDialog.isShowing();
        if (!following) {
            first=layout.findFirstVisibleItemPosition();
            View top=layout.findViewByPosition(first);
            if (top!=null) offset=top.getTop()-scroll.getPaddingTop();
        }
    }

    private void updateSidebar() {
        if (fromChat || !(getParentActivity() instanceof org.telegram.ui.LaunchActivity launch)
                || getParentLayout()!=launch.getRightActionBarLayout() || !isLastFragment()) return;
        int stamp=Objects.hash(s.chat,s.history,s.chat.turns.isEmpty());
        // A fold rebuilds the window, the list stays in the old one.
        if (sidebar!=null && !sidebar.isAttachedToWindow()) removeSidebar();
        if (sidebar!=null && historyStamp==stamp) return;
        historyStamp=stamp;
        if (sidebar==null) {
            sidebar=new ScrollView(getContext());
            sidebar.setClickable(true);
            sidebar.setFillViewport(true);
            sidebar.setBackgroundColor(color(Theme.key_windowBackgroundWhite));
            sidebar.setPadding(0,AndroidUtilities.statusBarHeight,0,AndroidUtilities.navigationBarHeight);
            launch.assistantList(sidebar);
        }
        sidebar.removeAllViews();
        LinearLayout rows=historyRows(true);
        sidebar.addView(rows,new ScrollView.LayoutParams(-1,-2));
    }

    private void removeSidebar() {
        if (sidebar==null) return;
        if (sidebar.getParent() instanceof ViewGroup parent) parent.removeView(sidebar);
        sidebar=null;
    }
    private LinearLayout body,chips;
    private static final int PICK_PHOTO=4580,PICK_FILE=4581;
    private TextView fileNotice,cost;
    private Conversation picking;
    private RecyclerListView scroll;
    private LinearLayoutManager layout;
    private Messages adapter;
    private ChatAvatarContainer header;
    private Mascot mascot;
    private BackupImageView greeting;
    private ObjectAnimator motion;
    private boolean keyboard,jumping;
    private final Rect visiblePart=new Rect();
    private final Runnable changePose=this::updateMascot;
    private final Utilities.Callback<Boolean> powerChanged=ignored->updateMascot();
    private final TypingDotsDrawable dots=new TypingDotsDrawable(true);
    private final BotForumHelper.BotDraftAnimationsPool animations=new BotForumHelper.BotDraftAnimationsPool();
    private AssistantField field;
    private ImageView send,down,add,mic;
    private AssistantVoice voice;
    private AssistantDictation host;
    private DictationController dictation;
    private boolean voiceEnabled;
    private boolean following=true;
    private long attach;
    private int topic;
    private final Set<Conversation.Turn> expanded=new HashSet<>();

    public static void open(BaseFragment host,long id) {
        if (!Assistant.enabled()) return;
        AssistantChat screen=new AssistantChat();
        screen.setCurrentAccount(host.getCurrentAccount());
        screen.attach=id;
        screen.fromChat=id!=0;
        if (host instanceof org.telegram.ui.ChatActivity chat) screen.topic=(int)chat.getThreadId();
        host.presentFragment(new INavigationLayout.NavigationParams(screen).forceRightLayout());
    }

    private int color(int key) { return Theme.getColor(key,getResourceProvider()); }
    private int blue() { return color(Theme.key_dialogTextBlue); }
    private int ink() { return color(Theme.key_windowBackgroundWhiteBlackText); }
    private int muted() { return color(Theme.key_windowBackgroundWhiteGrayText); }
    private int tint() { return (blue()&0xffffff)|0x18000000; }

    private LinearLayout box(boolean horizontal) {
        LinearLayout l=new LinearLayout(getContext());
        l.setOrientation(horizontal?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private TextView label(LinearLayout parent,CharSequence value,int size,int color) {
        TextView t=new TextView(getContext());
        t.setTextSize(size);
        t.setTextColor(color);
        t.setText(value);
        t.setLineSpacing(dp(2),1);
        t.setPadding(0,dp(5),0,dp(5));
        parent.addView(t,new LinearLayout.LayoutParams(-1,-2));
        return t;
    }

    private TextView button(LinearLayout parent,String value,Runnable run) {
        TextView t=label(parent,value,15,blue());
        t.setTypeface(AndroidUtilities.bold());
        t.setMinHeight(dp(48));
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setPadding(dp(13),dp(8),dp(13),dp(8));
        t.setBackground(Theme.createRoundRectDrawable(dp(15),tint()));
        ScaleStateListAnimator.apply(t,.03f,1.2f);
        ((LinearLayout.LayoutParams)t.getLayoutParams()).topMargin=dp(6);
        t.setOnClickListener(v -> run.run());
        return t;
    }

    private ImageView icon(int image,int description,Runnable run) {
        ImageView v=new ImageView(getContext());
        v.setImageResource(image);
        v.setContentDescription(getString(description));
        v.setColorFilter(blue());
        v.setScaleType(ImageView.ScaleType.CENTER);
        v.setBackground(Theme.createSelectorDrawable(tint(),1));
        v.setOnClickListener(view -> run.run());
        return v;
    }

    /** The strip under the input panel belongs to it. Next to another screen the parent layout would paint it in the color of that one. */
    @Override public boolean isSupportEdgeToEdge() { return true; }
    @Override public boolean drawEdgeNavigationBar() { return false; }
    @Override public int getNavigationBarColor() { return color(Theme.key_chat_messagePanelBackground); }

    @Override public View createView(Context context) {
        stopMotion();
        greeting=null;
        keyboard=false;
        destroyVoice();
        if (!moving) rememberLayout();
        Theme.createChatResources(context,false);
        s=ChatSession.get(currentAccount);
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        header=new ChatAvatarContainer(context,this,false,getResourceProvider());
        header.setOccupyStatusBar(actionBar.getOccupyStatusBar());
        header.setTitle(getString(R.string.HqAiTitle));
        header.getAvatarImageView().setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        header.getAvatarImageView().setContentDescription(null);
        readMascot();
        header.setOnClickListener(v -> { if (!s.running()) modelMenu(); });
        actionBar.addView(header,LayoutHelper.createFrame(-1,-1,Gravity.TOP|Gravity.LEFT,52,0,52,0));
        ActionBarMenuItem menu=actionBar.createMenu().addItem(0,R.drawable.ic_ab_other);
        menu.addSubItem(1,R.drawable.msg_add,getString(R.string.HqAiNew));
        menu.addSubItem(2,R.drawable.msg_recent,getString(R.string.HqAiHistory));
        menu.addSubItem(5,R.drawable.msg_calendar,getString(R.string.HqAiDigests));
        menu.addSubItem(3,R.drawable.msg_permissions,getString(R.string.HqAiPermissions));
        menu.addSubItem(6,R.drawable.msg_sticker,getString(R.string.HqAiMascot));
        menu.addSubItem(4,R.drawable.msg_settings,getString(R.string.HqAiSettings));
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick(){
            @Override public void onItemClick(int id) {
                if (id==-1 && onBackPressed(true)) finishFragment();
                if (id==1) select(new Conversation());
                if (id==2) history();
                if (id==5) DigestPicker.show(AssistantChat.this);
                if (id==3) permissions();
                if (id==6) pickMascot();
                if (id==4) presentFragment(new AiSettings());
            }
        });
        LinearLayout root=new LinearLayout(context) {
            @Override public void onWindowFocusChanged(boolean focused) {
                super.onWindowFocusChanged(focused);
                if (this==fragmentView) updateMascot();
            }
            @Override protected void onVisibilityChanged(View changed,int visibility) {
                super.onVisibilityChanged(changed,visibility);
                if (this==fragmentView) updateMascot();
            }
            @Override protected void onWindowVisibilityChanged(int visibility) {
                super.onWindowVisibilityChanged(visibility);
                if (this==fragmentView) updateMascot();
            }
            @Override protected void onDetachedFromWindow() {
                if (this==fragmentView) stopMotion();
                super.onDetachedFromWindow();
            }
            @Override public boolean dispatchTouchEvent(MotionEvent event) {
                boolean used=super.dispatchTouchEvent(event);
                touched(event.getActionMasked());
                return used;
            }
        };
        root.setOrientation(LinearLayout.VERTICAL);
        pressed=stale=false;
        fragmentView=root;
        root.setBackgroundColor(getNavigationBarColor());
        ViewCompat.setOnApplyWindowInsetsListener(root,(v,insets) -> {
            v.setPadding(0,0,0,AndroidUtilities.getDefaultWindowInsets(insets,true).bottom);
            if (v!=fragmentView) return WindowInsetsCompat.CONSUMED;
            keyboard=insets.isVisible(WindowInsetsCompat.Type.ime());
            sizeGreeting();
            return WindowInsetsCompat.CONSUMED;
        });
        SizeNotifierFrameLayout content=new SizeNotifierFrameLayout(context) {
            @Override protected boolean isActionBarVisible() { return false; }
            @Override protected boolean isStatusBarVisible() { return false; }
        };
        Theme.loadWallpaper(false);
        android.graphics.drawable.Drawable wallpaper=Theme.getCachedWallpaper();
        content.setBackgroundImage(wallpaper==null?Theme.createDefaultWallpaper():wallpaper,Theme.isWallpaperMotion());
        root.addView(content,new LinearLayout.LayoutParams(-1,0,1));
        scroll=new RecyclerListView(context) {
            // The list marks a row it holds as pressed and clears that right before the release, for the buttons in it as well.
            // A button held a little longer than a moment then never gets its click. Only messages need the list for a long press.
            @Override protected boolean allowSelectChildAtPosition(View child) { return child instanceof ChatMessageCell; }
        };
        // Plain bubble touches are handled by the list, links and other targets by the cell.
        scroll.setOnItemLongClickListener((view,position,x,y) ->
            view instanceof ChatMessageCell cell && cell.isInsideBackground(x,y) && messageMenu(cell));
        scroll.setLayoutManager(layout=new LinearLayoutManager(context));
        scroll.setItemAnimator(null);
        scroll.setPadding(0,dp(8),0,dp(8));
        scroll.setClipToPadding(false);
        LinearLayout column=box(false);
        content.addView(column,LayoutHelper.createFrame(-1,-1));
        FrameLayout messages=new FrameLayout(context);
        column.addView(messages,new LinearLayout.LayoutParams(-1,0,1));
        messages.addView(scroll,LayoutHelper.createFrame(-1,-1));
        body=box(false);
        body.setPadding(dp(12),dp(6),dp(12),dp(6));
        scroll.setAdapter(adapter=new Messages());
        down=icon(R.drawable.ic_arrow_drop_down,R.string.HqAiDownChat,() -> {
            following=true;
            scroll.smoothScrollToPosition(adapter.getItemCount()-1);
        });
        down.setBackground(Theme.createRoundRectDrawable(dp(22),color(Theme.key_chat_inBubble)));
        down.setVisibility(View.GONE);
        messages.addView(down,LayoutHelper.createFrame(44,44,Gravity.BOTTOM|Gravity.RIGHT,0,0,12,8));
        scroll.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> {
            if (v!=scroll) return;
            sizeGreeting();
            updateMascot();
            if (b!=ob) {
                if (s.chat.turns.isEmpty() && body.getParent() instanceof View frame)
                    frame.setMinimumHeight(Math.max(0,scroll.getHeight()-dp(18)));
                bottom();
            }
        });
        scroll.addOnScrollListener(new RecyclerView.OnScrollListener(){
            @Override public void onScrollStateChanged(RecyclerView list,int state) {
                if (state==RecyclerView.SCROLL_STATE_DRAGGING) following=false;
                // Only a finger stops following. The way down is interrupted by every new line of the answer.
                if (state==RecyclerView.SCROLL_STATE_IDLE && !list.canScrollVertically(1)) following=true;
            }
            @Override public void onScrolled(RecyclerView list,int x,int y) {
                if (greeting!=null) updateMascot();
                down.setVisibility(!following && list.canScrollVertically(1)?View.VISIBLE:View.GONE);
            }
        });
        LinearLayout panel=box(false);
        column.addView(panel,new LinearLayout.LayoutParams(-1,-2));
        HorizontalScrollView strip=new HorizontalScrollView(context);
        strip.setHorizontalScrollBarEnabled(false);
        chips=box(true);
        strip.addView(chips);
        panel.addView(strip,new LinearLayout.LayoutParams(-1,-2));
        fileNotice=label(panel,getString(R.string.HqAiFileNotice),12,muted());
        fileNotice.setGravity(Gravity.CENTER);
        fileNotice.setVisibility(View.GONE);
        fileNotice.setPadding(dp(10),dp(4),dp(10),dp(4));
        fileNotice.setLayoutParams(LayoutHelper.createLinear(-2,-2,Gravity.CENTER_HORIZONTAL,8,2,8,0));
        fileNotice.setBackground(Theme.createRoundRectDrawable(dp(12),color(Theme.key_chat_messagePanelBackground)));
        field=new AssistantField(context,getResourceProvider());
        ChatInputViewsContainer island=new AssistantDictation.Island(field);
        panel.addView(island,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout row=box(true);
        row.setGravity(Gravity.BOTTOM);
        row.setMinimumHeight(dp(44));
        island.getInputIslandBubbleContainer().addView(row,LayoutHelper.createFrame(-1,-2,Gravity.BOTTOM,7,0,7,0));
        add=icon(R.drawable.msg_add,R.string.HqAiAttach,this::attachMenu);
        row.addView(add,LayoutHelper.createLinear(44,44));
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(8000)});
        row.addView(field,LayoutHelper.createLinear(0,-2,1f,Gravity.CENTER_VERTICAL));
        mic=icon(R.drawable.input_mic,R.string.HqAiDictate,()->voice.toggle(field));
        mic.setColorFilter(color(Theme.key_glass_defaultIcon));
        row.addView(mic,LayoutHelper.createLinear(38,44));
        send=icon(R.drawable.send_plane_24,R.string.HqAiSendChat,() -> {
            if (dictation.isBusy()) return;
            if (dictation.isListening()) { dictation.onRightButton(); return; }
            if (s.busy() && field.length()==0 && s.pendingFiles.isEmpty()) stopWork();
            else if (voiceEnabled && field.length()==0 && s.pendingFiles.isEmpty()) voice.toggle(field);
            else submit();
        });
        row.addView(send,LayoutHelper.createLinear(36,36,Gravity.BOTTOM,4,0,4,4));
        host=new AssistantDictation(this,content,island,field,add,send,mic,scroll);
        dictation=host.controller;
        voice=new AssistantVoice(this,dictation);
        voiceEnabled=AssistantVoice.available() && (Dictation.isSimulated() || DictationAsr.isAllowed(currentAccount));
        field.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence t,int a,int b,int c) {}
            public void onTextChanged(CharSequence t,int a,int b,int c) { voiceControls(); }
            public void afterTextChanged(Editable t) {}
        });
        voiceControls();
        send.setColorFilter(color(Theme.key_featuredStickers_buttonText));
        send.setBackground(Theme.createRoundRectDrawable(dp(18),color(Theme.key_chat_messagePanelSend)));
        cost=label(panel,"",12,muted());
        cost.setGravity(Gravity.CENTER);
        field.setText(retained);
        field.setSelection(Math.max(0,Math.min(caret,field.length())));
        cost.setBackgroundColor(color(Theme.key_chat_messagePanelBackground));
        return root;
    }

    @Override public void onResume() {
        super.onResume();
        moving=false;
        fragmentView.post(()->{ DigestPicker.restore(this); MissedPicker.restore(this); });
        if (voice!=null) voice.onResume();
        if (s==null || !s.valid()) { finishFragment(); return; }

        AndroidUtilities.requestAdjustResize(getParentActivity(),classGuid);
        s.listener=observer;
        AssistantNotice.clear(s.chat);
        readMascot();
        LiteMode.addOnPowerSaverAppliedListener(powerChanged);
        restoreDraft();
        AiSettings.learnLevels(()->{ if (fragmentView!=null && s!=null && s.valid()) render(); });
        if (attach!=0 && s.tools.available(attach)) {
            if (s.attachments().size()>=10 && !s.attachments().contains(attach)) select(new Conversation());
            s.attachTopic(attach,topic);
            attach=0;
            s.save();
        }
        render();
        if (first>=0) {
            layout.scrollToPositionWithOffset(first,offset);
            first=-1;
        }
        if (restoreMenu) {
            restoreMenu=false;
            scroll.post(()->{ if (isLastFragment()) attachMenu(); });
        }
        if (AiSettings.account.get("chatIntro").isEmpty()) {
            AlertDialog dialog=new AlertDialog.Builder(getContext(),getResourceProvider()).setTitle(getString(R.string.HqAiTitle))
                .setMessage(AiSettings.destination(getString(R.string.HqAiIntroChat))).setPositiveButton(getString(R.string.HqAiGot),(d,i) -> store("chatIntro","1"))
                .setNegativeButton(getString(R.string.HqAiCancel),(d,i) -> finishFragment()).create();
            showDialog(dialog);
            dialog.setCanceledOnTouchOutside(false);
            dialog.setCancelable(false);
        }
    }

    private void submit() {
        if (dictation.isBusy()) return;
        String text=field.getText().toString().trim();
        if (text.isEmpty() && s.pendingFiles.isEmpty() || !s.valid()) return;
        if (s.busy() && !s.canSkip() && s.queue.full()) { fileError(R.string.HqAiQueueFull); return; }
        if (text.isEmpty()) text=getString(R.string.HqAiInspect);
        if (dictation.isActive()) dictation.finishAll();
        field.setText("");
        ask(text);
    }

    void dictationChanged(DictationController source) {
        if (source!=dictation || voice==null) return;
        voice.activeChanged();
        voiceControls();
    }

    void sendDictation(DictationController source) {
        if (source==dictation) submit();
    }

    private void voiceControls() {
        if (dictation==null) return;
        boolean listening=dictation.isListening();
        // Keep the floating language and stop controls clear of chips and the last message.
        View island=host.getInputContainer();
        LinearLayout.LayoutParams params=(LinearLayout.LayoutParams)island.getLayoutParams();
        int reserve=dictation.isActive()?dp(36):0;
        if (params.topMargin!=reserve) {
            params.topMargin=reserve;
            island.setLayoutParams(params);
        }
        if (cost!=null) cost.setVisibility(dictation.isActive() || cost.length()==0?View.GONE:View.VISIBLE);
        boolean empty=field.length()==0 && s.pendingFiles.isEmpty();
        boolean stopping=!listening && s.busy() && empty;
        boolean record=!listening && !stopping && empty && voiceEnabled;
        mic.setVisibility(voiceEnabled && !record && !listening && !dictation.isBusy()?View.VISIBLE:View.GONE);
        send.setImageResource(stopping?R.drawable.filled_profile_stop_24:record?R.drawable.input_mic:R.drawable.send_plane_24);
        send.setContentDescription(getString(stopping?R.string.HqAiStop:record?R.string.HqAiDictate:R.string.HqAiSendChat));
    }

    private void destroyVoice() {
        if (voice==null) return;
        voice.destroy();
        voice=null;
        dictation=null;
        host=null;
    }

    @Override public void onThemeColorsChanged() {
        super.onThemeColorsChanged();
        if (host!=null) host.updateColors();
        if (mascot!=null && mascot!=Mascot.NONE) header.getAvatarImageView().setBackground(Theme.createRoundRectDrawable(dp(21),tint()));
    }

    @Override public boolean onBackPressed(boolean invoked) {
        if (!super.onBackPressed(invoked)) return false;
        if (dictation==null || !dictation.isActive()) return true;
        if (invoked && !host.closeMenu()) {
            if (dictation.isListening()) dictation.onCancel();
            else dictation.finishAll();
        }
        return false;
    }

    @Override public void onRequestPermissionsResultFragment(int code,String[] permissions,int[] results) {
        if (voice==null || !voice.onPermissionResult(code,permissions,results))
            super.onRequestPermissionsResultFragment(code,permissions,results);
    }

    @Override public void onFragmentDestroy() {
        LiteMode.removeOnPowerSaverAppliedListener(powerChanged);
        stopMotion();
        removeSidebar();
        for (Runnable clear:bindings.values()) clear.run();
        bindings.clear();
        if (!moving) {
            DigestPicker.close(this);
            MissedPicker.close(this);
            if (s!=null) s.restoreQueue();
        }
        destroyVoice();
        if (!moving && field!=null && s!=null && !s.closed) s.keepComposer(field.getText().toString());
        super.onFragmentDestroy();
    }

    @Override public void onPause() {
        LiteMode.removeOnPowerSaverAppliedListener(powerChanged);
        stopMotion();
        removeSidebar();
        if (voice!=null) voice.onPause();
        if (s!=null && s.listener==observer) s.listener=null;
        if (field!=null) AndroidUtilities.hideKeyboard(field);
        dots.stop();
        super.onPause();
    }

    void detachProvider() { if (s!=null) s.listener=null; }

    private void modelMenu() {
        List<String> rows=new ArrayList<>();
        rows.add(getString(R.string.HqAiModel));
        rows.add(getString(R.string.HqAiProviderTitle));
        if (!AiSettings.level(AiSettings.account.get("model")).isEmpty()) rows.add(getString(R.string.HqAiThoughts));
        choices(R.string.HqAiTitle,rows,index->{
            if (index==0) AiSettings.chooseModel(this,this::render);
            else if (index==2) AiSettings.chooseDepth(this,this::render);
            else {
                AiSettings.providers(this,()->{
                    if (!AiSettings.account.enabled()) { finishFragment(); return; }
                    s=ChatSession.get(currentAccount);
                    s.listener=observer;
                    field.setText("");
                    expanded.clear();
                    adapter.cache.clear();
                    render();
                    if (AiSettings.account.get("chatIntro").isEmpty())
                        showDialog(new AlertDialog.Builder(getContext()).setMessage(AiSettings.destination(getString(R.string.HqAiIntroChat)))
                            .setPositiveButton(getString(R.string.HqAiGot),(d,i)->store("chatIntro","1")).create());
                });
            }
        });
    }

    private void ask(String text) {
        if (s.busy() && !s.canSkip() && s.queue.full()) { fileError(R.string.HqAiQueueFull); return; }
        following=true;
        List<Attachment> files=new ArrayList<>(s.pendingFiles);
        s.pendingFiles.clear();
        s.ask(text,files);
    }

    private void select(Conversation c) {
        stopMotion();
        voice.interrupt();
        following=true;
        field.setText("");
        expanded.clear();
        adapter.cache.clear();
        s.select(c);
        restoreDraft();
    }

    private void stopWork() {
        if (DigestManager.progress(s.chat)!=null) {
            s.restoreQueue();
            DigestManager.stop(s.chat);
        } else s.stopByOwner();
        restoreDraft();
        render();
    }

    private void restoreDraft() {
        if (s==null || field==null) return;
        String restored=s.takeDraft();
        if (restored.isEmpty()) return;
        String current=field.getText().toString();
        InputFilter[] filters=field.getFilters();
        // Restoring several queued messages must not silently cut them at the composer limit.
        field.setFilters(new InputFilter[0]);
        field.setText(current+(current.isEmpty()?"":"\n\n")+restored);
        field.setFilters(filters);
        field.setSelection(field.length());
    }

    /** The list is held by its end. Somebody reading above must not see the text move while the answer grows. */
    private void keepPlace() {
        if (following || s.chat.turns.isEmpty()) return;
        int at=layout.findFirstVisibleItemPosition();
        View top=at<0?null:layout.findViewByPosition(at);
        if (top!=null) layout.scrollToPositionWithOffset(at,top.getTop()-scroll.getPaddingTop());
    }

    private void bottom() {
        if (!following || s.chat.turns.isEmpty()) return;
        scroll.post(() -> {
            if (following && !s.chat.turns.isEmpty() && adapter.getItemCount()>0) {
                int last=adapter.getItemCount()-1;
                View v=layout.findViewByPosition(last);
                View answer=layout.findViewByPosition(last-1);
                if (s.running() && s.waiting==null && answer instanceof ChatMessageCell cell && cell.botDraftTypingAnimator!=null
                        && !cell.botDraftTypingAnimator.isFinished() && cell.getHeight()>scroll.getHeight()) {
                    // A long block is laid out before the animator reveals it. Follow the visible
                    // part instead of jumping to an empty area below the typing cursor.
                    RichMessageLayout rich=cell.getMessageObject().richLayout;
                    if (rich!=null) {
                        var blocks=rich.getAnimatorBlocks();
                        int at=cell.botDraftTypingAnimator.getCurrentBlockIndex();
                        if (at>=0 && at<blocks.size() && blocks.get(at) instanceof RichMessageLayout.RichBlock block) {
                            scroll.scrollBy(0,Math.max(0,cell.getTop()+Math.round(block.currY)+block.currH+dp(28)-scroll.getHeight()));
                            return;
                        }
                    }
                }
                if (v==null) scroll.scrollToPosition(last);
                else scroll.scrollBy(0,Math.max(0,v.getBottom()-scroll.getHeight()+scroll.getPaddingBottom()));
            }
        });
    }

    private boolean pressed,stale;
    private final Runnable release=()->{
        pressed=false;
        if (!stale) return;
        stale=false;
        if (s!=null && s.listener==this.observer) render();
    };

    /** A redraw makes the buttons anew. Between the touch and the release it would swallow the tap. */
    private void touched(int action) {
        if (action==MotionEvent.ACTION_DOWN) {
            pressed=true;
            AndroidUtilities.cancelRunOnUIThread(release);
            AndroidUtilities.runOnUIThread(release,600);
        } else if (action==MotionEvent.ACTION_UP || action==MotionEvent.ACTION_CANCEL) {
            AndroidUtilities.cancelRunOnUIThread(release);
            // The click itself is already in the same queue.
            AndroidUtilities.runOnUIThread(release);
        }
    }

    private int recalled;
    private void render() {
        if (pressed && !s.closed) { stale=true; return; }
        if (s.closed) { stopMotion(); if (voice!=null) voice.interrupt(); scroll.setAdapter(null); chips.removeAllViews(); field.setText(""); finishFragment(); return; }
        restoreDraft();
        updateSidebar();
        if (recalled!=s.recalled) {
            recalled=s.recalled;
            adapter.cache.clear();
        }
        String model=AiSettings.account.get("model");
        ProviderApi.Ability info=AiSettings.account.ability(model);
        String notice="";
        if (Boolean.FALSE.equals(info.tools)) notice=getString(R.string.HqAiNoTools);
        Provider provider=AiSettings.account.provider();
        if (provider!=null && provider.local() && info.context>0 && info.context<16000)
            notice=(notice.isEmpty()?"":notice+"\n")+formatString(R.string.HqAiContext,info.context);
        cost.setText(notice);
        cost.setVisibility(notice.isEmpty()?View.GONE:View.VISIBLE);
        fileNotice.setText(AiSettings.destination(getString(R.string.HqAiFileNotice)));
        boolean busy=s.running() && s.waiting==null;
        header.setSubtitle(busy?(s.partial.isEmpty()?s.status:getString(R.string.HqAiWriting)).replace("…",""):model.isEmpty()?getString(R.string.HqAiAuto):model+(AiSettings.level(model).isEmpty()?"":" · "+AiSettings.level(model)));
        if (header.getSubtitleTextView() instanceof SimpleTextView sub) {
            dots.setColor(color(Theme.key_actionBarDefaultSubtitle));
            sub.setLeftDrawable(busy?dots:null);
            if (busy) dots.start(); else dots.stop();
        }
        body.removeAllViews();
        if (s.cards()) label(body,getString(R.string.HqAiDecision),14,muted());
        chips.removeAllViews();
        for (long d:s.attachments()) {
            TextView chip=button(chips,s.tools.title(d)+"  ×",() -> {
                s.detachChat(d); s.save(); render();
            });
            chip.setBackground(Theme.createRoundRectDrawable(dp(15),chipColor()));
            chip.setLayoutParams(LayoutHelper.createLinear(-2,-2,Gravity.CENTER_VERTICAL,4,0,4,0));
        }
        for (Attachment f:s.pendingFiles) fileChip(chips,f,true);
        fileNotice.setVisibility(s.pendingFiles.isEmpty()?View.GONE:View.VISIBLE);
        voiceControls();
        String digestProgress=DigestManager.progress(s.chat);
        send.setVisibility(View.VISIBLE);
        layout.setStackFromEnd(!s.chat.turns.isEmpty());
        if (greeting!=null && (digestProgress!=null || !s.chat.turns.isEmpty() || mascot==Mascot.NONE)) {
            stopMotion();
            greeting=null;
        }
        if (digestProgress!=null) label(body,digestProgress,16,blue());
        else if (s.chat.turns.isEmpty()) welcome();
        updateMascot();
        if (s.waiting!=null) consent(s.waiting);
        if (!s.running() && !s.chat.turns.isEmpty() && s.turn().unfinished && !s.more && s.error==0)
            label(body,getString(R.string.HqAiStopped),14,ink());
        if (!s.running() && !s.chat.turns.isEmpty()) {
            if (s.more || s.error!=0) {
                LinearLayout message=body;
                if (!s.more && mascot!=Mascot.NONE) {
                    LinearLayout row=box(true);
                    body.addView(row,LayoutHelper.createLinear(-1,-2));
                    BackupImageView face=new BackupImageView(getContext());
                    MascotPicker.image(face,mascot,Mascot.Pose.SORRY,true,40);
                    row.addView(face,LayoutHelper.createLinear(40,40,Gravity.TOP,0,4,8,0));
                    row.addView(message=box(false),LayoutHelper.createLinear(0,-2,1f));
                }
                label(message,AiSettings.destination(getString(s.more?R.string.HqAiRounds:s.error)),15,ink());
                if (!s.more && !s.detail.isEmpty()) label(message,formatString(R.string.HqAiErrorCode,s.detail),13,muted());
            }
            if (s.turn().unfinished) button(body,getString(s.more?R.string.HqAiMore:R.string.HqAiRetry),s::start);
        }
        body.setVisibility(body.getChildCount()==0?View.GONE:View.VISIBLE);
        body.setBackground(body.getChildCount()==0?null:Theme.createRoundRectDrawable(dp(18),color(Theme.key_chat_inBubble)));
        keepPlace();
        adapter.refresh();
        if (s.chat.turns.isEmpty()) layout.scrollToPositionWithOffset(0,0); else bottom();
    }

    private void readMascot() {
        mascot=MascotPicker.current();
        header.getAvatarImageView().setBackground(mascot==Mascot.NONE?null:Theme.createRoundRectDrawable(dp(21),tint()));
    }

    @Override public void onBecomeFullyVisible() {
        super.onBecomeFullyVisible();
        updateMascot();
    }

    private void stopMotion() {
        AndroidUtilities.cancelRunOnUIThread(changePose);
        if (motion!=null) {
            View v=(View)motion.getTarget();
            motion.cancel();
            motion=null;
            v.setRotation(0);
            v.setTranslationY(0);
        }
        if (jumping && greeting!=null) {
            greeting.animate().cancel();
            greeting.setScaleX(1);
            greeting.setScaleY(1);
            greeting.setTranslationY(0);
        }
        jumping=false;
    }

    private void updateMascot() {
        if (mascot==null || moving || isPaused() || s.listener!=observer || s.closed) { stopMotion(); return; }
        BackupImageView avatar=header.getAvatarImageView();
        boolean animate=mascot!=Mascot.NONE && fragmentView!=null && fragmentView.isShown()
            && MascotPicker.animate(avatar) && avatar.getGlobalVisibleRect(visiblePart);
        long now=SystemClock.elapsedRealtime();
        boolean working=s.busy(),failed=s.error!=0 || s.digestFailed;
        boolean stopped=!working && !failed && !s.chat.turns.isEmpty() && s.turn().unfinished;
        Mascot.Pose pose=Mascot.pose(working,s.waiting!=null || s.canSkip(),failed,stopped,animate?s.happyUntil:0,now);
        MascotPicker.image(avatar,mascot,pose,true,42);
        View target=pose==Mascot.Pose.THINK?avatar:greeting;
        if (!animate || target==null || !target.isShown() || !target.getGlobalVisibleRect(visiblePart)) {
            stopMotion();
            if (pose==Mascot.Pose.HAPPY) AndroidUtilities.runOnUIThread(changePose,s.happyUntil-now);
            return;
        }
        if (jumping || motion!=null && motion.getTarget()==target) return;
        stopMotion();
        boolean tilt=target==avatar;
        float amount=tilt?4:dp(4);
        motion=ObjectAnimator.ofFloat(target,tilt?View.ROTATION:View.TRANSLATION_Y,0,amount);
        motion.setInterpolator(t->(float)Math.sin(t*2*Math.PI));
        motion.setDuration(tilt?1600:3200);
        motion.setRepeatCount(ObjectAnimator.INFINITE);
        motion.start();
    }

    private void sizeGreeting() {
        if (greeting==null) return;
        int height=scroll.getHeight();
        int size=keyboard || height>0 && height<dp(460)?72:112;
        ViewGroup.LayoutParams params=greeting.getLayoutParams();
        if (params.width!=dp(size)) {
            params.width=params.height=dp(size);
            greeting.setLayoutParams(params);
        }
        MascotPicker.image(greeting,mascot,Mascot.Pose.HELLO,false,size);
    }

    private void pickMascot() {
        MascotPicker.show(this,()->{
            Mascot previous=mascot;
            readMascot();
            if (previous==mascot) return;
            if (s.error!=0 || s.chat.turns.isEmpty()) render();
            else updateMascot();
        });
    }

    private void jump() {
        if (jumping || greeting==null) return;
        if (!MascotPicker.animate(greeting)) { pickMascot(); return; }
        stopMotion();
        jumping=true;
        greeting.animate().translationY(-dp(7)).scaleX(1.06f).scaleY(1.06f).setDuration(100).withEndAction(()->
            greeting.animate().translationY(0).scaleX(1).scaleY(1).setDuration(110).withEndAction(()->{
                jumping=false;
                pickMascot();
            }).start()).start();
    }

    private void welcome() {
        String description=formatString(R.string.HqAiMascotChange,MascotPicker.name(mascot));
        if (mascot==Mascot.NONE) {
            ImageView bot=icon(R.drawable.msg_bot,R.string.HqAiTitle,this::pickMascot);
            bot.setContentDescription(description);
            bot.setBackground(Theme.createRoundRectDrawable(dp(30),tint()));
            body.addView(bot,LayoutHelper.createLinear(60,60,Gravity.CENTER_HORIZONTAL,0,6,0,4));
        } else {
            if (greeting==null) greeting=new BackupImageView(getContext());
            greeting.setContentDescription(description);
            greeting.setOnClickListener(v->jump());
            body.addView(greeting,LayoutHelper.createLinear(112,112,Gravity.CENTER_HORIZONTAL,0,10,0,4));
            sizeGreeting();
        }
        TextView title=label(body,getString(R.string.HqAiWelcome),23,ink());
        title.setGravity(Gravity.CENTER);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        for (int id:new int[]{R.string.HqAiSuggest1,R.string.HqAiSuggest2,R.string.HqAiSuggest3,R.string.HqAiSuggest4,R.string.HqAiSuggest5,R.string.HqAiNews})
            button(body,getString(id),() -> ask(getString(id)));
        List<Command> list=AiSettings.commands();
        if (!list.isEmpty()) {
            label(body,getString(R.string.HqAiCommands),14,muted()).setPadding(dp(4),dp(18),0,dp(4));
            for (Command c:list) button(body,c.title,() -> ask(c.prompt));
        }
    }

    private final class Entry {
        final Conversation.Turn turn;
        Action card;
        final int type;
        Entry(Conversation.Turn turn,int type) { this.turn=turn; this.type=type; }
    }

    private final class Messages extends RecyclerView.Adapter<Holder> {
        final List<Entry> rows=new ArrayList<>();
        final Map<Conversation.Turn,MessageObject> cache=new LinkedHashMap<Conversation.Turn,MessageObject>(16,.75f,true) {
            @Override protected boolean removeEldestEntry(Map.Entry<Conversation.Turn,MessageObject> e) { return size()>12; }
        };

        void refresh() {
            int old=rows.size();
            rows.clear();
            java.time.LocalDate prev=null;
            for (Conversation.Turn t:s.chat.turns) {
                java.time.LocalDate day=java.time.Instant.ofEpochSecond(t.date).atZone(java.time.ZoneId.systemDefault()).toLocalDate();
                if (!day.equals(prev)) rows.add(new Entry(t,2));
                prev=day;
                if (!t.files.isEmpty()) rows.add(new Entry(t,5));
                rows.add(new Entry(t,0));
                if (!t.answer.isEmpty() || !t.timeline.isEmpty() || !t.steps.isEmpty() || s.running() && t==s.turn() && s.waiting==null && (!s.cards() || !s.written().isEmpty()))
                    rows.add(new Entry(t,1));
                if (t.issue && !AssistantMarkup.digestNote(t.answer).isEmpty()) rows.add(new Entry(t,7));
                for (Action card:t.cards) {
                    Entry entry=new Entry(t,4);
                    entry.card=card;
                    rows.add(entry);
                }
            }
            int activeRow=rows.size()-1;
            for (Conversation.Turn pending:s.queue.items) {
                if (!pending.files.isEmpty()) rows.add(new Entry(pending,5));
                rows.add(new Entry(pending,0));
                rows.add(new Entry(pending,6));
            }
            rows.add(new Entry(null,3));
            if (old!=rows.size() || !s.running() || s.waiting!=null || s.chat.turns.isEmpty() || !s.turn().cards.isEmpty()) notifyDataSetChanged();
            else if (activeRow>=0) notifyItemChanged(activeRow);
        }

        @Override public int getItemCount() { return rows.size(); }
        @Override public int getItemViewType(int pos) { return rows.get(pos).type; }

        @Override public Holder onCreateViewHolder(ViewGroup parent,int type) {
            View v;
            if (type>=2) v=new FrameLayout(parent.getContext());
            else {
                ChatMessageCell cell=new ChatMessageCell(parent.getContext(),currentAccount,false,null,getResourceProvider());
                cell.setFullyDraw(true);

                cell.setDelegate(new ChatMessageCell.ChatMessageCellDelegate(){
                    @Override public boolean canPerformActions() { return true; }
                    @Override public void forceUpdate(ChatMessageCell view,boolean anchor,boolean byTop) {
                        MessageObject obj=view.getMessageObject();
                        if (!(view.getTag() instanceof Entry e) || obj==null || obj.messageOwner.rich_message==null) return;
                        for (TL_iv.PageBlock block:obj.messageOwner.rich_message.blocks) if (block instanceof TL_iv.pageBlockDetails details) {
                            if (details.open) expanded.add(e.turn); else expanded.remove(e.turn);
                        }
                        following=false;
                        obj.forceUpdate=true;
                        keepPlace();
                        view.setMessageObject(obj,null,false,false,false);
                        view.requestLayout();
                    }
                    @Override public void didLongPress(ChatMessageCell view,float x,float y) {
                        messageMenu(view);
                    }
                    @Override public void didPressUrl(ChatMessageCell view,CharacterStyle span,boolean hold) {
                        if (span instanceof URLSpan url) follow(url.getURL());
                        else if (span instanceof URLSpanMono mono) mono.copyToClipboard();
                    }
                });
                v=cell;
            }
            v.setLayoutParams(new RecyclerView.LayoutParams(-1,-2));
            return new Holder(v);
        }

        @Override public void onViewRecycled(Holder holder) { holder.itemView.setTag(null); }

        @Override public void onBindViewHolder(Holder holder,int pos) {
            Entry e=rows.get(pos);
            Conversation.Turn t=e.turn;
            View v=holder.itemView;
            Object old=v.getTag();
            v.setTag(e);
            if (v instanceof FrameLayout frame) {
                frame.removeAllViews();
                if (e.type==5) {
                    LinearLayout stack=box(false);
                    stack.setBackground(Theme.createRoundRectDrawable(dp(16),color(Theme.key_chat_outBubble)));
                    for (Attachment file:t.files) fileChip(stack,file,false);
                    frame.addView(stack,LayoutHelper.createFrame(-2,-2,Gravity.END,34,4,10,0));
                } else if (e.type==4) {
                    showAction(frame,e.card);
                } else if (e.type==6) {
                    LinearLayout pending=box(true);
                    pending.setGravity(Gravity.CENTER_VERTICAL);
                    TextView hint=label(pending,getString(R.string.HqAiQueued),13,muted());
                    hint.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
                    hint.setLayoutParams(LayoutHelper.createLinear(0,-2,1f));
                    pending.addView(icon(R.drawable.ic_close_white,R.string.HqAiCancel,()->{
                        int index=s.queue.items.indexOf(t);
                        if (index>=0) s.removePending(index);
                        render();
                    }),LayoutHelper.createLinear(48,48));
                    frame.addView(pending,LayoutHelper.createFrame(-1,-2,Gravity.END,34,0,10,0));
                } else if (e.type==7) {
                    TextView note=new TextView(getContext());
                    note.setText(AssistantMarkup.digestNote(t.answer));
                    note.setTextSize(13);
                    note.setTextColor(muted());
                    frame.addView(note,LayoutHelper.createFrame(-1,-2,Gravity.START,22,4,22,8));
                } else if (e.type==3) {
                    if (body.getParent() instanceof ViewGroup parent) parent.removeView(body);
                    boolean welcome=s.chat.turns.isEmpty();
                    frame.setMinimumHeight(welcome?Math.max(0,scroll.getHeight()-dp(18)):0);
                    frame.addView(body,LayoutHelper.createFrame(-1,-2,Gravity.CENTER,welcome?20:10,5,welcome?20:10,5));
                } else {
                    TextView text=new TextView(getContext());
                    text.setText(LocaleController.formatDateChat(t.date));
                    text.setTextSize(13);
                    text.setTextColor(color(Theme.key_chat_serviceText));
                    text.setBackground(Theme.createRoundRectDrawable(dp(15),color(Theme.key_chat_serviceBackground)));
                    text.setPadding(dp(12),dp(4),dp(12),dp(4));
                    frame.addView(text,LayoutHelper.createFrame(-2,-2,Gravity.CENTER,0,6,0,6));
                }
                return;
            }
            ChatMessageCell cell=(ChatMessageCell)v;
            if (e.type==0) { bind(cell,t,null,false); return; }
            boolean live=s.running() && t==s.turn();
            boolean settled=!live && !t.unfinished;
            if (settled && cache.containsKey(t)) {
                cell.draftAnimationsPool=null;
                cell.setMessageObject(cache.get(t),null,false,false,false);
                return;
            }
            if (!(old instanceof Entry before) || before.turn!=t) {
                TLGen_RichMessage placeholder=new TLGen_RichMessage();
                placeholder.blocks.add(AssistantMarkup.line("…"));
                bind(cell,t,placeholder,false);
            }
            String text=live?s.written():t.answer;
            boolean thinking=live && !s.cards() && text.isEmpty() && s.waiting==null;
            List<String> steps=t.shown();
            if (t.timeline.isEmpty()) for (Conversation.Step step:t.steps)
                steps.add(step.title+" · "+step.period+" · "+AssistantSheet.count(step.count,false));
            boolean worked=!t.timeline.isEmpty() || !t.steps.isEmpty() || live && !s.thought.isEmpty();
            String title=thinking?s.status:live && s.waiting!=null?getString(R.string.HqAiWaiting):worked?reviewed(t):"";
            String thought=live?AssistantMarkup.readable(s.thought):"";
            if (!thought.isEmpty()) steps.add(thought);
            boolean open=expanded.contains(t);
            AssistantMarkup markup=markup(false);
            Utilities.globalQueue.postRunnable(() -> {
                String body=t.issue?AssistantMarkup.digestBody(text):text;
                TLGen_RichMessage rich=markup.build(live?AssistantMarkup.preview(body):body,title,steps,thinking,open);
                AndroidUtilities.runOnUIThread(() -> {
                    if (v.getTag()!=e || s.closed || getParentActivity()==null) return;
                    keepPlace();
                    bind(cell,t,rich,live);
                    // A broken answer changes with the next attempt.
                    if (settled) cache.put(t,cell.getMessageObject());
                    bottom();
                });
            });
        }
    }

    private static final class Holder extends RecyclerView.ViewHolder {
        Holder(View view) { super(view); }
    }

    private void bind(ChatMessageCell cell,Conversation.Turn t,TLGen_RichMessage rich,boolean live) {
        TLRPC.TL_message m=new TLRPC.TL_message();
        m.out=rich==null;
        // The native draft animator indexes pending messages by their negative local id.
        int position=s.chat.turns.indexOf(t);
        if (position<0) position=s.chat.turns.size()+s.queue.items.indexOf(t);
        m.id=m.local_id=-(1+2*position+(m.out?0:1));
        m.date=t.date;
        m.dialog_id=s.owner;
        m.peer_id=s.tools.mc.getPeer(s.owner);
        m.from_id=new TLGen_Peer_peerUser();
        m.from_id.user_id=m.out?s.owner:0;
        m.message=m.out?t.question:"";
        m.media=new TLRPC.TL_messageMediaEmpty();
        m.flags=512|256;
        if (rich!=null) {
            if (live && !rich.blocks.isEmpty() && rich.blocks.get(0) instanceof TL_iv.pageBlockDetails) {
                // A collapsed timeline has already been shown. Animate only the answer below it.
                TL_iv.pageBlockGroup group=new TL_iv.pageBlockGroup();
                group.id="steps";
                group.no_animate=true;
                group.blocks.add(rich.blocks.set(0,group));
            }
            m.flags|=8192;
            m.rich_message=rich;
        }
        // This local preview uses the self peer, but unlike Saved Messages it has two sides.
        // ChatMessageCell clears the standard direction cache on every bind.
        MessageObject obj=new MessageObject(currentAccount,m,false,true) {
            @Override public boolean isOutOwner() { return messageOwner!=null && messageOwner.out; }
        };
        obj.isBotPendingDraft=live;
        if (!live) animations.removeAnimator(obj.getFromChatId(),m.id);
        cell.draftAnimationsPool=live?animations:null;
        obj.localFullWidthArticle=rich!=null;
        if (rich!=null) obj.parentWidth=scroll.getWidth();
        obj.resetLayout();
        cell.setMessageObject(obj,null,false,false,false);
        cell.requestLayout();
    }

    private AssistantMarkup markup(boolean export) {
        Map<String,String> labels=new HashMap<>();
        s.chat.chats.forEach((key,d) -> { if (s.tools.available(d)) labels.put("{{"+key+"}}",s.tools.title(d)); });
        s.chat.messages.forEach((n,key) -> { if (s.chat.linkable(n)) labels.put("["+n+"]","["+n+"]"); });
        Set<String> urls=new HashSet<>(s.addresses);
        for (Conversation.Turn t:s.chat.turns) AssistantMarkup.addresses(t.question,urls);
        return new AssistantMarkup(labels,urls,export);
    }

    private void follow(String url) {
        if (!url.startsWith(AssistantMarkup.LOCAL)) {
            if (url.startsWith("https://") || url.startsWith("http://")) org.telegram.messenger.browser.Browser.openUrl(getContext(),url);
            return;
        }
        String ref=url.substring(AssistantMarkup.LOCAL.length());
        String key;
        int id=0;
        if (ref.startsWith("[")) {
            int n=Integer.parseInt(ref.substring(1,ref.length()-1));
            String pair=s.chat.messages.get(n);
            if (!s.chat.linkable(n)) return;
            key=pair.split(":")[0];
            id=s.chat.before(key,n);
        } else key=ref.substring(2,ref.length()-2);
        Long d=s.chat.chats.get(key);
        if (d!=null && s.tools.available(d)) Assistant.jump(this,d,id);
    }

    private boolean messageMenu(ChatMessageCell cell) {
        if (!(cell.getTag() instanceof Entry e) || s.queue.items.contains(e.turn)
                || e.type!=0 && e.turn.answer.isEmpty() || getVisibleDialog()!=null) return false;
        menu(e.turn,e.type==0);
        return true;
    }

    private void menu(Conversation.Turn t,boolean mine) {
        int[] actions=mine?new int[]{R.string.HqAiCopy,R.string.HqAiEditPrompt}
            :new int[]{R.string.HqAiCopy,R.string.HqAiPickText,R.string.HqAiShareAnswer,R.string.HqAiSaveReply,R.string.HqAiRetry};
        String[] names=new String[actions.length];
        for (int i=0;i<names.length;i++) names[i]=getString(actions[i]);
        int[] icons=mine?new int[]{R.drawable.msg_copy,R.drawable.msg_edit}
            :new int[]{R.drawable.msg_copy,R.drawable.msg_select,R.drawable.msg_forward,R.drawable.msg_saved,R.drawable.msg_retry};
        showDialog(new AlertDialog.Builder(getContext(),getResourceProvider()).setItems(names,icons,(d,i) -> {
            if (!s.valid() || !s.chat.turns.contains(t)) return;
            if (mine && i==0) { AndroidUtilities.addToClipboard(t.question); return; }
            if (mine || i==4) {
                adapter.cache.clear();
                voice.interrupt();
                s.rewind(t,!mine);
                if (mine) {
                    for (Attachment file:t.files) if (file.attached()) s.pendingFiles.add(file);
                    field.setText(t.question);
                    render();
                    field.setSelection(field.length());
                    field.requestFocus();
                    AndroidUtilities.showKeyboard(field);
                }
                return;
            }
            AssistantMarkup parser=markup(i>=2);
            Utilities.globalQueue.postRunnable(() -> {
                TLGen_RichMessage rich=parser.build(t.answer,"",Collections.emptyList(),false,false);
                AndroidUtilities.runOnUIThread(() -> {
                    if (getParentActivity()==null || !s.valid() || !s.chat.turns.contains(t)) return;
                    if (i==2) pick(true,(id,notify,date,repeat) -> share(rich,id,notify,date,repeat));
                    else if (i==3) share(rich,s.owner,true,0,0);
                    else copy(rich,t.answer,i==1);
                });
            });
        }).create());
    }

    private void share(TLGen_RichMessage rich,long d,boolean notify,int date,int repeat) {
        if (!s.valid() || !s.tools.available(d) || s.tools.mc.getSendPaidMessagesStars(d)!=0
                || d<0 && !ChatObject.canSendPlain(s.tools.mc.getChat(-d))) {
            Toast.makeText(getContext(),getString(R.string.HqAiNoPeer),Toast.LENGTH_SHORT).show();
            return;
        }
        getSendMessagesHelper().sendMessage(SendMessagesHelper.SendMessageParams.ofRichMessage(rich,d,null,null,null,null,notify,date,repeat).keepDraft());
    }

    private void copy(TLGen_RichMessage rich,String source,boolean select) {
        CharSequence plain=source;
        String html=null;
        try {
            HashMap<Long,TL_iv.RichText> authors=new HashMap<>();
            ArrayList<BlockRow> rows=RichEditorListView.flattenForCopy(rich,authors);
            if (!rows.isEmpty()) html=RichHtml.serialize(rows,0,rows.size()-1,0,Integer.MAX_VALUE,authors);
            if (!TextUtils.isEmpty(html)) plain=androidx.core.text.HtmlCompat.fromHtml(html,androidx.core.text.HtmlCompat.FROM_HTML_MODE_COMPACT);
        } catch (RuntimeException ignored) {}
        if (!select) {
            if (html==null) AndroidUtilities.addToClipboard(plain);
            else AndroidUtilities.addToClipboard(plain,html);
            return;
        }
        TextView text=new TextView(getContext());
        text.setTextSize(SharedConfig.fontSize);
        text.setTextColor(ink());
        text.setTextIsSelectable(true);
        text.setPadding(dp(20),dp(14),dp(20),dp(14));
        text.setText(plain);
        showDialog(new AlertDialog.Builder(getContext(),getResourceProvider()).setView(text)
            .setPositiveButton(getString(R.string.Close),null).create());
    }

    private String when(int date,boolean day) {
        java.time.ZonedDateTime instant=java.time.Instant.ofEpochSecond(date).atZone(java.time.ZoneId.systemDefault());
        if (day && instant.toLocalDate().equals(java.time.LocalDate.now().plusDays(1)))
            return formatString(R.string.HqAiCardTomorrow,when(date,false));
        return instant
            .format(java.time.format.DateTimeFormatter.ofPattern(day?"HH:mm, d MMM":"HH:mm",LocaleController.getInstance().getCurrentLocale()));
    }

    private LinearLayout peer(LinearLayout card,long d) {
        LinearLayout row=box(true);
        card.addView(row,new LinearLayout.LayoutParams(-1,-2));
        if (s.tools.available(d)) {
            BackupImageView avatar=new BackupImageView(getContext());
            avatar.setRoundRadius(dp(18));
            AvatarDrawable placeholder=new AvatarDrawable();
            placeholder.setInfo(currentAccount,s.tools.mc.getUserOrChat(d));
            avatar.setForUserOrChat(s.tools.mc.getUserOrChat(d),placeholder);
            row.addView(avatar,LayoutHelper.createLinear(36,36,Gravity.CENTER_VERTICAL,0,0,8,0));
        }
        TextView name=label(row,!s.tools.available(d)?getString(R.string.HqAiNoPeer):
            d==s.owner?getString(R.string.HqAiCardSaved):s.tools.title(d),16,ink());
        name.setTypeface(AndroidUtilities.bold());
        name.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));
        row.setMinimumHeight(dp(48));
        row.setOnClickListener(v -> { if (s.tools.available(d)) Assistant.jump(this,d,0); });
        return row;
    }

    private int changeName(String kind) {
        return switch(kind) {
            case "archive" -> R.string.HqAiCardArchive;
            case "unarchive" -> R.string.HqAiCardUnarchive;
            case "mute" -> R.string.HqAiCardMute;
            case "unmute" -> R.string.HqAiCardSound;
            case "pin" -> R.string.HqAiExtraPin;
            case "unpin" -> R.string.HqAiExtraUnpin;
            case "mark_unread" -> R.string.HqAiExtraMarkUnread;
            case "remove_from_folder" -> R.string.HqAiExtraRemoveFromFolder;
            case "ghost_on" -> R.string.HqAiExtraGhostOn;
            case "ghost_off" -> R.string.HqAiExtraGhostOff;
            case "leave" -> R.string.HqAiExtraLeave;
            case "clear_history" -> R.string.HqAiExtraClearHistory;
            case "delete_chat" -> R.string.HqAiExtraDeleteChat;
            case "block" -> R.string.HqAiExtraBlock;
            case "unblock" -> R.string.HqAiExtraUnblock;
            case "folder_create" -> R.string.HqAiExtraFolderCreate;
            case "folder_rename" -> R.string.HqAiExtraFolderRename;
            case "folder_delete" -> R.string.HqAiExtraFolderDelete;
            case "msg_react" -> R.string.HqAiExtraMsgReact;
            case "msg_unreact" -> R.string.HqAiExtraMsgUnreact;
            case "msg_pin" -> R.string.HqAiExtraMsgPin;
            case "msg_unpin" -> R.string.HqAiExtraMsgUnpin;
            case "msg_save" -> R.string.HqAiExtraMsgSave;
            case "edit_message" -> R.string.HqAiExtraEditMessage;
            case "save_draft" -> R.string.HqAiExtraSaveDraft;
            case "create_poll" -> R.string.HqAiExtraCreatePoll;
            case "create_group" -> R.string.HqAiExtraCreateGroup;
            case "cancel_scheduled" -> R.string.HqAiExtraCancelScheduled;
            case "manage_digest" -> R.string.HqAiDigests;
            case "arrange_folders" -> R.string.HqAiArrange;
            case "open_chat" -> R.string.HqAiExtraOpenChat;
            default -> R.string.HqAiCardRead;
        };
    }

    private void fold(LinearLayout card,TextView text,Action x) {
        if (x.expanded) return;
        text.setMaxLines(12);
        TextView more=label(card,"",14,blue());
        more.setMinHeight(dp(48));
        more.setGravity(Gravity.CENTER_VERTICAL);
        more.setVisibility(View.GONE);
        text.post(()->{
            Layout lines=text.getLayout();
            if (lines==null || lines.getLineCount()<12) return;
            int hidden=text.length()-lines.getLineEnd(11);
            if (hidden<=0) return;
            more.setText(LocaleController.formatPluralString("HqAiCardMore",hidden));
            more.setVisibility(View.VISIBLE);
            more.setOnClickListener(v->{ x.expanded=true; text.setMaxLines(Integer.MAX_VALUE); more.setVisibility(View.GONE); });
        });
    }

    private void folderRow(LinearLayout card,Action batch,Action row) {
        LinearLayout title=box(true);
        card.addView(title,new LinearLayout.LayoutParams(-1,-2));
        if (batch.waiting()) {
            CheckBox check=new CheckBox(getContext());
            check.setChecked(row.enabled);
            check.setButtonTintList(ColorStateList.valueOf(blue()));
            check.setOnCheckedChangeListener((v,on)->{ if (batch.waiting()) { row.enabled=on; if (on && row.selected.isEmpty()) row.selected.addAll(row.peers); s.tools.check(batch,false); render(); } });
            title.addView(check);
        }
        String count=formatString(R.string.HqAiCardTotal,row.selected.size());
        TextView name=label(title,(row.emoji.isEmpty()?"📁":row.emoji)+" "+row.folder+" · "+count,16,ink());
        name.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));
        name.setTypeface(AndroidUtilities.bold());
        if (!batch.waiting()) {
            int status=switch(row.state) {
                case DONE -> R.string.HqAiCardDone;
                case FAILED -> R.string.HqAiCardFail;
                case RUNNING -> R.string.HqAiCardRun;
                default -> R.string.HqAiCardSkip;
            };
            label(card,getString(status),14,row.state==Action.State.FAILED?color(Theme.key_text_RedBold):muted());
            return;
        }
        label(title,row.expanded?"⌃":"⌄",18,blue()).setLayoutParams(LayoutHelper.createLinear(-2,-2));
        title.setMinimumHeight(dp(48));
        title.setOnClickListener(v->{row.expanded=!row.expanded;render();});
        label(card,getString(row.creating?R.string.HqAiArrangeNew:R.string.HqAiArrangeExisting),14,muted());
        if (row.enabled && row.overflow>0) label(card,formatString(R.string.HqAiFolderOverflow,row.overflow),14,color(Theme.key_text_RedBold));
        if (!row.expanded || !row.enabled) return;
        button(card,getString(R.string.HqAiArrangeName),()->{
            EditText field=new EditText(getContext());
            field.setSaveEnabled(false);
            field.setTextColor(ink());
            field.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            field.setText(row.folder);
            field.setSelection(field.length());
            showDialog(new AlertDialog.Builder(getContext(),getResourceProvider()).setTitle(getString(R.string.HqAiArrangeName))
                .setView(field).setPositiveButton(getString(R.string.HqAiCardSave),(d,i)->{
                    if (!batch.waiting() || !s.valid()) return;
                    String previous=row.folder;
                    row.folder=Conversation.text(field.getText().toString());
                    if (s.tools.check(batch,false)!=null) {
                        row.folder=previous;
                        s.tools.check(batch,false);
                        Toast.makeText(getContext(),getString(R.string.HqAiArrangeBad),Toast.LENGTH_LONG).show();
                    }
                    render();
                }).setNegativeButton(getString(R.string.HqAiCancel),null).create());
        });
        for (long id:row.peers) {
            LinearLayout line=peer(card,id);
            CheckBox box=new CheckBox(getContext());
            box.setChecked(row.selected.contains(id));
            box.setButtonTintList(ColorStateList.valueOf(blue()));
            box.setOnCheckedChangeListener((v,on)->{
                if (!batch.waiting()) return;
                if (on) row.selected.add(id); else row.selected.remove(id);
                row.enabled=!row.selected.isEmpty();
                s.tools.check(batch,false);
                render();
            });
            line.addView(box);
            line.setOnClickListener(v->box.toggle());
        }
    }

    private void showAction(FrameLayout frame,Action x) {
        LinearLayout card=box(false);
        card.setBackground(Theme.createRoundRectDrawable(dp(18),color(Theme.key_chat_inBubble)));
        card.setPadding(dp(14),dp(10),dp(14),dp(12));
        frame.addView(card,LayoutHelper.createFrame(-1,-2,Gravity.CENTER,9,4,16,4));
        String title=getString(x.kind.equals("remind")?R.string.HqAiRemind:R.string.HqAiCardSend);
        if (x.dialog==0) title=x.kind.equals("add_to_folder")?formatString(R.string.HqAiCardFolder,x.folder):
            x.date>0?formatString(R.string.HqAiCardUntil,when(x.date,true)):getString(changeName(x.kind))+" · "+formatString(R.string.HqAiCardTotal,x.selected.size());
        boolean delete=x.kind.equals("delete_messages"),forward=x.kind.equals("forward_messages");
        boolean danger=delete || ("manage_digest".equals(x.kind) && "delete".equals(x.newName)) || x.removes() || x.kind.equals("folder_delete") || x.kind.equals("cancel_scheduled");
        boolean named=x.messageAction() || x.folderAction() || x.kind.equals("open_chat") || x.kind.equals("create_group") || x.kind.equals("create_poll");
        if (named || "arrange_folders".equals(x.kind)) title=getString(changeName(x.kind));
        if (x.folderAction() || x.kind.equals("remove_from_folder"))
            title=getString(changeName(x.kind))+" · "+x.folder+(x.newName.isEmpty()?"":" → "+x.newName);
        if ("manage_digest".equals(x.kind)) title=getString(switch(x.newName) {
            case "pause" -> R.string.HqAiPauseDigest;
            case "delete" -> R.string.HqAiDeleteDigest;
            case "run_now" -> R.string.HqAiRunDigest;
            case "resume" -> R.string.HqAiResumeDigest;
            case "create" -> R.string.HqAiCreateDigest;
            default -> R.string.HqAiSaveDigest;
        })+" · "+(x.waiting() && x.digest!=null?DigestManager.title(x.digest):x.folder);
        boolean setting=x.kind.equals("change_setting"),screen=x.kind.equals("open_screen");
        if (setting || screen) title=new SettingActions(s.tools).title(x);
        if (!x.emoji.isEmpty()) title+=" "+x.emoji;
        if (delete || forward) title=formatString(delete?R.string.HqAiCardDelete:R.string.HqAiCardForward,AssistantSheet.count(x.count,false));
        TextView head=label(card,title,15,blue());
        head.setTypeface(AndroidUtilities.bold());
        head.setCompoundDrawablePadding(dp(8));
        head.setCompoundDrawablesWithIntrinsicBounds(danger?R.drawable.msg_delete:x.dialog==0?R.drawable.msg_select:R.drawable.msg_forward,0,0,0);
        if (danger) head.setTextColor(color(Theme.key_text_RedBold));
        head.getCompoundDrawables()[0].mutate().setTint(head.getCurrentTextColor());
        if (x.dialog!=0) peer(card,x.dialog);
        if (!TextUtils.isEmpty(x.topicTitle) && s.tools.available(x.dialog)) label(card,"# "+x.topicTitle,15,ink());
        if (x.as!=0 && x.as!=s.owner) label(card,formatString(R.string.HqAiCardAs,s.tools.title(x.as)),14,muted());
        boolean pending=x.waiting();
        TextView[] destructive={null};
        if (x.removes()) {
            int warning=switch(x.kind) {
                case "leave" -> R.string.HqAiLeaveHelp;
                case "clear_history" -> R.string.HqAiClearHelp;
                case "delete_chat" -> R.string.HqAiDeleteHelp;
                case "block" -> R.string.HqAiBlockHelp;
                default -> R.string.HqAiUnblockHelp;
            };
            label(card,getString(warning),14,color(Theme.key_text_RedBold));
            for (long id:x.arrived) if (s.tools.available(id))
                label(card,formatString(R.string.HqAiNewSince,s.tools.title(id)),15,color(Theme.key_text_RedBold));
        }
        if (x.kind.equals("folder_delete")) label(card,getString(R.string.HqAiFolderKeep),14,muted());
        if (x.kind.equals("msg_pin") && x.dialog>0 && x.dialog!=s.owner) label(card,getString(R.string.HqAiPinBoth),14,muted());
        if (pending && x.kind.equals("edit_message") && x.sources.stream().anyMatch(src->src.message.rich_message!=null || !src.message.entities.isEmpty()))
            label(card,getString(R.string.HqAiLoseStyle),14,color(Theme.key_text_RedBold));
        if (x.kind.equals("msg_pin")) label(card,getString(x.notify?R.string.HqAiWillNotify:R.string.HqAiNoNotify),14,muted());
        if (x.kind.equals("create_poll")) label(card,getString(x.anonymous?R.string.HqAiPollAnon:R.string.HqAiPollNamed)
            +" · "+getString(x.several?R.string.HqAiPollMulti:R.string.HqAiPollSingle),14,muted());
        if (pending && x.kind.equals("edit_message")) label(card,getString(R.string.HqAiBeforeEdit),14,muted());
        if (pending && x.kind.equals("save_draft") && !x.previous.isEmpty()) {
            label(card,getString(R.string.HqAiBeforeEdit),14,muted());
            fold(card,label(card,x.previous,15,ink()),x);
            label(card,getString(R.string.HqAiAfterEdit),14,muted());
        }
        if (setting) {
            SettingActions settings=new SettingActions(s.tools);
            String next=settings.display(x,x.text);
            label(card,x.previous.isEmpty()?next:settings.display(x,x.previous)+" → "+next,17,ink());
            label(card,getString(SettingActions.global(x.setting)?R.string.HqAiSettingGlobal:R.string.HqAiSettingAccount),14,muted());
        } else if ("manage_digest".equals(x.kind)) {
            if (pending && x.digest!=null) DigestPicker.card(this,card,x.digest,true,this::render);
        } else if ("arrange_folders".equals(x.kind)) {
            for (Action folder:x.folders) folderRow(card,x,folder);
        } else if (x.dialog==0) {
            if (pending && x.creating) label(card,formatString(R.string.HqAiCardNewFolder,x.folder),14,muted());
            for (long d:pending?x.peers:x.selected) {
                LinearLayout row=peer(card,d);
                if (!pending) continue;
                if (x.kind.equals("clear_history") || x.kind.equals("delete_chat"))
                    label(card,getString(x.localOnly.contains(d)?R.string.HqAiCardLocal:d<0?R.string.HqAiEveryone:R.string.HqAiBoth),13,muted());
                CheckBox check=new CheckBox(getContext());
                check.setChecked(x.selected.contains(d));
                check.setButtonTintList(ColorStateList.valueOf(blue()));
                check.setOnCheckedChangeListener((v,on)->{
                    if (!x.waiting()) return;
                    if (on) x.selected.add(d); else x.selected.remove(d);
                    if (destructive[0]!=null) removalButton(x,destructive[0]);
                    if (x.date==0 && !x.creating && !x.kind.endsWith("_folder"))
                        head.setText(getString(changeName(x.kind))+" · "+formatString(R.string.HqAiCardTotal,x.selected.size()));
                });
                row.addView(check);
                row.setOnClickListener(v->check.toggle());
            }
        }
        if (delete) label(card,x.local==0?getString(R.string.HqAiCardAll):x.local==x.count?
            getString(R.string.HqAiCardLocal):formatString(R.string.HqAiCardSome,AssistantSheet.count(x.local,false)),15,color(Theme.key_text_RedBold));
        if (pending && forward) button(card,getString(x.details?R.string.HqAiCardHide:R.string.HqAiCardList),()->{ x.details=!x.details; render(); });
        if (pending && (delete || !forward || x.details)) {
            long last=x.dialog;
            for (Action.Source source:x.sources) {
                if (!s.tools.available(source.peer)) continue;
                if (source.peer!=last) peer(card,last=source.peer);
                long author=source.message.from_id==null?source.peer:MessageObject.getPeerId(source.message.from_id);
                String name=source.message.out?getString(R.string.HqAiCardMe):s.tools.title(author);
                String quote=Conversation.text(source.text==null?"":source.text);
                TextView preview=label(card,"❯ "+name+" · "+quote,14,blue());
                if (delete) fold(card,preview,x); else preview.setMaxLines(3);
                preview.setOnClickListener(v->Assistant.jump(this,source.peer,source.id));
                if (delete && x.local>0 && x.local<x.count) label(card,getString(source.revoke?R.string.HqAiCardAll:R.string.HqAiCardLocal),13,muted());
            }
        }
        if (pending && x.kind.equals("edit_message")) label(card,getString(R.string.HqAiAfterEdit),14,muted());
        if (pending && x.editing) {
            EditText edit=new EditText(getContext());
            edit.setSaveEnabled(false);
            edit.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            edit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(4096)});
            edit.setMaxLines(10);
            edit.setTextColor(ink());
            edit.setText(x.draft==null?x.text:x.draft);
            edit.addTextChangedListener(new android.text.TextWatcher() {
                public void beforeTextChanged(CharSequence t,int a,int b,int c) {}
                public void onTextChanged(CharSequence t,int a,int b,int c) { x.draft=t.toString(); }
                public void afterTextChanged(Editable t) {}
            });
            edit.setSelection(edit.length());
            card.addView(edit,new LinearLayout.LayoutParams(-1,-2));
            button(card,getString(R.string.HqAiCardSave),()->{
                String value=Conversation.text(edit.getText().toString());
                if (value.isEmpty() || !x.waiting()) return;
                x.text=value;
                x.edited=!value.equals(x.original);
                x.editing=false; x.draft=null;
                AndroidUtilities.hideKeyboard(edit);
                render();
            });
            button(card,getString(R.string.HqAiCancel),()->{ x.editing=false; x.draft=null; AndroidUtilities.hideKeyboard(edit); render(); });
            edit.post(()->{edit.requestFocus(); AndroidUtilities.showKeyboard(edit);});
            return;
        }
        if (!setting && !x.text.isEmpty()) {
            TextView text=label(card,x.text,16,ink());
            fold(card,text,x);
        }
        for (String option:x.options) label(card,"○  "+option,15,ink());
        for (Attachment file:x.files) {
            fileChip(card,file,false);
            ViewGroup chip=(ViewGroup)card.getChildAt(card.getChildCount()-1);
            if (chip.getChildCount()>2) chip.removeViewAt(2);
        }
        if (!pending) {
            String result=switch(x.state) {
                case RUNNING -> getString(R.string.HqAiCardRun);
                case DONE -> !x.sends()?getString(R.string.HqAiCardDone):x.date>0?
                    formatString(R.string.HqAiCardPlan,when(x.date,true)):formatString(R.string.HqAiCardSent,when(x.finished,false));
                case DECLINED -> getString(R.string.HqAiCardStop);
                case SKIPPED -> getString(R.string.HqAiCardSkip);
                case UNKNOWN -> getString(R.string.HqAiCardUnknown);
                case FAILED -> getString(x.reason.equals("changed")?R.string.HqAiCardChanged:R.string.HqAiCardFail);
                default -> getString(R.string.HqAiCardStale);
            };
            if (!x.excluded.isEmpty()) {
                List<String> names=new ArrayList<>();
                for (long d:x.excluded) if (s.tools.available(d)) names.add(s.tools.title(d));
                label(card,formatString(R.string.HqAiExcluded,TextUtils.join(", ",names)),14,muted());
            }
            if ((x.state==Action.State.UNKNOWN || x.kind.equals("save_draft") && x.state==Action.State.DONE) && s.tools.available(x.dialog))
                button(card,getString(R.string.HqAiExtraOpenChat),()->Assistant.jump(this,x.dialog,0));
            if (x.undone) result=getString(R.string.HqAiCardUndone);
            if (x.undo!=null && (x.state==Action.State.DONE || x.state==Action.State.FAILED)) button(card,getString(R.string.HqAiCardUndo),()->{
                if (!s.valid() || x.undo==null) return;
                var undo=x.undo;
                x.undo=null;
                render();
                undo.accept(error->{
                    if (!s.valid()) return;
                    x.undone=error==null;
                    if (error!=null && getContext()!=null) Toast.makeText(getContext(),getString(R.string.HqAiCardChanged),Toast.LENGTH_LONG).show();
                    s.save();
                    s.update();
                });
            });
            label(card,result,15,x.state==Action.State.FAILED?color(Theme.key_text_RedBold):muted());
            return;
        }
        if (x.date>0 && x.sends()) button(card,formatString(R.string.HqAiCardAt,when(x.date,true)),()->
            AlertsCreator.createScheduleDatePickerDialog(getParentActivity(),x.dialog,x.date,0,true,(notify,date,repeat)->{
                if (x.waiting() && repeat==0 && date>getConnectionsManager().getCurrentTime()) { x.date=date; render(); }
            },()->{},new AlertsCreator.ScheduleDatePickerColors(getResourceProvider()),getResourceProvider()));
        String caption=delete || forward || named || "manage_digest".equals(x.kind)?title:getString(x.dialog==0?R.string.HqAiCardApply:x.kind.equals("remind")?R.string.HqAiRemind:R.string.HqAiSendChat);
        if (screen) caption=getString(R.string.Open);
        if (x.kind.equals("save_draft") && !x.previous.isEmpty()) caption=getString(R.string.HqAiReplaceDraft);
        TextView confirm=button(card,caption,()->{
            long dialog=x.dialog;
            int message=x.sources.isEmpty()?0:x.sources.get(0).id;
            boolean open=(x.kind.equals("open_chat") || screen) && x.waiting() && s.valid();
            s.decide(x,true,open?()->{
                if (!s.valid() || getParentActivity()==null || !isLastFragment()) return;
                if (screen) new SettingActions(s.tools).open(this,x);
                else Assistant.jump(this,dialog,message);
            }:null);
        });
        if (x.removes()) removalButton(x,destructive[0]=confirm);
        if ("arrange_folders".equals(x.kind)) {
            int count=(int)x.folders.stream().filter(f->f.enabled && !f.selected.isEmpty()).count();
            confirm.setText(formatString(R.string.HqAiArrangeCount,count));
            boolean fits=count>0 && x.folders.stream().noneMatch(f->f.enabled && f.overflow>0);
            confirm.setEnabled(fits);
            confirm.setAlpha(fits?1f:.45f);
        }
        confirm.setBackground(Theme.createRoundRectDrawable(dp(14),color(danger?Theme.key_text_RedBold:Theme.key_featuredStickers_addButton)));
        confirm.setTextColor(color(Theme.key_featuredStickers_buttonText));
        confirm.setGravity(Gravity.CENTER);
        if (!x.grant().isEmpty()) {
            TextView auto=label(card,getString(R.string.HqAiCardAuto),14,blue());
            auto.setMinHeight(dp(48));
            auto.setGravity(Gravity.CENTER);
            auto.setOnClickListener(v->showDialog(new AlertDialog.Builder(getContext(),getResourceProvider())
                .setTitle(getString(changeName(x.kind))).setMessage(getString(R.string.HqAiCardReset))
                .setNegativeButton(getString(R.string.HqAiCancel),null)
                .setPositiveButton(getString(R.string.HqAiAllow),(d,i)->{
                    if (s.valid() && x.waiting() && !x.selected.isEmpty()) {
                        store(s.grant(x.grant()),"yes");
                        s.decide(x,true);
                    }
                }).create()));
        }
        if (!setting && !x.text.isEmpty() && !x.kind.startsWith("create_")) button(card,getString(R.string.HqAiEditPrompt),()->{ x.editing=true; render(); }).setGravity(Gravity.CENTER);
        button(card,getString(R.string.HqAiCancel),()->s.decide(x,false)).setGravity(Gravity.CENTER);
        if (danger) card.bringChildToFront(confirm);
    }

    private void removalButton(Action x,TextView button) {
        button.setText(getString(changeName(x.kind))+" · "+x.selected.size());
        button.setEnabled(!x.selected.isEmpty());
        button.setAlpha(button.isEnabled()?1f:.45f);
    }

    private String reviewed(Conversation.Turn t) {
        Set<Long> unique=new HashSet<>();
        int count=0;
        for (Conversation.Step step:t.steps) { unique.add(step.dialog); count+=step.count; }
        String chats=AssistantSheet.count(unique.size(),true);
        String title=t.seconds>0?LocaleController.formatString(R.string.HqAiThoughtTime,t.seconds):getString(R.string.HqAiThoughts);
        return unique.isEmpty()?title:title+" · "+chats+" · "+AssistantSheet.count(count,false);
    }

    private void consent(List<Job> jobs) {
        LinearLayout card=box(false);

        card.setPadding(dp(14),dp(10),dp(14),dp(14));
        body.addView(card,new LinearLayout.LayoutParams(-1,-2));
        if (jobs.get(0).sort) {
            int total=jobs.get(0).limit;
            label(card,LocaleController.formatPluralString("HqAiSortAsk",total),17,ink()).setTypeface(AndroidUtilities.bold());
            label(card,AiSettings.destination(getString(R.string.HqAiSortRecipient)),14,muted());
            button(card,getString(R.string.HqAiAllow),()->s.decideSort(jobs,true,true)).setGravity(Gravity.CENTER);
            button(card,getString(R.string.HqAiSortTitles),()->s.decideSort(jobs,true,false)).setGravity(Gravity.CENTER);
            button(card,getString(R.string.HqAiSortDecline),()->s.decideSort(jobs,false,false)).setGravity(Gravity.CENTER);
            return;
        }
        if (jobs.get(0).news) {
            newsCard(card,jobs);
            return;
        }
        if (jobs.get(0).preview) {
            Job question=jobs.get(0);
            Set<Long> checked=question.selection(s.previewAsk);
            label(card,LocaleController.formatPluralString("HqAiPreviewAsk",s.previewAsk.size(),AssistantSheet.count(question.limit,false)),17,ink()).setTypeface(AndroidUtilities.bold());
            LinearLayout rows=box(false);
            TextView expand=button(card,getString(R.string.HqAiShowChats),()->{
                question.expanded=!question.expanded;
                rows.setVisibility(question.expanded?View.VISIBLE:View.GONE);
            });
            rows.setVisibility(question.expanded?View.VISIBLE:View.GONE);
            card.addView(rows,new LinearLayout.LayoutParams(-1,-2));
            TextView allow=button(card,getString(R.string.HqAiAllow),()->s.decide(jobs,checked,false));
            allow.setGravity(Gravity.CENTER);
            allow.setBackground(Theme.createRoundRectDrawable(dp(14),color(Theme.key_featuredStickers_addButton)));
            allow.setTextColor(color(Theme.key_featuredStickers_buttonText));
            allow.setEnabled(!checked.isEmpty());
            allow.setAlpha(checked.isEmpty()?.5f:1f);
            for (long id:s.previewAsk) {
                LinearLayout row=box(true);
                rows.addView(row,new LinearLayout.LayoutParams(-1,-2));
                AvatarDrawable placeholder=new AvatarDrawable();
                placeholder.setInfo(currentAccount,s.tools.mc.getUserOrChat(id));
                BackupImageView avatar=new BackupImageView(getContext());
                avatar.setForUserOrChat(s.tools.mc.getUserOrChat(id),placeholder);
                avatar.setRoundRadius(dp(18));
                row.addView(avatar,LayoutHelper.createLinear(36,36));
                CheckBox box=new CheckBox(getContext());
                box.setText(s.tools.title(id));
                box.setTextColor(ink());
                box.setButtonTintList(ColorStateList.valueOf(blue()));
                box.setChecked(checked.contains(id));
                box.setOnCheckedChangeListener((v,on)->{
                    if (on) checked.add(id); else checked.remove(id);
                    allow.setEnabled(!checked.isEmpty());
                    allow.setAlpha(checked.isEmpty()?.5f:1f);
                });
                row.addView(box,LayoutHelper.createLinear(0,-2,1f));
            }
            if (s.previewAsk.stream().allMatch(s.tools::publicChannel))
                button(card,getString(R.string.HqAiPublic),()->s.allowPublic(jobs,checked)).setGravity(Gravity.CENTER);
            button(card,getString(R.string.HqAiDeny),()->s.decide(jobs,Collections.emptySet(),false)).setGravity(Gravity.CENTER);
            return;
        }
        // One answer per chat, however many reads of it are waiting. 0 is a search in all chats.
        Map<Long,List<Job>> groups=new LinkedHashMap<>();
        for (Job job:jobs) groups.computeIfAbsent(job.dialog,id -> new ArrayList<>()).add(job);
        Set<Long> checked=jobs.get(0).selection(groups.keySet());
        boolean many=groups.size()>1,global=groups.containsKey(0L);
        List<TextView> yes=new ArrayList<>();
        if (many) label(card,getString(R.string.HqAiChooseChats),17,ink()).setTypeface(AndroidUtilities.bold());
        groups.forEach((id,list) -> {
            Set<String> words=new LinkedHashSet<>(),details=new LinkedHashSet<>();
            boolean read=false;
            for (Job job:list) {
                if (!job.search) read=true;
                else if (job.query!=null && !job.query.trim().isEmpty()) words.add("«"+job.query.trim()+"»");
                if (id!=0 || job.from!=0 || job.to!=0) details.add(job.range());
            }
            String query=TextUtils.join(", ",words);
            String title;
            if (id==0) title=query.isEmpty()?getString(R.string.HqAiGlobalAskEmpty):formatString(R.string.HqAiGlobalAsk,query);
            else if (read) title=formatString(R.string.HqAiReadAsk,s.tools.title(id));
            else title=query.isEmpty()?formatString(R.string.HqAiSearchAskEmpty,s.tools.title(id))
                :formatString(R.string.HqAiSearchAsk,query,s.tools.title(id));
            if (list.stream().anyMatch(job->job.scheduled))
                title=formatString(R.string.HqAiScheduledAsk,s.tools.title(id))+(list.stream().anyMatch(job->!job.scheduled)?"\n"+title:"");
            LinearLayout row=box(true);
            card.addView(row,new LinearLayout.LayoutParams(-1,-2));
            if (id!=0) {
                BackupImageView avatar=new BackupImageView(getContext());
                avatar.setRoundRadius(dp(18));
                AvatarDrawable placeholder=new AvatarDrawable();
                placeholder.setInfo(currentAccount,s.tools.mc.getUserOrChat(id));
                avatar.setForUserOrChat(s.tools.mc.getUserOrChat(id),placeholder);
                row.addView(avatar,LayoutHelper.createLinear(36,36,Gravity.CENTER_VERTICAL,0,0,8,0));
            }
            if (many) {
                CheckBox check=new CheckBox(getContext());
                check.setText(title);
                check.setTextColor(ink());
                check.setTextSize(16);
                check.setMinHeight(dp(48));
                check.setButtonTintList(ColorStateList.valueOf(blue()));
                check.setChecked(checked.contains(id));
                check.setOnCheckedChangeListener((v,on) -> {
                    if (on) checked.add(id); else checked.remove(id);
                    for (TextView b:yes) { b.setEnabled(!checked.isEmpty()); b.setAlpha(checked.isEmpty()?.5f:1f); }
                });
                row.addView(check,new LinearLayout.LayoutParams(-1,-2));
            } else label(row,title,17,ink()).setTypeface(AndroidUtilities.bold());
            if (!details.isEmpty()) label(card,TextUtils.join("\n",details),14,muted()).setPadding(many?dp(32):0,many?0:dp(5),0,dp(5));
        });
        if (global) label(card,getString(R.string.HqAiGlobalNote),14,muted());
        label(card,getString(R.string.HqAiUntilEnd),14,muted());
        TextView allow=button(card,getString(R.string.HqAiAllow),() -> s.decide(jobs,checked,false));
        allow.setBackground(Theme.createRoundRectDrawable(dp(14),color(Theme.key_featuredStickers_addButton)));
        allow.setTextColor(color(Theme.key_featuredStickers_buttonText));
        yes.add(allow);
        if (many || !global) yes.add(button(card,getString(many?R.string.HqAiAlwaysMany:R.string.HqAiAlways),() -> s.decide(jobs,checked,true)));
        if (jobs.stream().noneMatch(job->job.scheduled) && groups.keySet().stream().allMatch(s.tools::publicChannel))
            yes.add(button(card,getString(R.string.HqAiPublic),()->s.allowPublic(jobs,checked)));
        for (TextView b:yes) {
            b.setGravity(Gravity.CENTER);
            b.setEnabled(!checked.isEmpty());
            b.setAlpha(checked.isEmpty()?.5f:1f);
        }
        button(card,getString(R.string.HqAiDeny),() -> s.decide(jobs,Collections.emptySet(),false)).setGravity(Gravity.CENTER);
    }

    /** Before the reading it asks about the tab. When private channels are met without a decision, it asks about all of them at once. */
    private void newsCard(LinearLayout card,List<Job> jobs) {
        Job j=jobs.get(0);
        boolean closed=!j.closed.isEmpty(),both=closed || s.access().both();
        List<Long> names=s.closedNews(j);
        if (closed && names.isEmpty()) {
            // All of them were locked while the question was open.
            AndroidUtilities.runOnUIThread(()->s.decideNews(jobs,true,null));
            return;
        }
        label(card,getString(closed?R.string.HqAiNewsClosedAsk:R.string.HqAiNewsAsk),17,ink()).setTypeface(AndroidUtilities.bold());
        if (closed) label(card,closedText(j.opened,names),15,ink());
        label(card,AiSettings.destination(getString(R.string.HqAiNewsAskInfo)),14,muted());
        CheckBox always=new CheckBox(getContext());
        always.setText(getString(R.string.HqAiNewsAlways));
        always.setTextColor(ink());
        always.setTextSize(16);
        always.setMinHeight(dp(48));
        always.setButtonTintList(ColorStateList.valueOf(blue()));
        always.setChecked(j.remember);
        always.setOnCheckedChangeListener((v,on)->j.remember=on);
        card.addView(always,new LinearLayout.LayoutParams(-1,-2));
        TextView allow=button(card,getString(closed?R.string.HqAiNewsAdd:both?R.string.HqAiNewsAll:R.string.HqAiAllow),()->s.decideNews(jobs,true,both?true:null));
        allow.setBackground(Theme.createRoundRectDrawable(dp(14),color(Theme.key_featuredStickers_addButton)));
        allow.setTextColor(color(Theme.key_featuredStickers_buttonText));
        allow.setGravity(Gravity.CENTER);
        if (both) button(card,getString(R.string.HqAiNewsOpen),()->s.decideNews(jobs,true,false)).setGravity(Gravity.CENTER);
        if (!closed) button(card,getString(R.string.HqAiDeny),()->s.decideNews(jobs,false,null)).setGravity(Gravity.CENTER);
    }

    private String closedText(int opened,List<Long> closed) {
        List<String> titles=new ArrayList<>();
        for (long id:closed.subList(0,Math.min(5,closed.size()))) titles.add(s.tools.title(id));
        String names=TextUtils.join(", ",titles);
        if (closed.size()>titles.size()) names=formatString(R.string.HqAiNewsClosedMore,names,closed.size()-titles.size());
        return (opened==0?"":formatString(R.string.HqAiNewsClosedRead,opened)+"\n")+formatString(R.string.HqAiNewsClosedList,closed.size(),names);
    }

    private void store(String key,String value) {
        try { AiSettings.account.set(key,value); }
        catch (Http.Failure e) { Toast.makeText(getContext(),getString(R.string.HqAiStorage),Toast.LENGTH_SHORT).show(); }
    }

    private void choices(int title,List<String> rows,java.util.function.IntConsumer click) {
        AlertDialog.Builder b=new AlertDialog.Builder(getContext(),getResourceProvider()).setTitle(getString(title));
        if (rows.isEmpty()) b.setMessage(getString(R.string.HqAiNoneYet));
        else b.setItems(rows.toArray(new String[0]),(d,i) -> AndroidUtilities.runOnUIThread(() -> {
            if (getParentActivity()!=null && s.valid()) click.accept(i);
        }));
        showDialog(b.create());
    }

    private int chipColor() {
        return androidx.core.graphics.ColorUtils.compositeColors(tint(),color(Theme.key_chat_messagePanelBackground));
    }

    private void fileChip(LinearLayout list,Attachment file,boolean draft) {
        LinearLayout row=box(true);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8),dp(3),dp(6),dp(3));
        if (draft) row.setBackground(Theme.createRoundRectDrawable(dp(14),chipColor()));
        list.addView(row,LayoutHelper.createLinear(-2,-2,Gravity.CENTER_VERTICAL,3,3,3,3));
        ImageView image=new ImageView(getContext());
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if ("photo".equals(file.kind) && file.attached()) {
            android.graphics.BitmapFactory.Options options=new android.graphics.BitmapFactory.Options();
            options.inSampleSize=8;
            image.setImageBitmap(android.graphics.BitmapFactory.decodeByteArray(file.bytes,0,file.bytes.length,options));
        } else {
            image.setImageResource(R.drawable.msg_sendfile);
            image.setColorFilter(draft?blue():color(Theme.key_chat_outLoader));
        }
        row.addView(image,LayoutHelper.createLinear(34,34));
        LinearLayout detail=box(false);
        row.addView(detail,LayoutHelper.createLinear(-2,-2,Gravity.CENTER_VERTICAL,8,0,2,0));
        TextView name=label(detail,file.name,15,draft?ink():color(Theme.key_chat_outFileNameText));
        name.setSingleLine();
        name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        name.setMaxWidth(Math.max(dp(80),Math.min(dp(204),scroll.getWidth()-dp(166))));
        label(detail,file.attached()?AndroidUtilities.formatFileSize(file.size):getString(R.string.HqAiReattach),12,draft?muted():color(Theme.key_chat_outFileInfoText));
        boolean queued=s.queue.items.stream().anyMatch(t->t.files.contains(file));
        if (file.attached() && (draft || !queued)) {
            ImageView remove=icon(R.drawable.ic_close_white,R.string.Cancel,()->{
                if (!draft && (s.running() || s.queue.items.stream().anyMatch(t->t.files.contains(file)))) return;
                if (draft) s.pendingFiles.remove(file);
                else { file.detach(); s.save(); }
                render();
            });
            if (!draft) remove.setColorFilter(color(Theme.key_chat_outLoader));
            row.addView(remove,LayoutHelper.createLinear(48,48));
        }
    }

    private void attachMenu() {
        String[] labels={getString(R.string.HqAiPickChat),getString(R.string.HqAiPickPhoto),getString(R.string.HqAiPickFile)};
        plusDialog=showDialog(new AlertDialog.Builder(getContext(),getResourceProvider()).setItems(labels,new int[]{R.drawable.msg_discussion,R.drawable.msg_gallery,R.drawable.msg_sendfile},(d,i)->{
            if (i==0) { if (s.attachments().size()<10) attachChat(); else fileError(R.string.HqAiTen); return; }
            android.content.Intent intent=new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(android.content.Intent.CATEGORY_OPENABLE);
            intent.setType(i==1?"image/*":"*/*");
            intent.putExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE,true);
            picking=s.chat;
            try { startActivityForResult(intent,i==1?PICK_PHOTO:PICK_FILE); }
            catch (RuntimeException error) { fileError(R.string.HqAiFileError); }
        }).create());
    }

    private void fileError(int id) {
        Toast.makeText(ApplicationLoader.applicationContext,getString(id),Toast.LENGTH_SHORT).show();
    }

    @Override public void onActivityResultFragment(int code,int result,android.content.Intent data) {
        if (code!=PICK_FILE && code!=PICK_PHOTO) { super.onActivityResultFragment(code,result,data); return; }
        Conversation target=picking;
        picking=null;
        if (result!=android.app.Activity.RESULT_OK || data==null || s==null || target!=s.chat || !s.valid()) return;
        List<android.net.Uri> uris=new ArrayList<>();
        android.content.ClipData clip=data.getClipData();
        if (clip!=null) {
            if (clip.getItemCount()>Attachment.MAX_COUNT) { fileError(R.string.HqAiFileLimit); return; }
            for (int i=0;i<clip.getItemCount();i++) uris.add(clip.getItemAt(i).getUri());
        } else uris.add(data.getData());
        List<Attachment> current=new ArrayList<>(s.pendingFiles);
        for (Conversation.Turn t:target.turns) current.addAll(t.files);
        for (Conversation.Turn t:s.queue.items) current.addAll(t.files);
        Utilities.globalQueue.postRunnable(()->{
            List<Attachment> added=new ArrayList<>();
            try {
                for (android.net.Uri uri:uris) {
                    Attachment f=Attachment.load(ApplicationLoader.applicationContext,uri,code==PICK_PHOTO,current);
                    added.add(f);
                    current.add(f);
                }
                AndroidUtilities.runOnUIThread(()->{
                    if (target!=s.chat || !s.valid()) return;
                    Provider provider=AiSettings.account.provider();
                    for (Attachment file:added) if (!file.acceptedBy(provider)) {
                        fileError(R.string.HqAiFileModel);
                        return;
                    }
                    s.pendingFiles.addAll(added);
                    if (s.listener==observer) render();
                });
            } catch (Attachment.Failure error) {
                AndroidUtilities.runOnUIThread(()->fileError(switch(error.reason) {
                    case "too_large","too_many" -> R.string.HqAiFileLimit;
                    case "unsupported" -> R.string.HqAiFileType;
                    default -> R.string.HqAiFileError;
                }));
            }
        });
    }

    private void attachChat() {
        pick(false,(id,notify,date,repeat) -> {
            if (s.attachments().size()<10 && s.tools.available(id)) {
                s.attachTopic(id,0);
                s.save();
                render();
            }
        });
    }

    private interface Recipient { void accept(long id,boolean notify,int date,int repeat); }

    private void pick(boolean forwarding,Recipient selected) {
        android.os.Bundle args=new android.os.Bundle();
        args.putBoolean("onlySelect",true);
        args.putInt("dialogsType",forwarding?DialogsActivity.DIALOGS_TYPE_FORWARD:DialogsActivity.DIALOGS_TYPE_DEFAULT);
        DialogsActivity picker=new DialogsActivity(args) {
            @Override public ArrayList<TLGen_Dialog> getDialogsArray(int slot,int type,int folder,boolean frozen) {
                ArrayList<TLGen_Dialog> rows=new ArrayList<>(super.getDialogsArray(slot,type,folder,frozen));
                rows.removeIf(d->!(d instanceof TLGen_Dialog_dialogFolder) && !s.tools.available(d.id));
                return rows;
            }
        };
        Toast.makeText(getContext(),getString(R.string.HqAiSecretUnavailable),Toast.LENGTH_SHORT).show();
        picker.setDelegate((fragment,ids,message,param,notify,date,repeat,topics) -> {
            if (ids.size()!=1 || !s.valid()) return false;
            long d=ids.get(0).dialogId;
            if (!s.tools.available(d) || ids.get(0).topicId!=0) {
                Toast.makeText(getContext(),getString(R.string.HqAiNoPeer),Toast.LENGTH_SHORT).show();
                return false;
            }
            fragment.finishFragment();
            selected.accept(d,notify,date,repeat);
            return true;
        });
        presentFragment(picker);
    }

    private void permissions() {
        String all=AiSettings.account.get("permissions");
        List<String> names=new ArrayList<>();
        List<String> ids=new ArrayList<>();
        Matcher m=Pattern.compile("\\|"+s.owner+"/(s?)(-?\\d+)\\|").matcher(all);
        while (m.find()) {
            long id=Long.parseLong(m.group(2));
            if (!s.tools.available(id)) continue;
            ids.add(m.group());
            String scope=m.group(1).isEmpty()?"":getString(R.string.ScheduledMessages)+" · ";
            names.add(scope+s.tools.title(id)+" · "+getString(R.string.HqAiRevoke));
        }
        List<String> grants=new ArrayList<>();
        for (String kind:new String[]{"archive","unarchive","mute","unmute","mark_read","mark_unread","pin","unpin"})
            if (AiSettings.account.get(s.grant(kind)).equals("yes")) {
                grants.add(kind);
                names.add(getString(changeName(kind))+" · "+getString(R.string.HqAiRevoke));
            }
        boolean enabled="yes".equals(AiSettings.account.get(s.publicGrant()));
        if (all.contains("|"+s.owner+"/") || !grants.isEmpty() || enabled || s.access().tab() || s.access().remembered()!=null
                || s.history.stream().anyMatch(c->c.global || c.news || c.newsClosed!=null || !c.granted.isEmpty() || !c.scheduledGranted.isEmpty() || !c.attached.isEmpty()))
            names.add(getString(R.string.HqAiForget));
        int channel=names.size();
        names.add(getString(R.string.HqAiPublic)+" · "+getString(enabled?R.string.HqAiYes:R.string.HqAiDeny));
        names.add(getString(R.string.HqAiNewsTab)+" · "+getString("yes".equals(AiSettings.account.get(s.access().tabKey()))?R.string.HqAiYes:R.string.HqAiDeny));
        LinearLayout rows=box(false);
        AlertDialog dialog=new AlertDialog.Builder(getContext(),getResourceProvider())
            .setTitle(getString(R.string.HqAiPermissions)).setView(rows).create();
        org.telegram.ui.Cells.TextCheckCell access=new org.telegram.ui.Cells.TextCheckCell(getContext(),getResourceProvider());
        access.setTextAndValueAndCheck(getString(R.string.HqAiFullAccess),AiSettings.destination(getString(R.string.HqAiFullAccessInfo)),
            AiSettings.account.fullAccess(s.owner),true,true);
        access.setOnClickListener(v->{
            if (!s.valid()) return;
            try {
                AiSettings.account.fullAccess(s.owner,!access.isChecked());
                dialog.dismiss();
                permissions();
            } catch (Http.Failure error) { AiSettings.changed(R.string.HqAiSave); }
        });
        rows.addView(access,new LinearLayout.LayoutParams(-1,-2));
        for (int position=0;position<names.size();position++) {
            // The two switches come first, then the permissions given one by one.
            int index=position<2?channel+position:position-2;
            TextView item=label(rows,names.get(index),16,index>=channel?ink():color(Theme.key_text_RedBold));
            item.setPadding(dp(21),dp(12),dp(21),dp(12));
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setMinHeight(dp(48));
            item.setBackground(Theme.getSelectorDrawable(false));
            item.setOnClickListener(v->{
                dialog.dismiss();
                AndroidUtilities.runOnUIThread(()->{
                    if (getParentActivity()!=null && s.valid()) changePermission(index,channel,enabled,ids,grants);
                });
            });
            if (index==channel+1) rows.addView(closedSwitch(dialog),new LinearLayout.LayoutParams(-1,-2));
        }
        showDialog(dialog);
    }

    /** The usual switch cell keeps its title in one line, a narrow phone cuts this one. */
    private View closedSwitch(AlertDialog dialog) {
        boolean on=Boolean.TRUE.equals(s.access().remembered());
        LinearLayout row=box(true),text=box(false);
        row.setPadding(dp(21),dp(6),dp(21),dp(6));
        row.setBackground(Theme.getSelectorDrawable(false));
        label(text,getString(R.string.HqAiNewsClosed),16,ink()).setPadding(0,dp(5),0,0);
        label(text,getString(Boolean.FALSE.equals(s.access().remembered())?R.string.HqAiNewsClosedNever:R.string.HqAiNewsClosedInfo),13,muted()).setPadding(0,dp(2),0,dp(5));
        row.addView(text,LayoutHelper.createLinear(0,-2,1f));
        org.telegram.ui.Components.Switch check=new org.telegram.ui.Components.Switch(getContext(),getResourceProvider());
        check.setColors(Theme.key_switchTrack,Theme.key_switchTrackChecked,Theme.key_windowBackgroundWhite,Theme.key_windowBackgroundWhite);
        check.setChecked(on,false);
        row.addView(check,LayoutHelper.createLinear(37,20,Gravity.CENTER_VERTICAL,12,0,0,0));
        row.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View view,android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(view,info);
                info.setClassName("android.widget.Switch");
                info.setCheckable(true);
                info.setChecked(on);
            }
        });
        row.setOnClickListener(v->{
            if (!s.valid()) return;
            try {
                s.access().closed(!on,s.history);
                s.save();
                dialog.dismiss();
                permissions();
            } catch (Http.Failure error) { AiSettings.changed(R.string.HqAiSave); }
        });
        return row;
    }

    private void changePermission(int i,int channel,boolean enabled,List<String> ids,List<String> grants) {
        if (i==channel) {
            store(s.publicGrant(),enabled?null:"yes");
            permissions();
            return;
        }
        if (i==channel+1) {
            boolean allowed="yes".equals(AiSettings.account.get(s.access().tabKey()));
            store(s.access().tabKey(),allowed?null:"yes");
            if (allowed) { s.chat.news=false; s.save(); }
            permissions();
            return;
        }
        if (i>=ids.size() && i<ids.size()+grants.size()) {
            store(s.grant(grants.get(i-ids.size())),null);
            permissions();
            return;
        }
        if (i>=ids.size()) {
            try { ChatSession.resetPermissions(s.owner); }
            catch (Http.Failure error) { AiSettings.changed(R.string.HqAiSave); }
        } else store("permissions",AiSettings.account.get("permissions").replace(ids.get(i),""));
        permissions();
    }

    private LinearLayout historyRows(boolean left) {
        LinearLayout rows=box(false);
        if (left) {
            rows.setGravity(Gravity.TOP);
            LinearLayout top=box(true);
            rows.addView(top,new LinearLayout.LayoutParams(-1,ActionBar.getCurrentActionBarHeight()));
            top.addView(icon(R.drawable.ic_ab_back,R.string.HqAiClose,this::finishFragment),LayoutHelper.createLinear(48,48));
            TextView title=label(top,getString(R.string.HqAiHistory),18,ink());
            title.setTypeface(AndroidUtilities.bold());
            title.setLayoutParams(LayoutHelper.createLinear(0,-2,1f));
            button(rows,getString(R.string.HqAiNew),()->select(new Conversation()));
        }
        rows.setPadding(dp(16),0,dp(16),dp(10));
        for (Conversation c:new ArrayList<>(s.history)) {
            LinearLayout row=box(true);
            LinearLayout.LayoutParams place=new LinearLayout.LayoutParams(-1,-2);
            place.topMargin=dp(6);
            rows.addView(row,place);
            TextView title=label(row,c.turns.isEmpty()?getString(R.string.HqAiNew):c.turns.get(0).question,16,ink());
            if (left && c==s.chat) row.setBackground(Theme.createRoundRectDrawable(dp(12),tint()));
            title.setPadding(dp(13),dp(5),dp(13),dp(5));
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setMinHeight(dp(50));
            title.setGravity(Gravity.CENTER_VERTICAL);
            title.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));
            title.setOnClickListener(v->{ dismissCurrentDialog(); if (s.valid() && c!=s.chat) select(c); });
            ImageView remove=icon(R.drawable.msg_delete,R.string.HqAiRemove,()->remove(c));
            remove.setColorFilter(color(Theme.key_text_RedBold));
            row.addView(remove,LayoutHelper.createLinear(48,48));
        }
        button(rows,getString(R.string.HqAiRemoveAll),()->remove(null)).setTextColor(color(Theme.key_text_RedBold));
        return rows;
    }

    private void history() {
        showDialog(new AlertDialog.Builder(getContext(),getResourceProvider()).setTitle(getString(R.string.HqAiHistory)).setView(historyRows(false)).create());
    }

    private void remove(Conversation c) {
        dismissCurrentDialog();
        int title=c==null?R.string.HqAiRemoveAll:R.string.HqAiRemove;
        showDialog(new AlertDialog.Builder(getContext(),getResourceProvider()).setTitle(getString(title))
            .setNegativeButton(getString(R.string.HqAiCancel),null)
            .setPositiveButton(getString(title),(d,k)->{
                if (!s.valid()) return;
                if (c==null) s.history.forEach(DigestManager::discard); else DigestManager.discard(c);
                if (c==null) s.history.forEach(AssistantNotice::clear); else AssistantNotice.clear(c);
                if (c==null) s.history.clear(); else s.history.remove(c);
                if (!s.history.contains(s.chat)) select(s.history.isEmpty()?new Conversation():s.history.get(0));
                else { s.save(); render(); }
            }).create());
    }
}
