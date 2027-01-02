/*

 This is the source code of exteraGram for Android.

 We do not and cannot prevent the use of our code,
 but be respectful and credit the original author.

 Copyright @exteraGram, 2022-2026

 Licensed under the GNU GPL v. 3 or later, with the additional terms
 in ADDITIONAL_TERMS.md at the root of the repository.

 Изменено для HQGram.

*/

package com.radolyn.ayugram.messageexport;

import android.app.Dialog;
import android.content.Context;
import android.graphics.*;
import android.os.Bundle;
import android.text.*;
import android.util.SparseArray;
import android.view.*;
import android.widget.*;
import com.radolyn.ayugram.lock.ChatLocks;
import com.radolyn.ayugram.messages.AyuMessagesController;
import com.radolyn.ayugram.ui.AyuPaneDialogs;
import org.telegram.messenger.*;
import org.telegram.tgnet.TLRPC;
import org.telegram.tlgen.*;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.DialogsActivity;
import org.telegram.ui.ActionBar.*;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.TextStyleSpan;
import java.io.*;
import java.util.*;
import java.util.function.Consumer;
import static org.telegram.messenger.LocaleController.getString;
import static org.telegram.messenger.AndroidUtilities.dp;

/** An in-memory editor. Exported images contain only the final, destructively redacted pixels. */
public final class MessageExport extends BaseFragment {
    public static final int ACTION=9487;
    private static final int MAX_MESSAGES=100;
    private final int account;
    private final long dialog,owner;
    private final java.lang.ref.WeakReference<ChatActivity> sourceHost;
    private final ArrayList<Entry> entries=new ArrayList<>();
    private boolean names=true,avatars=true,time=true,media=true,watermark,dark,busy;
    private ImageView preview;
    private LinearLayout rows;
    private Bitmap bitmap;
    private TextView warning;
    private boolean dead,moving;
    private File savePending,outgoing;
    private DialogsActivity picker;
    public void movingPane() { moving=true; }
    private final Runnable watchdog=this::checkSource;
    private final Map<Dialog,Runnable> bindings=new IdentityHashMap<>();

    private static final class Entry {
        final MessageObject source;
        final TLRPC.Message message;
        final String text,original,raw;
        final int edit;
        final ArrayList<int[]> hidden=new ArrayList<>();
        boolean included=true;
        private static CharSequence content(MessageObject object) {
            // Only the original visible transcript shares the spoiler offsets of the message.
            return ExportPolicy.content(object.caption,object.messageText,object.messageOwner.message,
                object.canQuoteTranscription() && !object.isRestrictedMessage && !object.hasMediaSpoilers());
        }
        Entry(MessageObject object) {
            source=object;message=object.messageOwner;edit=message.edit_date;raw=message.message;
            CharSequence content=content(object);
            original=content==null?"":content.toString();
            // Mask before showing the word picker. Restore only clears the user's own masks.
            ArrayList<int[]> spoilers=new ArrayList<>();
            if (content instanceof Spanned spanned) for (TextStyleSpan span:spanned.getSpans(0,spanned.length(),TextStyleSpan.class))
                if (span.isSpoiler()) spoilers.add(new int[]{spanned.getSpanStart(span),spanned.getSpanEnd(span)});
            if (original.equals(raw) && message.entities!=null) for (TLRPC.MessageEntity entity:message.entities)
                if (entity instanceof TLRPC.TL_messageEntitySpoiler) spoilers.add(new int[]{entity.offset,entity.offset+entity.length});
            text=spoilers.isEmpty()?original:ExportPolicy.redact(original,spoilers);
        }
        boolean unchanged() {
            if (source.messageOwner!=message) return false;
            CharSequence current=content(source);
            return message.edit_date==edit && Objects.equals(raw,message.message) && Objects.equals(original,current==null?"":current.toString());
        }
    }

    private MessageExport(ChatActivity chat,Collection<MessageObject> selection) {
        account=chat.getCurrentAccount();setCurrentAccount(account);
        sourceHost=new java.lang.ref.WeakReference<>(chat);
        dialog=chat.getDialogId();owner=chat.getUserConfig().getClientUserId();
        for (MessageObject message:selection) entries.add(new Entry(message));
        entries.sort(Comparator.comparingInt((Entry e)->e.message.date).thenComparingInt(e->e.message.id));
        dark=Theme.isCurrentThemeDark();
    }

    public static boolean canExport(ChatActivity chat,Collection<MessageObject> selected) {
        if (chat==null || selected==null || selected.isEmpty() || selected.size()>MAX_MESSAGES) return false;
        if (chat.getParentActivity()==null || chat.isReport() || chat.isPeerNoForwards()) return false;
        for (MessageObject object:selected) if (!allowed(chat.getCurrentAccount(),chat.getDialogId(),object)) return false;
        return true;
    }
    public static boolean canExport(ChatActivity chat,SparseArray<MessageObject>[] selected) {
        return canExport(chat,collect(selected));
    }
    public static void menu(ChatActivity chat,MessageObject object,ArrayList<Integer> icons,ArrayList<CharSequence> labels,ArrayList<Integer> actions) {
        if (!com.radolyn.ayugram.ExtraOptions.enabled(chat.getCurrentAccount(),"message_image") || !canExport(chat,Collections.singletonList(object))) return;
        icons.add(R.drawable.msg_gallery);labels.add(getString(R.string.AyuImageExport));actions.add(ACTION);
    }
    public static void open(ChatActivity chat,SparseArray<MessageObject>[] selected) { open(chat,collect(selected)); }
    public static void open(ChatActivity chat,Collection<MessageObject> selected) {
        if (!com.radolyn.ayugram.ExtraOptions.enabled(chat.getCurrentAccount(),"message_image") || !canExport(chat,selected)) return;
        MessageExport page=new MessageExport(chat,new ArrayList<>(selected));
        chat.presentFragment(new INavigationLayout.NavigationParams(page).forceRightLayout());
    }
    private static ArrayList<MessageObject> collect(SparseArray<MessageObject>[] selected) {
        ArrayList<MessageObject> result=new ArrayList<>();
        if (selected!=null) for (SparseArray<MessageObject> part:selected) if (part!=null)
            for (int i=0;i<part.size();i++) result.add(part.valueAt(i));
        return result;
    }
    static boolean allowed(int account,long dialog,MessageObject object) {
        if (object==null || object.messageOwner==null || object.currentAccount!=account) return false;
        TLRPC.Message m=object.messageOwner;
        TLRPC.MessageMedia media=m.media;
        TLGen_Chat chat=dialog<0?MessagesController.getInstance(account).getChat(-dialog):null;
        return ExportPolicy.allowed(dialog,object.getDialogId(),DialogObject.isEncryptedDialog(dialog),
            ChatLocks.configured(account,dialog),ChatLocks.unavailable(account),
            MessagesController.getInstance(account).isPeerNoForwards(dialog) || chat!=null && chat.noforwards,
            m.noforwards,AyuMessagesController.isDeleted(account,dialog,m.id) || object.deleted,false,
            m.ttl!=0 || m.ttl_period!=0 || m.destroyTime!=0 || m.destroyTimeMillis!=0 || media!=null && media.ttl_seconds!=0
                || object.isVoiceOnce() || object.isRoundOnce() || object.needDrawBluredPreview(),
            m.paid_message_stars!=0 || m.paid_suggested_post_stars || m.paid_suggested_post_ton
                || media instanceof TLRPC.TL_messageMediaPaidMedia || media!=null && media.extended_media!=null && !media.extended_media.isEmpty(),
            !(m instanceof TLRPC.TL_message) || m.id<=0 || object.isSponsored() || object.isDateObject
                || object.isSending() || object.isEditing() || object.isSendError() || object.isHiddenSensitive());
    }
    private boolean permitted() {
        if (dead || owner==0 || owner!=UserConfig.getInstance(account).getClientUserId()) return false;
        ChatActivity chat=sourceHost.get();
        if (chat!=null && (chat.isPeerNoForwards() || chat.getDialogId()!=dialog || chat.getCurrentAccount()!=account)) return false;
        for (Entry entry:entries) {
            if (!entry.unchanged() || !allowed(account,dialog,entry.source)) return false;
            MessageObject current=chat==null?null:chat.assistantMessage(entry.message.id);
            if (current!=null && (!allowed(account,dialog,current) || current.messageOwner.edit_date!=entry.edit
                    || !Objects.equals(current.messageOwner.message,entry.raw))) return false;
        }
        return true;
    }
    private void checkSource() {
        if (picker!=null && picker.getParentLayout()==null) { picker=null;discardOutgoing(); }
        if (!permitted()) {
            if (bitmap!=null) { preview.setImageDrawable(null);bitmap.recycle();bitmap=null; }
            // The picker above can no longer send anything, so it goes first.
            if (picker!=null) leave(picker);
            if (picker==null || picker.getParentLayout()==null) leave(this);
            AndroidUtilities.cancelRunOnUIThread(watchdog);
            if (getParentLayout()==null) return;
        }
        AndroidUtilities.runOnUIThread(watchdog,350);
    }
    /** Closes this page, never the one above it. A running animation has to end first, the watchdog tries again. */
    private static void leave(BaseFragment page) {
        INavigationLayout layout=page.getParentLayout();
        if (layout==null || layout.checkTransitionAnimation() || page.getParentLayout()==null
                || layout.isTransitionAnimationInProgress() || layout.isSwipeInProgress()) return;
        if (page.isLastFragment()) page.finishFragment();else page.removeSelfFromStack(true);
    }
    private void discardOutgoing() {
        if (outgoing!=null) outgoing.delete();
        outgoing=null;
    }
    /** Moving between panes destroys the fragment first, and a finished fragment ignores its back button. */
    @Override public boolean onFragmentCreate() {
        isFinished=false;finishing=false;
        return super.onFragmentCreate();
    }
    @Override public View createView(Context context) {
        actionBar.setTitle(getString(R.string.AyuImageExport));actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override public void onItemClick(int id) { if (id==-1) finishFragment(); }
        });
        ScrollView scroll=new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite,getResourceProvider()));
        LinearLayout outer=column(context);scroll.addView(outer,new ScrollView.LayoutParams(-1,-2));
        preview=new ImageView(context);preview.setAdjustViewBounds(true);preview.setMaxHeight(dp(360));preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        outer.addView(preview,new LinearLayout.LayoutParams(-1,-2));
        rows=column(context);outer.addView(rows,new LinearLayout.LayoutParams(-1,-2));
        FrameLayout root=new FrameLayout(context) {
            @Override protected void onMeasure(int widthSpec,int heightSpec) {
                scroll.getLayoutParams().width=Math.min(MeasureSpec.getSize(widthSpec),dp(560));
                super.onMeasure(widthSpec,heightSpec);
            }
        };
        root.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite,getResourceProvider()));
        root.addView(scroll,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        fragmentView=root;controls();render();
        return fragmentView;
    }
    private LinearLayout column(Context context) { LinearLayout view=new LinearLayout(context);view.setOrientation(LinearLayout.VERTICAL);return view; }
    private TextView text(LinearLayout parent,String value,boolean action) {
        TextView view=new TextView(getContext());view.setText(value);view.setTextSize(15);
        view.setTextColor(Theme.getColor(action?Theme.key_windowBackgroundWhiteBlueText:Theme.key_windowBackgroundWhiteBlackText,getResourceProvider()));
        view.setPadding(dp(16),dp(12),dp(16),dp(12));parent.addView(view,new LinearLayout.LayoutParams(-1,-2));return view;
    }
    private void toggle(int string,boolean value,Consumer<Boolean> action) {
        CheckBox view=new CheckBox(getContext());view.setText(getString(string));view.setTextSize(15);view.setChecked(value);
        view.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText,getResourceProvider()));
        view.setPadding(dp(12),dp(7),dp(12),dp(7));rows.addView(view,new LinearLayout.LayoutParams(-1,-2));
        view.setOnCheckedChangeListener((button,checked)->{if (busy)return;action.accept(checked);render();});
    }
    private void controls() {
        rows.removeAllViews();
        text(rows,getString(R.string.AyuImageExportHelp),false);
        toggle(R.string.AyuImageNames,names,v->names=v);toggle(R.string.AyuImageAvatars,avatars,v->avatars=v);
        toggle(R.string.AyuImageTime,time,v->time=v);toggle(R.string.AyuImageMedia,media,v->media=v);
        toggle(R.string.AyuImageDark,dark,v->dark=v);toggle(R.string.AyuImageWatermark,watermark,v->watermark=v);
        text(rows,getString(R.string.AyuImageChooseMessages),true).setOnClickListener(v->chooseMessages());
        text(rows,getString(R.string.AyuImageHideWords),true).setOnClickListener(v->chooseWords());
        text(rows,getString(R.string.AyuImageAsPhoto),true).setOnClickListener(v->deliver(0));
        text(rows,getString(R.string.AyuImageAsFile),true).setOnClickListener(v->deliver(1));
        text(rows,getString(R.string.AyuImageSave),true).setOnClickListener(v->deliver(2));
        warning=text(rows,"",false);
    }
    private void chooseMessages() {
        if (busy || !permitted()) return;
        LinearLayout choices=column(getContext());
        for (Entry entry:entries) {
            CheckBox check=new CheckBox(getContext());check.setChecked(entry.included);check.setText(excerpt(entry.text));
            check.setTextColor(Theme.getColor(Theme.key_dialogTextBlack,getResourceProvider()));check.setPadding(dp(16),dp(10),dp(16),dp(10));
            check.setOnCheckedChangeListener((button,on)->{entry.included=on;render();});choices.addView(check,new LinearLayout.LayoutParams(-1,-2));
        }
        ScrollView scroll=new ScrollView(getContext());scroll.addView(choices);
        showDialog(new AlertDialog.Builder(getContext(),getResourceProvider()).setTitle(getString(R.string.AyuImageChooseMessages))
            .setView(scroll).setPositiveButton(getString(R.string.Done),null).create());
    }
    private static String excerpt(String text) { return text.length()>100?text.substring(0,100)+"…":text; }
    private void chooseWords() {
        if (busy || !permitted()) return;
        ArrayList<Entry> candidates=new ArrayList<>();ArrayList<String> labels=new ArrayList<>();
        for (Entry e:entries) if (e.included && !e.text.isEmpty()) { candidates.add(e);labels.add(excerpt(e.text)); }
        showDialog(new AlertDialog.Builder(getContext(),getResourceProvider()).setTitle(getString(R.string.AyuImageHideWords))
            .setItems(labels.toArray(new String[0]),(dialog,index)->AndroidUtilities.runOnUIThread(()->hideWords(candidates.get(index)),200)).create());
    }
    private void hideWords(Entry entry) {
        TextView selectable=new TextView(getContext());selectable.setText(entry.text);selectable.setTextSize(17);selectable.setTextIsSelectable(true);
        selectable.setPadding(dp(18),dp(14),dp(18),dp(14));selectable.setMaxHeight(dp(360));
        selectable.setTextColor(Theme.getColor(Theme.key_dialogTextBlack,getResourceProvider()));
        ScrollView scroll=new ScrollView(getContext());scroll.addView(selectable);
        AlertDialog dialog=new AlertDialog.Builder(getContext(),getResourceProvider()).setTitle(getString(R.string.AyuImageSelectWords))
            .setView(scroll).setPositiveButton(getString(R.string.AyuImageHide),(d,i)->{
                int from=selectable.getSelectionStart(),to=selectable.getSelectionEnd();
                if (from>=0 && to>=0 && from!=to) entry.hidden.add(new int[]{Math.min(from,to),Math.max(from,to)});
                render();
            }).setNeutralButton(getString(R.string.AyuImageRestore),(d,i)->{entry.hidden.clear();render();})
            .setNegativeButton(getString(R.string.Cancel),null).create();
        showDialog(dialog);
    }
    private void render() {
        if (preview==null || !permitted()) return;
        Bitmap next=null;
        try { next=paint();warning.setText(next==null?getString(R.string.AyuImageEmpty):""); }
        catch (RuntimeException|OutOfMemoryError error) { warning.setText(getString(R.string.AyuImageTooLarge)); }
        preview.setImageBitmap(next);if (bitmap!=null) bitmap.recycle();bitmap=next;
    }
    private Bitmap paint() {
        ArrayList<Entry> included=new ArrayList<>();for (Entry e:entries) if (e.included) included.add(e);
        if (included.isEmpty()) return null;
        int width=900,pad=30,avatarWidth=avatars?64:0,bodyWidth=width-pad*2-avatarWidth-100;
        TextPaint normal=new TextPaint(Paint.ANTI_ALIAS_FLAG);normal.setTextSize(32);normal.setColor(dark?0xffeeeeee:0xff162127);
        TextPaint name=new TextPaint(Paint.ANTI_ALIAS_FLAG);name.setTypeface(Typeface.DEFAULT_BOLD);name.setTextSize(27);name.setColor(dark?0xff8ac8f3:0xff167ba5);
        TextPaint stamp=new TextPaint(Paint.ANTI_ALIAS_FLAG);stamp.setTextSize(22);stamp.setColor(dark?0xffb3bdc7:0xff657783);
        ArrayList<StaticLayout> layouts=new ArrayList<>();ArrayList<Bitmap> pictures=new ArrayList<>();ArrayList<Integer> heights=new ArrayList<>();
        int total=pad;
        try {
            for (Entry e:included) {
                String value=ExportPolicy.redact(e.text,e.hidden);
                if (value.isEmpty() && !(e.message.media instanceof TLRPC.TL_messageMediaPhoto)) value=getString(R.string.AyuImageAttachment);
                StaticLayout layout=StaticLayout.Builder.obtain(value,0,value.length(),normal,bodyWidth-36).setIncludePad(false).setLineSpacing(3,1).build();
                layouts.add(layout);
                Bitmap photo=media && e.message.media instanceof TLRPC.TL_messageMediaPhoto?photo(e):null;pictures.add(photo);
                if (value.isEmpty() && photo==null) {
                    value=getString(R.string.AyuImageAttachment);
                    layout=StaticLayout.Builder.obtain(value,0,value.length(),normal,bodyWidth-36).setIncludePad(false).build();
                    layouts.set(layouts.size()-1,layout);
                }
                int imageHeight=photo==null?0:Math.min(500,Math.round((bodyWidth-36)*(photo.getHeight()/(float)photo.getWidth())));
                int height=32+(names?42:0)+imageHeight+(imageHeight>0?16:0)+layout.getHeight()+(time?34:0);
                heights.add(height);total+=height+18;
                if (!ExportPolicy.fits(width,total+(watermark?60:0)+pad)) throw new IllegalArgumentException();
            }
            total+=pad+(watermark?60:0);
            Bitmap result=Bitmap.createBitmap(width,total,Bitmap.Config.ARGB_8888);
            Canvas canvas=new Canvas(result);canvas.drawColor(dark?0xff17212b:0xffdce7dc);
            Paint fill=new Paint(Paint.ANTI_ALIAS_FLAG);int y=pad;
            for (int i=0;i<included.size();i++) {
                Entry e=included.get(i);boolean out=e.source.isOutOwner();int height=heights.get(i);
                int left=out?width-pad-bodyWidth:pad+avatarWidth;
                fill.setColor(dark?(out?0xff2b5278:0xff242f3d):(out?0xffe2ffc7:0xffffffff));
                canvas.drawRoundRect(left,y,left+bodyWidth,y+height,22,22,fill);
                if (avatars && !out) drawAvatar(canvas,e,pad,y+height-54,52);
                int at=y+17;
                if (names) {canvas.drawText(author(e),left+18,at+27,name);at+=42;}
                Bitmap photo=pictures.get(i);
                if (photo!=null) {
                    int photoHeight=Math.min(500,Math.round((bodyWidth-36)*(photo.getHeight()/(float)photo.getWidth())));
                    canvas.drawBitmap(photo,null,new Rect(left+18,at,left+bodyWidth-18,at+photoHeight),fill);at+=photoHeight+16;
                }
                canvas.save();canvas.translate(left+18,at);layouts.get(i).draw(canvas);canvas.restore();
                if (time) {
                    String value=LocaleController.getInstance().getFormatterDay().format(e.message.date*1000L);
                    canvas.drawText(value,left+bodyWidth-18-stamp.measureText(value),y+height-12,stamp);
                }
                y+=height+18;
            }
            if (watermark) {String label="HQGram";canvas.drawText(label,(width-stamp.measureText(label))/2,total-pad,stamp);}
            return result;
        } finally {for (Bitmap photo:pictures) if (photo!=null) photo.recycle();}
    }
    private Bitmap photo(Entry entry) {
        try {
            if (entry.source.hasMediaSpoilers()) {
                Bitmap cover=Bitmap.createBitmap(16,9,Bitmap.Config.ARGB_8888);cover.eraseColor(dark?0xff3b4a59:0xffb9c4cc);
                return cover;
            }
            File file=FileLoader.getInstance(account).getPathToMessage(entry.message,true);
            if (!file.isFile()) return null;
            BitmapFactory.Options options=new BitmapFactory.Options();options.inJustDecodeBounds=true;BitmapFactory.decodeFile(file.getAbsolutePath(),options);
            if (options.outWidth<=0 || options.outHeight<=0 || (long)options.outWidth*options.outHeight>100_000_000) return null;
            options.inSampleSize=1;while (Math.max(options.outWidth,options.outHeight)/options.inSampleSize>1000) options.inSampleSize*=2;
            options.inJustDecodeBounds=false;return BitmapFactory.decodeFile(file.getAbsolutePath(),options);
        } catch (RuntimeException|OutOfMemoryError failed) { return null; }
    }
    private String author(Entry e) {
        long sender=e.source.getSenderId();MessagesController mc=MessagesController.getInstance(account);
        if (sender>0) { TLGen_User user=mc.getUser(sender);return user==null?getString(R.string.AyuImageUnknown):ContactsController.formatName(user.first_name,user.last_name); }
        TLGen_Chat chat=mc.getChat(-sender);return chat==null?getString(R.string.AyuImageUnknown):chat.title;
    }
    private void drawAvatar(Canvas canvas,Entry entry,int x,int y,int size) {
        long sender=entry.source.getSenderId();MessagesController mc=MessagesController.getInstance(account);
        if (names) {
            org.telegram.ui.Components.AvatarDrawable avatar=new org.telegram.ui.Components.AvatarDrawable();
            if (sender>0) avatar.setInfo(mc.getUser(sender));else avatar.setInfo(mc.getChat(-sender));
            avatar.setBounds(x,y,x+size,y+size);avatar.draw(canvas);
        } else {
            // Initials and the colour would still tell whose name is hidden.
            Paint neutral=new Paint(Paint.ANTI_ALIAS_FLAG);neutral.setColor(dark?0xff3b4a59:0xffb9c4cc);
            canvas.drawCircle(x+size/2f,y+size/2f,size/2f,neutral);
        }
        File file=null;
        if (sender>0) {TLGen_User user=mc.getUser(sender);if (user!=null && user.photo!=null) file=FileLoader.getInstance(account).getPathToAttach(user.photo.photo_small,true);}
        else {TLGen_Chat chat=mc.getChat(-sender);if (chat!=null && chat.photo!=null) file=FileLoader.getInstance(account).getPathToAttach(chat.photo.photo_small,true);}
        if (file==null || !file.isFile()) return;
        BitmapFactory.Options o=new BitmapFactory.Options();o.inSampleSize=2;Bitmap image=BitmapFactory.decodeFile(file.getAbsolutePath(),o);
        if (image==null) return;
        canvas.save();Path clip=new Path();clip.addCircle(x+size/2f,y+size/2f,size/2f,Path.Direction.CW);canvas.clipPath(clip);
        canvas.drawBitmap(image,null,new Rect(x,y,x+size,y+size),new Paint(Paint.ANTI_ALIAS_FLAG));canvas.restore();image.recycle();
    }
    private void deliver(int mode) {
        if (busy || bitmap==null || !permitted()) return;
        busy=true;
        Bitmap image;
        try { image=bitmap.copy(Bitmap.Config.ARGB_8888,false); }
        catch (RuntimeException|OutOfMemoryError large) {busy=false;warning.setText(getString(R.string.AyuImageTooLarge));return;}
        if (image==null) {busy=false;return;}
        Utilities.globalQueue.postRunnable(()->{
            File file=null;
            try {
                File root=folder();if (!root.isDirectory() && !root.mkdirs()) throw new IOException();
                file=new File(root,UUID.randomUUID()+".png");
                try (FileOutputStream stream=new FileOutputStream(file)) {if (!image.compress(Bitmap.CompressFormat.PNG,100,stream)) throw new IOException();}
            } catch (IOException|RuntimeException failure) {if (file!=null) file.delete();file=null;}
            finally {image.recycle();}
            File ready=file;
            AndroidUtilities.runOnUIThread(()->{
                busy=false;
                if (!permitted() || getParentActivity()==null) {if (ready!=null)ready.delete();return;}
                if (ready==null) {warning.setText(getString(R.string.AyuImageFailed));return;}
                if (mode==2) {
                    save(ready);
                } else sendPicker(ready,mode==0);
            });
        });
    }
    /** Telegram refuses to save or send files from its internal folder, so this is its usual cache. */
    private static File folder() { return new File(AndroidUtilities.getCacheDir(),"message-images"); }
    /** A sent picture is needed until its upload ends, so it is removed a week later at startup. */
    public static void cleanupCache() {
        Utilities.globalQueue.postRunnable(()->{
            File[] old=folder().listFiles();if (old!=null) for (File previous:old)
                if (previous.getName().matches("[0-9a-f-]{36}\\.png") && System.currentTimeMillis()-previous.lastModified()>7*86400000L) previous.delete();
        });
    }
    private void save(File file) {
        if (!permitted() || getParentActivity()==null) {file.delete();return;}
        if (android.os.Build.VERSION.SDK_INT<29 && getParentActivity().checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)!=android.content.pm.PackageManager.PERMISSION_GRANTED) {
            savePending=file;
            getParentActivity().requestPermissions(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE},9488);
            return;
        }
        org.telegram.messenger.MediaController.saveFile(file.getAbsolutePath(),getParentActivity(),0,file.getName(),"image/png",
            uri->saved(file,R.string.AyuImageSaved),false,()->saved(file,R.string.AyuImageFailed));
    }
    private void saved(File file,int result) {
        file.delete();
        if (permitted() && warning!=null) warning.setText(getString(result));
    }
    @Override public void onRequestPermissionsResultFragment(int code,String[] permissions,int[] results) {
        super.onRequestPermissionsResultFragment(code,permissions,results);
        if (code==9488 && savePending!=null) {
            File file=savePending;savePending=null;
            if (results.length>0 && results[0]==android.content.pm.PackageManager.PERMISSION_GRANTED) save(file);
            else saved(file,R.string.AyuImageFailed);
        }
    }
    private void sendPicker(File file,boolean photo) {
        if (!permitted()) {file.delete();return;}
        Bundle args=new Bundle();args.putBoolean("onlySelect",true);args.putBoolean("canSelectTopics",false);
        args.putInt("dialogsType",DialogsActivity.DIALOGS_TYPE_DEFAULT);args.putInt("messagesCount",1);
        discardOutgoing();outgoing=file;
        picker=new DialogsActivity(args);picker.setCurrentAccount(account);
        picker.setDelegate((selected,targets,comment,param,notify,date,repeat,topics)->{
            if (!permitted() || targets.size()!=1 || repeat!=0 || !file.isFile()) return false;
            long target=targets.get(0).dialogId;MessagesController mc=MessagesController.getInstance(account);
            if (DialogObject.isEncryptedDialog(target) || ChatLocks.configured(account,target) || mc.getSendPaidMessagesStars(target)>0) return false;
            TLGen_Chat group=target<0?mc.getChat(-target):null;
            if (group!=null && (ChatObject.isNotInChat(group) || (ChatObject.isChannelAndNotMegaGroup(group)?!ChatObject.canPost(group):
                    !ChatObject.canSendMessages(group) || !(photo?ChatObject.canSendPhoto(group):ChatObject.canSendDocument(group))))) return false;
            SendMessagesHelper.SendingMediaInfo media=new SendMessagesHelper.SendingMediaInfo();media.path=file.getAbsolutePath();media.highQuality=photo;
            media.forceImage=photo;media.caption=comment==null?null:comment.toString();media.canDeleteAfter=false;
            ArrayList<SendMessagesHelper.SendingMediaInfo> files=new ArrayList<>();files.add(media);
            SendMessagesHelper.prepareSendingMedia(AccountInstance.getInstance(account),files,target,null,null,null,null,
                !photo,false,null,notify,date,0,0,false,null,null,0,false,0,0,null);
            outgoing=null;
            if (topics!=null)topics.finishFragment();selected.finishFragment();return true;
        });
        presentFragment(new INavigationLayout.NavigationParams(picker).forceRightLayout());
    }
    @Override public void onResume() {super.onResume();moving=false;AndroidUtilities.cancelRunOnUIThread(watchdog);AndroidUtilities.runOnUIThread(watchdog);}
    @Override public void onFragmentDestroy() {
        dead=!moving;AndroidUtilities.cancelRunOnUIThread(watchdog);for (Runnable clear:bindings.values())clear.run();bindings.clear();
        if (preview!=null)preview.setImageDrawable(null);if(bitmap!=null){bitmap.recycle();bitmap=null;}if (!moving) {entries.clear();discardOutgoing();if (savePending!=null) savePending.delete();savePending=null;}super.onFragmentDestroy();
    }
    @Override public Dialog showDialog(Dialog dialog,boolean allow,Dialog.OnDismissListener dismiss) {
        Dialog shown=super.showDialog(dialog,allow,dismiss);if(shown!=null)bindings.put(shown,AyuPaneDialogs.attach(this,shown));return shown;
    }
    @Override protected void onDialogDismiss(Dialog dialog) {Runnable clear=bindings.remove(dialog);if(clear!=null)clear.run();super.onDialogDismiss(dialog);}
}
