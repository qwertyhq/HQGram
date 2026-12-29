/*
 This is the source code of exteraGram for Android.
 We do not and cannot prevent the use of our code,
 but be respectful and credit the original author.
 Copyright @exteraGram, 2022-2026
 Licensed under the GNU GPL v. 3 or later, with the additional terms
 in ADDITIONAL_TERMS.md at the root of the repository.
 Изменено для HQGram.
*/
package com.radolyn.ayugram.quick;

import android.view.*;
import android.widget.*;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ChatActivity;
import java.util.*;
import java.util.function.BooleanSupplier;
import static org.telegram.messenger.AndroidUtilities.dp;

/** A pane-local row. It takes over the original touch only after a hold and a drag. */
public abstract class QuickTilesMenu extends FrameLayout {
    protected final ChatActivity chat;
    private final View anchor;
    private final ViewGroup container;
    private final BooleanSupplier valid;
    private final List<View> tiles=new ArrayList<>();
    private final List<Runnable> actions=new ArrayList<>();
    private final LinearLayout row;
    private final int[] position=new int[2];
    private int hovered=-1,visibleCount;
    private boolean closed;
    private View focusBefore;
    private final Runnable watchdog=new Runnable() {
        @Override public void run() {
            if (closed) return;
            if (!valid.getAsBoolean() || !anchor.isAttachedToWindow() || !anchor.isShown() || chat.isPaused()) dismiss();
            else postDelayed(this,100);
        }
    };

    protected QuickTilesMenu(ChatActivity chat,View anchor,BooleanSupplier valid) {
        super(anchor.getContext());
        this.chat=chat;this.anchor=anchor;this.valid=valid;
        container=chat.getParentLayout().getOverlayContainerView();
        setClickable(true);
        setFocusableInTouchMode(true);
        setOnKeyListener((v,key,event)->{if(key==KeyEvent.KEYCODE_BACK){dismiss();return true;}return false;});
        row=new LinearLayout(getContext());
        row.setPadding(dp(8),dp(8),dp(8),dp(8));
        row.setBackground(Theme.createRoundRectDrawable(dp(18),Theme.getColor(Theme.key_actionBarDefaultSubmenuBackground,chat.getResourceProvider())));
        row.setElevation(dp(6));
        addView(row,new FrameLayout.LayoutParams(-2,-2));
    }

    protected int slots(int maximum) {
        return Math.max(1,Math.min(maximum,(container.getWidth()-dp(32)+dp(10))/dp(66)));
    }
    protected void addTile(View tile,Runnable action) {
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(dp(56),dp(56));
        if(!tiles.isEmpty()) params.leftMargin=dp(10);
        row.addView(tile,params);tiles.add(tile);actions.add(action);
        tile.setOnClickListener(v->select(tiles.indexOf(tile)));
    }
    protected void show() {
        if(tiles.isEmpty() || !valid.getAsBoolean()) return;
        container.addView(this,new ViewGroup.LayoutParams(-1,-1));
        focusBefore=container.getRootView().findFocus();
        requestFocus();
        post(this::place);
        post(watchdog);
        anchor.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
    }
    protected final void place() {
        if(closed) return;
        visibleCount=slots(tiles.size());
        for(int i=0;i<tiles.size();i++) tiles.get(i).setVisibility(i<visibleCount?VISIBLE:GONE);
        container.getLocationOnScreen(position);
        int ox=position[0],oy=position[1];
        anchor.getLocationOnScreen(position);
        row.measure(MeasureSpec.makeMeasureSpec(Math.max(0,getWidth()-dp(16)),MeasureSpec.AT_MOST),MeasureSpec.makeMeasureSpec(dp(72),MeasureSpec.EXACTLY));
        float left=position[0]-ox+anchor.getWidth()/2f-row.getMeasuredWidth()/2f;
        float top=position[1]-oy-row.getMeasuredHeight()-dp(12);
        row.setTranslationX(Math.max(dp(8),Math.min(left,getWidth()-row.getMeasuredWidth()-dp(8))));
        row.setTranslationY(Math.max(dp(8),top));
    }
    @Override protected void onSizeChanged(int w,int h,int ow,int oh) {super.onSizeChanged(w,h,ow,oh);post(this::place);}
    public boolean capture(MotionEvent event) {
        if(closed) return false;
        if(!valid.getAsBoolean()) {dismiss();return true;}
        row.getLocationOnScreen(position);
        int hit=QuickGesture.tile(event.getRawX()-position[0]-dp(8),event.getRawY()-position[1]-dp(8),visibleCount,dp(56),dp(10));
        if(hit!=hovered) {
            hovered=hit;
            for(int i=0;i<tiles.size();i++) {tiles.get(i).setAlpha(i==hit?1f:.8f);tiles.get(i).setScaleX(i==hit?1.08f:1f);tiles.get(i).setScaleY(i==hit?1.08f:1f);}
            if(hit>=0) anchor.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
        if(event.getActionMasked()==MotionEvent.ACTION_UP) select(QuickGesture.release(false,hit));
        else if(event.getActionMasked()==MotionEvent.ACTION_CANCEL || event.getPointerCount()!=1) dismiss();
        return true;
    }
    private void select(int selected) {
        if(closed) return;
        Runnable action=selected>=0 && selected<actions.size() && valid.getAsBoolean()?actions.get(selected):null;
        dismiss();
        if(action!=null) action.run();
    }
    @Override public boolean onTouchEvent(MotionEvent event) { return capture(event); }
    public void dismiss() {
        if(closed)return;
        closed=true;removeCallbacks(watchdog);
        onDismiss();
        // the message field gets its cursor back unless another screen has taken the focus meanwhile
        if(hasFocus() && !chat.isPaused() && focusBefore!=null && focusBefore.isAttachedToWindow() && focusBefore.isShown()) focusBefore.requestFocus();
        focusBefore=null;
        if(getParent() instanceof ViewGroup parent) parent.removeView(this);
    }
    protected void onDismiss() {}
    public boolean isClosed() {return closed;}

    /** Keeps ordinary taps and stationary long presses on the view's original handlers. */
    public static final class Touch implements View.OnTouchListener {
        public interface Factory {QuickTilesMenu open(View anchor);}
        private final BooleanSupplier enabled;
        private final Factory factory;
        private float x,y;
        private long started;
        private boolean down;
        private QuickTilesMenu menu;
        public Touch(BooleanSupplier enabled,Factory factory) {this.enabled=enabled;this.factory=factory;}
        public void close() {down=false;if(menu!=null){menu.dismiss();menu=null;}}
        @Override public boolean onTouch(View view,MotionEvent event) {
            if(menu!=null && menu.isClosed()) menu=null;
            if(menu!=null) {boolean consumed=menu.capture(event);if(event.getActionMasked()==MotionEvent.ACTION_UP || event.getActionMasked()==MotionEvent.ACTION_CANCEL){menu=null;down=false;}return consumed;}
            switch(event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: x=event.getRawX();y=event.getRawY();started=event.getEventTime();down=true;break;
                case MotionEvent.ACTION_MOVE:
                    if(down && event.getPointerCount()==1 && QuickGesture.starts(event.getEventTime()-started,ViewConfiguration.getLongPressTimeout(),(float)Math.hypot(event.getRawX()-x,event.getRawY()-y),ViewConfiguration.get(view.getContext()).getScaledTouchSlop(),enabled.getAsBoolean())) {
                        menu=factory.open(view);
                        if(menu!=null){view.cancelLongPress();view.setPressed(false);if(view.getParent()!=null) view.getParent().requestDisallowInterceptTouchEvent(true);return menu.capture(event);}
                    }
                    break;
                case MotionEvent.ACTION_UP: case MotionEvent.ACTION_CANCEL: down=false;break;
                case MotionEvent.ACTION_POINTER_DOWN: down=false;break;
            }
            return false;
        }
    }
}
