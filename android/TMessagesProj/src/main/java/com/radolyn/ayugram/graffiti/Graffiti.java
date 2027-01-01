package com.radolyn.ayugram.graffiti;

import android.content.Context;
import android.graphics.*;
import android.text.SpannableStringBuilder;
import android.view.*;
import android.widget.*;
import com.radolyn.ayugram.LocalDocument;
import com.radolyn.ayugram.SendConfirmation;
import com.radolyn.ayugram.lock.*;
import org.telegram.messenger.*;
import org.telegram.tgnet.TLRPC;
import org.telegram.tlgen.*;
import org.telegram.ui.ActionBar.*;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.Components.*;
import org.telegram.ui.Components.Paint.Brush;
import org.telegram.ui.Components.Paint.Painting;
import org.telegram.ui.Components.Paint.PersistColorPalette;
import org.telegram.ui.Components.Paint.RenderView;
import org.telegram.ui.Components.Paint.Slice;
import org.telegram.ui.Components.Paint.UndoStore;
import org.telegram.ui.Components.Size;
import org.telegram.ui.Stories.recorder.ButtonWithCounterView;
import java.io.*;
import java.util.*;
import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.getString;

public final class Graffiti extends BaseFragment implements LockScreen.ProtectedScreen {
    public static final int ACTION = 74704;
    private static final int UNDO = 1, REDO = 2, CLEAR = 3, ERASER = 5;
    private static final int[] TOOLS = {R.string.HqPen,R.string.HqArrow,R.string.HqMarker,R.string.HqNeon,0,R.string.HqEraser};
    private final ChatActivity chat;
    private final long owner;
    private final History<Slice> history = new History<>(Slice::cleanResources);
    private final DispatchQueue queue = new DispatchQueue("Graffiti");
    private final List<View> marks = new ArrayList<>(), sends = new ArrayList<>();
    private ActionBarMenuItem undo, redo, clear;
    private RenderView surface;
    private int color, index;
    private float weight = .35f;
    private boolean sending;
    private Bitmap saved;

    public Graffiti(ChatActivity chat) {
        this.chat = chat;
        setCurrentAccount(chat.getCurrentAccount());
        owner = getUserConfig().getClientUserId();
        color = PersistColorPalette.getInstance(currentAccount).getCurrentColor();
    }

    @Override public boolean isSwipeBackEnabled(MotionEvent event) { return false; }
    @Override public long lockDialogId() { return chat.getDialogId(); }

    private final class Board extends Painting {
        Board() { super(new Size(512,512),null,0,null); }

        @Override protected void recordSlice(Slice slice) {
            history.push(slice);
            AndroidUtilities.runOnUIThread(Graffiti.this::refresh);
        }

        Slice capture(RectF area) {
            return new Slice(getPaintingData(area,true).data,0,area,queue);
        }

        void move(boolean forward) {
            surface.performInContext(() -> {
                history.move(forward,slice -> {
                    Slice current = capture(slice.getBounds());
                    restoreSliceInternal(slice,false);
                    return current;
                });
                AndroidUtilities.runOnUIThread(Graffiti.this::refresh);
            });
        }

        void erase() {
            surface.performInContext(() -> recordSlice(capture(getBounds())));
            surface.clearAll();
        }
    }

    private int tint(int key) { return getThemedColor(key); }

    private LinearLayout row(Context context,LinearLayout root,int height) {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER);
        root.addView(row,new LinearLayout.LayoutParams(-1,dp(height)));
        return row;
    }

    private ActionBarMenuItem action(ActionBarMenu menu,int id,int icon,int label) {
        ActionBarMenuItem item = menu.addItem(id,icon,getResourceProvider());
        item.setContentDescription(getString(label));
        return item;
    }

    /** A colour with a ring around the chosen one. */
    private final class Dot extends View {
        final int value;
        final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), ring = new Paint(Paint.ANTI_ALIAS_FLAG);

        Dot(Context context,int value) {
            super(context);
            this.value = value;
            fill.setColor(value);
            ring.setStyle(Paint.Style.STROKE);
            setContentDescription(String.format("#%06X",value&0xffffff));
            setOnClickListener(v -> { color = value; brush(index == ERASER ? 0 : index); });
        }

        @Override protected void onDraw(Canvas canvas) {
            float x = getWidth()/2f, y = getHeight()/2f;
            boolean chosen = value == color && index != ERASER;
            canvas.drawCircle(x,y,dp(chosen ? 10 : 13),fill);
            ring.setColor(chosen ? tint(Theme.key_featuredStickers_addButton) : 0x44888888);
            ring.setStrokeWidth(dp(chosen ? 2 : 1));
            canvas.drawCircle(x,y,dp(chosen ? 14 : 13),ring);
        }
    }

    /** Telegram's own drawing tool, highlighted while it is in use. */
    private final class Tool extends RLottieImageView {
        final int which;
        final Paint back = new Paint(Paint.ANTI_ALIAS_FLAG);

        Tool(Context context,int which) {
            super(context);
            this.which = which;
            setWillNotDraw(false);
            setScaleType(ScaleType.CENTER);
            setAnimation(Brush.BRUSHES_LIST.get(which).getIconRes(),28,28);
            setContentDescription(getString(TOOLS[which]));
            setOnClickListener(v -> { brush(which); playAnimation(); });
        }

        void mark() {
            boolean chosen = index == which;
            setSelected(chosen);
            setColorFilter(new PorterDuffColorFilter(tint(chosen ? Theme.key_featuredStickers_addButton : Theme.key_windowBackgroundWhiteGrayIcon),PorterDuff.Mode.SRC_IN));
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            if (index == which) {
                back.setColor(Theme.multAlpha(tint(Theme.key_featuredStickers_addButton),.12f));
                canvas.drawCircle(getWidth()/2f,getHeight()/2f,dp(22),back);
            }
            super.onDraw(canvas);
        }
    }

    private void send(LinearLayout row,int label,boolean first,boolean sticker) {
        ButtonWithCounterView view = new ButtonWithCounterView(row.getContext(),getResourceProvider());
        if (!first) view.setNeutral();
        view.setRound();
        SpannableStringBuilder text = new SpannableStringBuilder("x  ").append(getString(label));
        text.setSpan(new ColoredImageSpan(R.drawable.msg_send),0,1,0);
        view.setText(text,false);
        view.setContentDescription(getString(label));
        view.setOnClickListener(v -> choose(sticker));
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(0,dp(48),1);
        place.leftMargin = place.rightMargin = dp(5);
        row.addView(view,place);
        sends.add(view);
    }

    private static void enable(View view,boolean on) {
        view.setEnabled(on);
        view.setAlpha(on ? 1 : .4f);
    }

    private void refresh() {
        if (undo == null || isFinished) return;
        enable(undo,history.has(false));
        enable(redo,history.has(true));
        enable(clear,history.has(false));
        for (View view : sends) enable(view,history.has(false));
        for (View view : marks) if (view instanceof Tool tool) tool.mark(); else view.invalidate();
    }

    @Override public boolean onBackPressed(boolean invoked) {
        if (!super.onBackPressed(invoked)) return false;
        if (!history.has(false) || sending) return true;
        if (invoked && getParentActivity() != null) showDialog(new AlertDialog.Builder(getParentActivity(),getResourceProvider())
            .setTitle(getString(R.string.HqGraffiti))
            .setMessage(getString(R.string.PhotoEditorDiscardAlert))
            .setPositiveButton(getString(R.string.PassportDiscard),(d,i) -> finishFragment())
            .setNegativeButton(getString(R.string.Cancel),null).create());
        return false;
    }

    @Override public View createView(Context context) {
        Board board = new Board();
        actionBar.setTitle(getString(R.string.HqGraffiti));
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override public void onItemClick(int id) {
                if (id == -1) { if (onBackPressed(true)) finishFragment(); }
                else if (id == UNDO || id == REDO) board.move(id == REDO);
                else if (id == CLEAR) board.erase();
            }
        });
        ActionBarMenu menu = actionBar.createMenu();
        undo = action(menu,UNDO,R.drawable.photo_undo,R.string.HqUndo);
        redo = action(menu,REDO,R.drawable.photo_undo,R.string.HqRedo);
        redo.getIconView().setScaleX(-1);
        clear = action(menu,CLEAR,R.drawable.msg_delete,R.string.HqClear);
        marks.clear();
        sends.clear();

        FrameLayout holder = new FrameLayout(context) {
            @Override protected void onMeasure(int w,int h) {
                super.onMeasure(w,h);
                int side = Math.max(0,Math.min(getMeasuredWidth(),getMeasuredHeight())-dp(16));
                int spec = MeasureSpec.makeMeasureSpec(side,MeasureSpec.EXACTLY);
                getChildAt(0).measure(spec,spec);
            }
        };
        LinearLayout controls = new LinearLayout(context);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setPadding(dp(10),dp(6),dp(10),dp(8));
        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.addView(controls);
        LinearLayout root = new LinearLayout(context) {
            @Override protected void onMeasure(int w,int h) {
                boolean wide = MeasureSpec.getSize(w) > MeasureSpec.getSize(h);
                setOrientation(wide ? HORIZONTAL : VERTICAL);
                var board = (LayoutParams)holder.getLayoutParams();
                board.width = wide ? 0 : -1;
                board.height = wide ? -1 : 0;
                var panel = (LayoutParams)scroll.getLayoutParams();
                panel.width = wide ? Math.min(dp(340),MeasureSpec.getSize(w)/2) : -1;
                panel.height = wide ? -1 : -2;
                super.onMeasure(w,h);
            }
        };
        root.setBackgroundColor(tint(Theme.key_windowBackgroundWhite));
        fragmentView = root;
        holder.setBackgroundColor(tint(Theme.key_windowBackgroundGray));
        root.addView(holder,new LinearLayout.LayoutParams(-1,0,1));
        root.addView(scroll,new LinearLayout.LayoutParams(-1,-2));

        FrameLayout square = new FrameLayout(context) {
            final Paint tile = new Paint();
            @Override protected void dispatchDraw(Canvas canvas) {
                int s = dp(14);
                for (int y=0;y<getHeight();y+=s) for (int x=0;x<getWidth();x+=s) {
                    tile.setColor(((x/s+y/s)&1) == 0 ? 0xffffffff : 0xffececec);
                    canvas.drawRect(x,y,x+s,y+s,tile);
                }
                super.dispatchDraw(canvas);
            }
        };
        square.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view,Outline outline) { outline.setRoundRect(0,0,view.getWidth(),view.getHeight(),dp(14)); }
        });
        square.setClipToOutline(true);
        holder.addView(square,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        surface = new RenderView(context,board,saved == null ? Bitmap.createBitmap(512,512,Bitmap.Config.ARGB_8888) : saved,null,null);
        surface.setUndoStore(new UndoStore());
        surface.setQueue(queue);
        surface.setDelegate(new RenderView.RenderViewDelegate() {
            public void onBeganDrawing() {}
            public void onFinishedDrawing(boolean moved) {}
            public void onFirstDraw() {}
            public boolean shouldDraw() { return !sending; }
            public void resetBrush() { brush(index); }
        });
        surface.setOnTouchListener((v,e) -> {
            v.getParent().requestDisallowInterceptTouchEvent(true);
            return surface.onTouch(e);
        });
        square.addView(surface,new FrameLayout.LayoutParams(-1,-1));

        var colors = PersistColorPalette.getInstance(currentAccount);
        for (int i=0;i<PersistColorPalette.COLORS_COUNT;) {
            LinearLayout line = row(context,controls,38);
            for (int end=i+PersistColorPalette.COLORS_COUNT/2;i<end;i++) {
                Dot dot = new Dot(context,colors.getColor(i));
                marks.add(dot);
                line.addView(dot,new LinearLayout.LayoutParams(0,-1,1));
            }
        }
        LinearLayout brushes = row(context,controls,52);
        for (int i=0;i<TOOLS.length;i++) if (TOOLS[i] != 0) {
            Tool tool = new Tool(context,i);
            marks.add(tool);
            brushes.addView(tool,new LinearLayout.LayoutParams(0,-1,1));
        }
        LinearLayout thickness = row(context,controls,44);
        for (int edge=0;edge<2;edge++) {
            float radius = edge == 0 ? 2.5f : 7;
            View sample = new View(context) {
                final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
                @Override protected void onDraw(Canvas canvas) {
                    paint.setColor(tint(Theme.key_windowBackgroundWhiteGrayIcon));
                    canvas.drawCircle(getWidth()/2f,getHeight()/2f,AndroidUtilities.dpf2(radius),paint);
                }
            };
            thickness.addView(sample,dp(28),dp(28));
            if (edge == 1) break;
            SeekBarView size = new SeekBarView(context,getResourceProvider());
            size.setReportChanges(true);
            size.setProgress(weight);
            size.setDelegate(new SeekBarView.SeekBarViewDelegate() {
                @Override public void onSeekBarDrag(boolean stop,float progress) { surface.setBrushSize(weight = Math.max(.02f,progress)); }
                @Override public CharSequence getContentDescription() { return getString(R.string.HqThickness); }
            });
            thickness.addView(size,new LinearLayout.LayoutParams(0,dp(38),1));
        }
        LinearLayout send = row(context,controls,60);
        var target = chat.getCurrentChat();
        if (target == null || ChatObject.canSendStickers(target)) send(send,R.string.HqAsSticker,true,true);
        if (target == null || ChatObject.canSendPhoto(target)) send(send,R.string.HqAsPicture,sends.isEmpty(),false);
        brush(index);
        return root;
    }

    private void brush(int which) {
        surface.setBrush(Brush.BRUSHES_LIST.get(index = which));
        surface.setBrushSize(weight);
        surface.setColor(color);
        refresh();
    }

    @Override public void onPause() {
        if (surface != null) {
            Bitmap copy = surface.getResultBitmap(false,false);
            if (copy != null) saved = copy;
        }
        super.onPause();
    }

    @Override public void onFragmentDestroy() {
        if (surface != null) surface.shutdown();
        history.close();
        queue.recycle();
        super.onFragmentDestroy();
    }

    private boolean valid() {
        return !isFinished && !chat.isFinished && owner != 0 && getUserConfig().getClientUserId() == owner &&
            !ChatLocks.closed(currentAccount,lockDialogId());
    }

    private void choose(boolean sticker) {
        if (sending || !valid()) return;
        Runnable send = () -> {
            if (valid()) AlertsCreator.ensurePaidMessageConfirmation(currentAccount,lockDialogId(),1,stars -> encode(sticker,stars));
        };
        if (sticker && SendConfirmation.enabled(currentAccount,SendConfirmation.STICKER))
            SendConfirmation.ask(currentAccount,SendConfirmation.STICKER,send);
        else send.run();
    }

    private void encode(boolean sticker,long stars) {
        if (sending || !valid()) return;
        Bitmap image = surface.getResultBitmap(false,false);
        if (image == null) return;
        sending = true;
        File file = new File(FileLoader.getDirectory(FileLoader.MEDIA_DIR_CACHE),UUID.randomUUID()+(sticker ? ".webp" : ".jpg"));
        Utilities.globalQueue.postRunnable(() -> {
            try {
                int[] pixels = new int[512*512];
                image.getPixels(pixels,0,512,0,0,512,512);
                boolean painted = false;
                for (int pixel : pixels) if ((pixel>>>24) != 0) { painted = true; break; }
                if (!painted) throw new IOException();
                if (!sticker) {
                    Bitmap opaque = Bitmap.createBitmap(512,512,Bitmap.Config.ARGB_8888);
                    Canvas canvas = new Canvas(opaque);
                    canvas.drawColor(Color.WHITE);
                    canvas.drawBitmap(image,0,0,null);
                    try (OutputStream out = new FileOutputStream(file)) {
                        if (!opaque.compress(Bitmap.CompressFormat.JPEG,96,out)) throw new IOException();
                    }
                } else {
                    try (OutputStream out = new FileOutputStream(file)) {
                        if (!image.compress(Bitmap.CompressFormat.WEBP,92,out)) throw new IOException();
                    }
                    if (file.length() > 512*1024) throw new IOException();
                }
                AndroidUtilities.runOnUIThread(() -> {
                    sending = false;
                    if (!valid()) { file.delete(); return; }
                    if (sticker) sticker(file,stars);
                    else {
                        SendMessagesHelper.prepareSendingPhoto(getAccountInstance(),file.getPath(),null,null,
                            lockDialogId(),chat.getReplyMessage(),chat.getThreadMessage(),null,chat.getReplyingQuote(),null,null,null,
                            0,null,null,true,0,0,false,null,chat.getMessageChatSendParams(),0,stars);
                        LocalDocument.sent(chat);
                    }
                    finishFragment();
                });
            } catch (Exception e) {
                file.delete();
                AndroidUtilities.runOnUIThread(() -> {
                    sending = false;
                    Toast.makeText(ApplicationLoader.applicationContext,getString(R.string.HqDrawError),Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    private void sticker(File file,long stars) {
        TLRPC.TL_document doc = LocalDocument.of(currentAccount,file,"image/webp");
        TLRPC.TL_documentAttributeImageSize size = new TLRPC.TL_documentAttributeImageSize();
        size.w = size.h = 512;
        doc.attributes.add(size);
        TLRPC.TL_documentAttributeSticker sticker = new TLRPC.TL_documentAttributeSticker();
        sticker.alt = "🎨";
        sticker.stickerset = new TLGen_InputStickerSet_inputStickerSetEmpty();
        doc.attributes.add(sticker);
        LocalDocument.send(chat,doc,file,stars);
    }
}
