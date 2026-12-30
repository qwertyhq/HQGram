package com.radolyn.ayugram.ai;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import java.lang.ref.WeakReference;
import org.telegram.messenger.*;
import org.telegram.ui.ActionBar.*;
import org.telegram.ui.Components.AvatarDrawable;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Stories.recorder.ButtonWithCounterView;
import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.getString;
import static org.telegram.messenger.R.drawable.*;

final class MascotPicker extends BottomSheet {
    private static final String KEY="hq_ai_mascot";
    private static final int[] names={R.string.HqAiMascotPlanet,R.string.HqAiMascotRobot,R.string.HqAiMascotCat,
        R.string.HqAiMascotGhost,R.string.HqAiMascotOwl,R.string.HqAiMascotCapybara,R.string.HqAiMascotNone};

    // Each row follows Pose for the face, then the two full figures used by the picker.
    private static final int[][] images={
        {hq_mascot_planet_hello_face,hq_mascot_planet_think_face,hq_mascot_planet_happy_face,hq_mascot_planet_sorry_face,
            hq_mascot_planet_hello,hq_mascot_planet_happy},
        {hq_mascot_robot_hello_face,hq_mascot_robot_think_face,hq_mascot_robot_happy_face,hq_mascot_robot_sorry_face,
            hq_mascot_robot_hello,hq_mascot_robot_happy},
        {hq_mascot_cat_hello_face,hq_mascot_cat_think_face,hq_mascot_cat_happy_face,hq_mascot_cat_sorry_face,
            hq_mascot_cat_hello,hq_mascot_cat_happy},
        {hq_mascot_ghost_hello_face,hq_mascot_ghost_think_face,hq_mascot_ghost_happy_face,hq_mascot_ghost_sorry_face,
            hq_mascot_ghost_hello,hq_mascot_ghost_happy},
        {hq_mascot_owl_hello_face,hq_mascot_owl_think_face,hq_mascot_owl_happy_face,hq_mascot_owl_sorry_face,
            hq_mascot_owl_hello,hq_mascot_owl_happy},
        {hq_mascot_capybara_hello_face,hq_mascot_capybara_think_face,hq_mascot_capybara_happy_face,hq_mascot_capybara_sorry_face,
            hq_mascot_capybara_hello,hq_mascot_capybara_happy},
    };

    static Mascot current() {
        return Mascot.from(MessagesController.getGlobalMainSettings().getString(KEY,null));
    }

    static String name(Mascot mascot) { return getString(names[mascot.ordinal()]); }

    static boolean animate(View view) {
        return view.isShown() && view.hasWindowFocus() && view.getWindowVisibility()==View.VISIBLE
            && SharedConfig.animationsEnabled() && !LiteMode.isPowerSaverApplied() && LiteMode.isEnabled(LiteMode.FLAG_ANIMATED_STICKERS_CHAT)
            && (Build.VERSION.SDK_INT>=26?ValueAnimator.areAnimatorsEnabled():
                Settings.Global.getFloat(view.getContext().getContentResolver(),Settings.Global.ANIMATOR_DURATION_SCALE,1)>0);
    }

    static void image(BackupImageView view,Mascot mascot,Mascot.Pose pose,boolean face,int size) {
        int resource=mascot==Mascot.NONE?0:images[mascot.ordinal()][face?pose.ordinal():pose==Mascot.Pose.HAPPY?5:4];
        int pixels=dp(size);
        Long key=((long)resource<<32)|pixels;
        if (key.equals(view.getTag())) return;
        view.setTag(key);
        if (resource==0) {
            AvatarDrawable avatar=new AvatarDrawable();
            avatar.setAvatarType(AvatarDrawable.AVATAR_TYPE_FILTER_BOTS);
            view.getImageReceiver().setCrossfadeWithOldImage(false);
            view.setImageDrawable(avatar);
            return;
        }
        WeakReference<BackupImageView> target=new WeakReference<>(view);
        Utilities.globalQueue.postRunnable(()->{
            int source=face?192:512;
            BitmapFactory.Options options=new BitmapFactory.Options();
            options.inSampleSize=Math.max(1,Integer.highestOneBit(source/pixels));
            options.inDensity=source/options.inSampleSize;
            options.inTargetDensity=Math.min(source,pixels);
            Bitmap bitmap=BitmapFactory.decodeResource(ApplicationLoader.applicationContext.getResources(),resource,options);
            AndroidUtilities.runOnUIThread(()->{
                BackupImageView picture=target.get();
                if (picture==null || picture.getTag()!=key || bitmap==null) return;
                ImageReceiver receiver=picture.getImageReceiver();
                boolean fade=face && receiver.getDrawable()!=null && animate(picture);
                receiver.setCrossfadeWithOldImage(fade);
                receiver.setForceCrossfade(fade);
                receiver.setCrossfadeDuration(180);
                picture.setImageBitmap(bitmap);
            });
        });
    }

    static void show(BaseFragment host,Runnable changed) {
        if (host.getParentActivity()==null) return;
        MascotPicker sheet=new MascotPicker(host,changed);
        if (host.showDialog(sheet,d->sheet.clearTiles())!=null) LiteMode.addOnPowerSaverAppliedListener(sheet.powerChanged);
    }

    private final GridLayout grid;
    private final ScrollView scroll;
    private BackupImageView preview;
    private Mascot selected=current();
    private final Utilities.Callback<Boolean> powerChanged=enabled->{ if (enabled) resetPreview(); };
    private final Runnable reset=this::resetPreview;

    private void resetPreview() {
        AndroidUtilities.cancelRunOnUIThread(reset);
        if (preview!=null) image(preview,selected,Mascot.Pose.HELLO,false,84);
        preview=null;
    }

    private void clearTiles() {
        LiteMode.removeOnPowerSaverAppliedListener(powerChanged);
        AndroidUtilities.cancelRunOnUIThread(reset);
        preview=null;
        grid.removeAllViews();
    }

    @Override protected boolean canDismissWithSwipe() {
        return scroll==null || !scroll.canScrollVertically(-1);
    }

    private MascotPicker(BaseFragment host,Runnable changed) {
        super(host.getParentActivity(),true,host.getResourceProvider());
        Context context=getContext();
        // The window stays full-screen, so the dim layer covers the entire app.
        fullWidth=!AndroidUtilities.isTablet();
        setTitle(getString(R.string.HqAiMascot),true);
        setOnKeyListener((dialog,key,event)->{
            if (key!=KeyEvent.KEYCODE_ESCAPE) return false;
            if (event.getAction()==KeyEvent.ACTION_UP) dismiss();
            return true;
        });
        scroll=new ScrollView(context);
        LinearLayout rows=new LinearLayout(context);
        rows.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(rows);
        setCustomView(scroll);
        grid=new GridLayout(context) {
            private int columns;
            @Override protected void onMeasure(int width,int height) {
                int available=MeasureSpec.getSize(width);
                int count=available<dp(280)?2:available<dp(400)?3:4;
                if (columns!=count) {
                    columns=count;
                    for (int i=0;i<getChildCount();i++) {
                        GridLayout.LayoutParams params=new GridLayout.LayoutParams(spec(i/count),spec(i%count,1f));
                        params.width=0;
                        params.setMargins(dp(3),dp(3),dp(3),dp(3));
                        getChildAt(i).setLayoutParams(params);
                    }
                }
                super.onMeasure(width,height);
            }
            @Override public void onWindowFocusChanged(boolean focused) {
                super.onWindowFocusChanged(focused);
                if (!focused) resetPreview();
            }
        };
        scroll.setOnScrollChangeListener((v,x,y,oldX,oldY)->{
            if (preview!=null && !preview.getGlobalVisibleRect(new Rect())) resetPreview();
        });
        rows.addView(grid,LayoutHelper.createLinear(-1,-2,10,0,10,0));
        for (Mascot mascot:Mascot.values()) {
            FrameLayout tile=new FrameLayout(context);
            grid.addView(tile);
            BackupImageView picture=new BackupImageView(context);
            image(picture,mascot,Mascot.Pose.HELLO,false,84);
            if (mascot==Mascot.NONE) picture.setSize(dp(60),dp(60));
            else picture.setAspectFit(true);
            tile.addView(picture,LayoutHelper.createFrame(-1,84,Gravity.TOP,0,6,0,0));
            TextView label=new TextView(context);
            label.setText(name(mascot));
            label.setTextSize(14);
            label.setTextColor(getThemedColor(Theme.key_dialogTextBlack));
            label.setGravity(Gravity.CENTER);
            label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            tile.addView(label,LayoutHelper.createFrame(-1,-2,Gravity.TOP,2,94,2,8));
            ImageView check=new ImageView(context);
            check.setImageResource(R.drawable.checkbig);
            check.setColorFilter(getThemedColor(Theme.key_dialogTextBlue));
            tile.addView(check,LayoutHelper.createFrame(20,20,Gravity.TOP|Gravity.END,0,5,5,0));
            tile.setContentDescription(name(mascot));
            tile.setFocusable(true);
            tile.setOnClickListener(v->{
                resetPreview();
                selected=mascot;
                MessagesController.getGlobalMainSettings().edit().putString(KEY,mascot.id).apply();
                mark();
                changed.run();
                if (mascot!=Mascot.NONE && animate(picture)) {
                    preview=picture;
                    image(picture,mascot,Mascot.Pose.HAPPY,false,84);
                    AndroidUtilities.runOnUIThread(reset,900);
                }
            });
        }
        mark();
        ButtonWithCounterView done=new ButtonWithCounterView(context,host.getResourceProvider());
        done.setText(getString(R.string.HqAiCardDone));
        done.setOnClickListener(v->dismiss());
        rows.addView(done,LayoutHelper.createLinear(-1,48,16,12,16,4));
    }

    private void mark() {
        int accent=getThemedColor(Theme.key_dialogTextBlue);
        for (int i=0;i<grid.getChildCount();i++) {
            FrameLayout tile=(FrameLayout)grid.getChildAt(i);
            boolean on=i==selected.ordinal();
            tile.setSelected(on);
            tile.getChildAt(2).setVisibility(on?View.VISIBLE:View.GONE);
            GradientDrawable border=new GradientDrawable();
            border.setCornerRadius(dp(16));
            if (on) border.setStroke(dp(2),accent);
            tile.setBackground(border);
        }
    }
}
