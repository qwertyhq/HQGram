/*
 * PDF viewer inspired by exteraGram for Android.
 * Copyright @exteraGram, 2022-2026.
 * Licensed under the GNU GPL v. 3 or later.
 * Изменено для HQGram.
 */
package com.radolyn.ayugram.pdf;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.os.Build;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import org.telegram.messenger.*;
import org.telegram.ui.ActionBar.*;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Cells.TextInfoPrivacyCell;
import com.radolyn.ayugram.ui.AyuPaneDialogs;
import java.io.File;
import java.util.*;
import static org.telegram.messenger.LocaleController.getString;
import static org.telegram.messenger.LocaleController.formatString;
import static org.telegram.messenger.AndroidUtilities.dp;

/** Native fragment. Its document state survives Telegram moving it between Fold panes. */
public final class PdfViewer extends BaseFragment implements PdfClient.Listener {
    final boolean besideChat;
    private final MessageObject message;
    private final File file;
    private final long owner;
    private PdfClient client;
    private PdfPageView pageView;
    private TextView status,counter;
    private Bitmap picture;
    private int page,pages,generation;
    private boolean moving,destroyed,loading;
    private FlagSecureReason flagSecure;
    private float[] position;
    private String query="";
    private final Map<Dialog,Runnable> bindings=new IdentityHashMap<>();
    private Dialog textDialog;
    private final Runnable guard=new Runnable() {
        @Override public void run() {
            if (moving) return;
            if (!available()) {
                close();leave();
                if (getParentLayout()!=null) AndroidUtilities.runOnUIThread(this,500);
                return;
            }
            if (flagSecure!=null) {
                if (isPaused && !isLastFragment()) flagSecure.detach();
                flagSecure.invalidate();
            }
            if (!canCopy() && textDialog!=null) { textDialog.dismiss();textDialog=null; }
            AndroidUtilities.runOnUIThread(this,500);
        }
    };
    PdfViewer(MessageObject message,File file,boolean besideChat) {
        this.message=message;this.file=file;this.besideChat=besideChat;
        setCurrentAccount(message.currentAccount);
        owner=UserConfig.getInstance(currentAccount).getClientUserId();
    }
    private boolean available() {
        return !destroyed && owner!=0 && owner==UserConfig.getInstance(currentAccount).getClientUserId()
            && HqPdf.available(message) && !SharedConfig.appLocked && !SharedConfig.isWaitingForPasscodeEnter;
    }
    /** Closes this screen, never the one above it. A running animation has to end first, the guard tries again. */
    private void leave() {
        INavigationLayout layout=getParentLayout();
        if (layout==null || layout.checkTransitionAnimation() || getParentLayout()==null
                || layout.isTransitionAnimationInProgress() || layout.isSwipeInProgress()) return;
        if (isLastFragment()) finishFragment();else removeSelfFromStack(true);
    }
    private boolean canCopy() { return available() && HqPdf.copyable(message); }
    public void movingPane() {
        moving=true;
        if (pageView!=null) position=pageView.position();
        AndroidUtilities.cancelRunOnUIThread(guard);
        dismissCurrentDialog();textDialog=null;
        AndroidUtilities.runOnUIThread(()->{
            if (moving && getParentLayout()==null) close();
        },1000);
    }
    /** Moving between panes destroys the fragment first, and a finished fragment ignores its back button. */
    @Override public boolean onFragmentCreate() {
        isFinished=false;finishing=false;
        return super.onFragmentCreate();
    }
    /** The parent layout keeps the place for the system bar and paints it in the color of the last row. */
    @Override public int getNavigationBarColor() {
        return Theme.getColor(Build.VERSION.SDK_INT<35?Theme.key_windowBackgroundGray:Theme.key_windowBackgroundWhite,getResourceProvider());
    }
    @Override public View createView(Context context) {
        destroyed=false;
        if (flagSecure!=null) flagSecure.detach();
        flagSecure=new FlagSecureReason(getParentActivity().getWindow(),()->!HqPdf.canExport(message));
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setTitle(file.getName());
        actionBar.setAllowOverlayTitle(true);
        ActionBarMenuItem menu=actionBar.createMenu().addItem(0,R.drawable.ic_ab_other);
        menu.addSubItem(1,R.drawable.msg_calendar2,getString(R.string.HqPdfGoto));
        if (Build.VERSION.SDK_INT>=35) {
            menu.addSubItem(2,R.drawable.msg_search,getString(R.string.HqPdfSearch));
            menu.addSubItem(3,R.drawable.msg_copy,getString(R.string.HqPdfSelect));
        }
        if (HqPdf.canExport(message)) menu.addSubItem(4,R.drawable.msg_openin,getString(R.string.HqPdfExternal));
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override public void onItemClick(int id) {
                if (id==-1) finishFragment();
                else if (id==1) goToPage();
                else if (id==2) search();
                else if (id==3) selectText();
                else if (id==4 && available()) HqPdf.external(PdfViewer.this,message);
            }
        });
        LinearLayout root=new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundGray,getResourceProvider()));
        fragmentView=root;
        FrameLayout content=new FrameLayout(context);
        root.addView(content,new LinearLayout.LayoutParams(-1,0,1));
        pageView=new PdfPageView(context);
        content.addView(pageView,new FrameLayout.LayoutParams(-1,-1));
        pageView.bitmap(picture,false);pageView.position(position);
        status=new TextView(context);
        status.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText,getResourceProvider()));
        status.setTextSize(16);status.setPadding(dp(24),dp(12),dp(24),dp(12));status.setGravity(Gravity.CENTER);
        content.addView(status,new FrameLayout.LayoutParams(-1,-2,Gravity.CENTER));
        LinearLayout controls=new LinearLayout(context);
        controls.setGravity(Gravity.CENTER);controls.setPadding(dp(8),dp(4),dp(8),dp(4));
        controls.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite,getResourceProvider()));
        root.addView(controls,new LinearLayout.LayoutParams(-1,-2));
        control(controls,"‹",()->load(page-1,true)).setContentDescription(getString(R.string.AccDescrPrevious));
        counter=control(controls,"",this::goToPage);
        counter.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));
        control(controls,"›",()->load(page+1,true)).setContentDescription(getString(R.string.Next));
        if (Build.VERSION.SDK_INT<35) {
            TextInfoPrivacyCell note=new TextInfoPrivacyCell(context,getResourceProvider());
            note.setText(getString(R.string.HqPdfTextUnavailable));
            root.addView(note,new LinearLayout.LayoutParams(-1,-2));
        }
        updateCounter();
        if (client==null) {
            loading=true;status.setText(getString(R.string.Loading));
            client=new PdfClient(context,file,this);client.start();
        } else if (pages>0 && picture==null && !loading) load(page,false);
        else status.setVisibility(loading?View.VISIBLE:View.GONE);
        return root;
    }
    private TextView control(LinearLayout row,String text,Runnable action) {
        TextView v=new TextView(row.getContext());v.setText(text);v.setTextSize(18);v.setGravity(Gravity.CENTER);
        v.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText,getResourceProvider()));
        v.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector,getResourceProvider()),2));
        v.setMinHeight(dp(48));v.setPadding(dp(8),dp(8),dp(8),dp(8));
        row.addView(v,new LinearLayout.LayoutParams(dp(54),-2));
        v.setOnClickListener(a->action.run());return v;
    }
    private void updateCounter() {
        if (counter!=null) counter.setText(pages>0?formatString(R.string.HqPdfCounter,page+1,pages):"—");
    }
    @Override public void opened(int count) {
        if (!available()) { guard.run();return; }
        pages=count;loading=false;load(Math.min(page,pages-1),false);
    }
    @Override public void failed() {
        if (client!=null) client.close();
        loading=false;
        if (status!=null) { status.setText(getString(R.string.HqPdfError));status.setVisibility(View.VISIBLE); }
        if (pageView!=null) pageView.bitmap(null,false);
        if (picture!=null) { picture.recycle();picture=null; }
        client=null;
    }
    private void load(int next,boolean reset) {
        if (!available() || client==null || pages==0 || loading || next<0 || next>=pages) return;
        generation++;page=next;loading=true;updateCounter();
        if (status!=null) { status.setText(getString(R.string.Loading));status.setVisibility(View.VISIBLE); }
        if (pageView!=null) pageView.setVisibility(View.INVISIBLE);
        int width=pageView==null?1080:Math.max(dp(360),pageView.getWidth()*2);
        client.render(page,width,bitmap->{
            if (!available()) { if (bitmap!=null) bitmap.recycle();return; }
            loading=false;
            // One broken page must not take the others away: a dead parser is reported by failed().
            Bitmap old=picture;picture=bitmap;
            if (pageView!=null) { pageView.bitmap(bitmap,reset);pageView.setVisibility(bitmap==null?View.INVISIBLE:View.VISIBLE); }
            if (old!=null) old.recycle();
            if (status!=null) {
                if (bitmap==null) status.setText(getString(R.string.HqPdfPageError));
                status.setVisibility(bitmap==null?View.VISIBLE:View.GONE);
            }
        });
    }
    private EditTextBoldCursor input() {
        EditTextBoldCursor edit=new EditTextBoldCursor(getContext());
        edit.setTextSize(18);
        edit.setTextColor(Theme.getColor(Theme.key_dialogTextBlack,getResourceProvider()));
        edit.setCursorColor(Theme.getColor(Theme.key_dialogTextBlack,getResourceProvider()));
        edit.setBackgroundDrawable(Theme.createEditTextDrawable(getContext(),true));
        edit.setMinHeight(dp(48));
        return edit;
    }
    private View inputBox(EditText edit) {
        FrameLayout box=new FrameLayout(getContext());
        box.setPadding(dp(24),dp(8),dp(24),dp(8));
        box.addView(edit,new FrameLayout.LayoutParams(-1,-2));
        return box;
    }
    private void goToPage() {
        if (!available() || pages==0) return;
        EditTextBoldCursor edit=input();edit.setInputType(InputType.TYPE_CLASS_NUMBER);edit.setSingleLine(true);
        edit.setText(String.valueOf(page+1));edit.selectAll();edit.setSaveEnabled(false);
        showDialog(new AlertDialog.Builder(getContext(),getResourceProvider()).setTitle(getString(R.string.HqPdfGoto)).setView(inputBox(edit))
            .setPositiveButton(getString(R.string.Open),(d,i)->{
                try { load(PdfPolicy.page(edit.getText().toString(),pages),true); }
                catch (IllegalArgumentException wrong) { Toast.makeText(getContext(),getString(R.string.HqPdfWrongPage),Toast.LENGTH_SHORT).show(); }
            }).setNegativeButton(getString(R.string.Cancel),null).create());
    }
    private void search() {
        if (!canCopy() || pages==0 || loading) { protectedText();return; }
        EditTextBoldCursor edit=input();edit.setText(query);edit.setSaveEnabled(false);edit.setSingleLine(true);
        edit.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(256)});
        showDialog(new AlertDialog.Builder(getContext(),getResourceProvider()).setTitle(getString(R.string.HqPdfSearch)).setView(inputBox(edit))
            .setPositiveButton(getString(R.string.Search),(d,i)->{
                query=edit.getText().toString().trim();
                if (query.isEmpty()) return;
                int stamp=++generation;
                find(page+1,0,stamp);
            }).setNegativeButton(getString(R.string.Cancel),null).create());
    }
    private void find(int from,int searched,int stamp) {
        if (!canCopy() || client==null || stamp!=generation) return;
        if (searched>=pages) { status.setText(getString(R.string.NoResult));return; }
        int index=from%pages;
        status.setVisibility(View.VISIBLE);status.setText(formatString(R.string.HqPdfSearching,index+1,pages));
        client.text(index,text->{
            if (!canCopy() || stamp!=generation) return;
            if (text==null) { failed();return; }
            if (text.toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT))) load(index,true);
            else find(index+1,searched+1,stamp);
        });
    }
    private void selectText() {
        if (!canCopy() || client==null || pages==0 || loading) { protectedText();return; }
        int index=page,stamp=++generation;
        client.text(index,text->{
            if (!canCopy() || stamp!=generation || page!=index) return;
            if (text==null || text.isBlank()) { Toast.makeText(getContext(),getString(R.string.HqPdfNoText),Toast.LENGTH_LONG).show();return; }
            ScrollView scroll=new ScrollView(getContext());
            TextView selectable=new TextView(getContext()) {
                @Override public boolean onTextContextMenuItem(int id) {
                    return canCopy() && super.onTextContextMenuItem(id);
                }
            };
            selectable.setText(text);selectable.setTextSize(16);
            selectable.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText,getResourceProvider()));
            selectable.setPadding(dp(20),dp(12),dp(20),dp(12));selectable.setTextIsSelectable(true);selectable.setSaveEnabled(false);
            scroll.addView(selectable,new ScrollView.LayoutParams(-1,-2));
            textDialog=showDialog(new AlertDialog.Builder(getContext(),getResourceProvider()).setTitle(formatString(R.string.HqPdfPageNumber,index+1))
                .setView(scroll).setPositiveButton(getString(R.string.Close),null).create());
        });
    }
    private void protectedText() {
        if (getContext()!=null) Toast.makeText(getContext(),getString(R.string.HqPdfProtected),Toast.LENGTH_LONG).show();
    }
    @Override public Dialog showDialog(Dialog dialog,boolean allow,Dialog.OnDismissListener dismiss) {
        Dialog shown=super.showDialog(dialog,allow,dismiss);
        if (shown!=null) bindings.put(shown,AyuPaneDialogs.attach(this,shown));
        return shown;
    }
    @Override protected void onDialogDismiss(Dialog dialog) {
        Runnable cleanup=bindings.remove(dialog);if (cleanup!=null) cleanup.run();
        if (textDialog==dialog) textDialog=null;
        super.onDialogDismiss(dialog);
    }
    @Override public void onResume() {
        super.onResume();moving=false;
        if (flagSecure!=null) flagSecure.attach();
        if (!available()) close();
        // The layout is still in the middle of showing this screen, so closing it has to wait for the next turn.
        AndroidUtilities.cancelRunOnUIThread(guard);AndroidUtilities.runOnUIThread(guard);

    }
    @Override public void onPause() {
        if (pageView!=null) position=pageView.position();
        dismissCurrentDialog();textDialog=null;
        super.onPause();

    }
    @Override public void onBecomeFullyHidden() {
        if (flagSecure!=null) flagSecure.detach();
        super.onBecomeFullyHidden();
    }
    @Override public boolean isSwipeBackEnabled(MotionEvent event) { return pageView==null || pageView.position()[0]<=1; }
    @Override public boolean onBackPressed(boolean invoked) {
        if (!query.isEmpty()) { if (invoked) { generation++;query="";if (status!=null) status.setVisibility(View.GONE); } return false; }
        return super.onBackPressed(invoked);
    }
    @Override public void onFragmentDestroy() {
        for (Runnable clear:bindings.values()) clear.run();bindings.clear();
        if (!moving) close();
        if (flagSecure!=null) flagSecure.detach();
        super.onFragmentDestroy();
    }
    private void close() {
        destroyed=true;generation++;AndroidUtilities.cancelRunOnUIThread(guard);
        if (client!=null) { client.close();client=null; }
        if (pageView!=null) pageView.bitmap(null,false);
        if (picture!=null) { picture.recycle();picture=null; }
    }
}
