package com.radolyn.ayugram.ai;

import android.graphics.Canvas;
import me.vkryl.android.animator.FactorAnimator;
import org.telegram.ui.recyclerview.ChatListItemAnimator;
import static org.telegram.messenger.AndroidUtilities.dp;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.Interpolator;
import android.widget.ImageView;
import androidx.core.graphics.ColorUtils;
import org.telegram.messenger.R;
import org.telegram.messenger.Utilities;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.AIEditorAlert;
import org.telegram.ui.Components.SizeNotifierFrameLayout;
import org.telegram.ui.Components.blur3.BlurredBackgroundDrawableViewFactory;
import org.telegram.ui.Components.blur3.drawable.color.BlurredBackgroundColorProviderThemed;
import org.telegram.ui.Components.blur3.drawable.color.impl.BlurredBackgroundProviderImpl;
import org.telegram.ui.Components.chat.ChatInputViewsContainer;
import org.telegram.ui.Components.chat.WallpaperBitmapProvider;
import org.telegram.ui.Components.inset.WindowInsetsStateHolder;
import org.telegram.ui.Dictation.DictationController;
import org.telegram.ui.Dictation.DictationOverlay;

import static org.telegram.messenger.LocaleController.getString;

/** Anchors belong to one view tree, including while a Fold replaces that tree. */
final class AssistantDictation implements DictationController.Host {
    private final AssistantChat page;
    private final SizeNotifierFrameLayout root;
    private final ChatInputViewsContainer island;
    private final AssistantField field;
    private final ImageView add, send, mic;
    private final View list;
    private final BlurredBackgroundDrawableViewFactory glass;
    private final int[] location=new int[2];
    private float hidden, emoji;
    private int tint;
    final DictationController controller;

    AssistantDictation(AssistantChat page, SizeNotifierFrameLayout root, ChatInputViewsContainer island,
                       AssistantField field, ImageView add, ImageView send, ImageView mic, View list) {
        this.page=page;
        this.root=root;
        this.island=island;
        this.field=field;
        this.add=add;
        this.send=send;
        this.mic=mic;
        this.list=list;
        // The outer page already consumes the system insets and resizes for the IME.
        island.setWindowInsetsProvider(new WindowInsetsStateHolder(island::checkInsets));
        island.setClipChildren(false);
        island.getInputIslandBubbleContainer().setClipChildren(false);
        glass=new BlurredBackgroundDrawableViewFactory(new WallpaperBitmapProvider()
                .updateSourceFromBackgroundViewDrawable(root.getBackgroundImage()));
        Theme.ResourcesProvider rp=getResourcesProvider();
        BlurredBackgroundColorProviderThemed colors=new BlurredBackgroundColorProviderThemed(rp,Theme.key_chat_messagePanelBackground) {
            @Override public int getBackgroundColor() {
                if (!BlurredBackgroundProviderImpl.checkBlurEnabled(page.getCurrentAccount(),rp))
                    return ColorUtils.setAlphaComponent(Theme.getColor(Theme.key_chat_messagePanelBackground,rp),255);
                return dark()?super.getBackgroundColor():ColorUtils.setAlphaComponent(super.getBackgroundColor(),216);
            }
            @Override public int getStrokeColorTop() {
                int stroke=super.getStrokeColorTop();
                return stroke!=0 && dark()?0x16FFFFFF:stroke;
            }
            private boolean dark() { return rp!=null?rp.isDark():Theme.isCurrentThemeDark(); }
        };
        colors.setCompactOutlineKey(Theme.key_chat_compact_inputGlassOutline);
        island.setInputIslandBubbleDrawable(glass.create(island,colors));
        island.setUnderKeyboardBackgroundDrawable(glass.create(island,colors));
        controller=new DictationController(root.getContext(),this) {
            private int prefix;
            private char last;
            @Override public void start() {
                prefix=field.length();
                last=prefix==0?0:field.getText().charAt(prefix-1);
                super.start();
            }
            @Override public void onCancel() {
                boolean restore=isListening() && Character.isWhitespace(last) && field.length()>=prefix
                        && field.getText().charAt(prefix-1)==last;
                super.onCancel();
                // Native cancel trims its separator even when the owner supplied it.
                if (restore && field.length()==prefix-1) field.append(String.valueOf(last));
            }
        };
        field.setRebuildSource(controller::getRebuild);
        setEmojiTint(0,0);
    }

    static final class Island extends ChatInputViewsContainer {
        private final AssistantField field;
        private final FactorAnimator height=new FactorAnimator(0,new FactorAnimator.Target() {
            @Override public void onFactorChanged(int id,float value,float fraction,FactorAnimator animator) {
                requestLayout();
            }
            @Override public void onFactorChangeFinished(int id,float value,FactorAnimator animator) {}
        },
                ChatListItemAnimator.DEFAULT_INTERPOLATOR,ChatListItemAnimator.DEFAULT_DURATION);

        Island(AssistantField field) {
            super(field.getContext());
            this.field=field;
            // The native container translates its children up by INPUT_BUBBLE_BOTTOM itself.
            setPadding(0,dp(7)+dp(INPUT_BUBBLE_BOTTOM),0,0);
            setClipToPadding(false);
        }

        @Override protected void onMeasure(int widthSpec,int heightSpec) {
            super.onMeasure(widthSpec,heightSpec);
            int target=getInputIslandBubbleContainer().getMeasuredHeight();
            if (height.getFactor()==0 || !isLaidOut()) height.forceFactor(target);
            else if (height.getToFactor()!=target) {
                height.setDuration(field.getLineAnimationDuration(ChatListItemAnimator.DEFAULT_DURATION));
                height.setInterpolator(field.getLineAnimationInterpolator(ChatListItemAnimator.DEFAULT_INTERPOLATOR));
                height.animateTo(target);
            }
            int value=Math.round(height.getFactor());
            setInputBubbleHeight(value);
            setMeasuredDimension(getMeasuredWidth(),value+getPaddingTop());
        }
    }

    void updateColors() {
        field.updateColors();
        island.updateColors();
        controller.updateColors();
        setEmojiTint(0,0);
    }

    boolean closeMenu() {
        for (int i=root.getChildCount()-1;i>=0;i--)
            if (root.getChildAt(i) instanceof DictationOverlay overlay && overlay.closeMenu()) return true;
        return false;
    }

    @Override public AssistantField getEditText() { return field; }
    @Override public View getCancelAnchor() { return add; }
    @Override public View getEmojiButton() { return add; }
    @Override public View getRightAnchor() { return send; }
    @Override public View getChatList() { return list; }
    @Override public ViewGroup getRoot() { return root; }
    @Override public ChatInputViewsContainer getInputContainer() { return island; }
    @Override public BlurredBackgroundDrawableViewFactory getGlassFactory() { return glass; }
    @Override public int getCurrentAccount() { return page.getCurrentAccount(); }
    @Override public long getDialogId() { return 0; }
    @Override public Theme.ResourcesProvider getResourcesProvider() { return page.getResourceProvider(); }
    @Override public void presentFragment(BaseFragment fragment) { page.presentFragment(fragment); }
    @Override public boolean getSendRestInWindow(float[] out) {
        Drawable icon=send.getDrawable();
        if (send.getWidth()==0 || icon==null) return false;
        send.getLocationInWindow(location);
        out[0]=location[0]+send.getWidth()/2f;
        out[1]=location[1]+send.getHeight()/2f;
        out[2]=Math.min(send.getWidth(),send.getHeight())/2f;
        out[3]=out[0]-icon.getIntrinsicWidth()/2f;
        out[4]=out[1]-icon.getIntrinsicHeight()/2f;
        return true;
    }
    @Override public void setNativeButtonsHidden(float t) {
        hidden=t;
        send.setAlpha(1-t);
        mic.setAlpha(1-t);
        setEmojiShown(emoji);
    }
    @Override public void setEmojiShown(float t) {
        emoji=t;
        float alpha=1-hidden*(1-t);
        add.setAlpha(alpha);
        add.setScaleX(alpha);
        add.setScaleY(alpha);
    }
    @Override public void setEmojiTint(int color,float k) {
        int base=Theme.getColor(Theme.key_glass_defaultIcon,getResourcesProvider());
        int value=k<=.004f?base:ColorUtils.blendARGB(base,color|0xff000000,Math.min(1,k))&0xf8f8f8f8;
        if (value!=tint) add.setColorFilter(tint=value);
    }
    @Override public void setListeningHint(CharSequence hint) {
        field.setHintText(hint==null?getString(R.string.HqAiWrite):"",true);
        field.setFitHint(hint,true);
    }
    @Override public void setTopFade(boolean on) { field.setTopFade(on); }
    @Override public void setLineAnimation(long start,long end,Interpolator curve) { field.setLineAnimation(start,end,curve); }
    @Override public void onActiveChanged() { page.dictationChanged(controller); }
    @Override public void send() { page.sendDictation(controller); }
    @Override public void openAiEditor(CharSequence text,Utilities.Callback<CharSequence> use) {
        page.showDialog(new AIEditorAlert(root.getContext(),getResourcesProvider()).setText(text).setOnUse(use));
    }
    @Override public void drawBackdrop(Canvas canvas) {
        Drawable wallpaper=root.getBackgroundImage();
        if (wallpaper!=null) wallpaper.draw(canvas);
        canvas.save();
        list.getLocationInWindow(location);
        int x=location[0], y=location[1];
        root.getLocationInWindow(location);
        canvas.translate(x-location[0],y-location[1]);
        list.draw(canvas);
        canvas.restore();
    }
}
