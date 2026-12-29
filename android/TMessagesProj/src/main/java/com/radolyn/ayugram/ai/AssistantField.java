package com.radolyn.ayugram.ai;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Shader;
import android.os.Build;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.animation.Interpolator;
import android.view.inputmethod.EditorInfo;

import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ActionBar.ThemeBind;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Dictation.DictationRebuild;

import java.util.function.Supplier;

/** Native composer text rendering, including the controller's own dictation rebuild. */
final class AssistantField extends EditTextBoldCursor {
    private final Theme.ResourcesProvider resourcesProvider;
    private final Paint fadePaint = new Paint();
    private final Matrix fadeMatrix = new Matrix();
    private LinearGradient fadeShader;
    private boolean topFade;
    private Supplier<DictationRebuild> rebuildSource;
    private long lineEnd;
    private Interpolator lineCurve;

    AssistantField(Context context, Theme.ResourcesProvider resourcesProvider) {
        super(context);
        this.resourcesProvider = resourcesProvider;
        setIncludeFontPadding(false);
        setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        setInputType(getInputType() | EditorInfo.TYPE_TEXT_FLAG_CAP_SENTENCES | EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE);
        setSingleLine(false);
        setMaxLines(6);
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18);
        setGravity(Gravity.BOTTOM);
        setPadding(0, dp(9), 0, dp(10));
        setBackground(null);
        setSaveEnabled(false);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) setFallbackLineSpacing(false);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM)
            setLocalePreferredLineHeightForMinimumUsed(false);
        setHintText(LocaleController.getString(R.string.HqAiWrite));
        updateColors();
    }

    void updateColors() {
        ThemeBind.textColor(this, Theme.key_chat_messagePanelText, resourcesProvider);
        ThemeBind.linkTextColor(this, Theme.key_chat_messageLinkOut, resourcesProvider);
        ThemeBind.highlightColor(this, Theme.key_chat_inTextSelectionHighlight, resourcesProvider);
        ThemeBind.editHintColor(this, Theme.key_chat_messagePanelHint, resourcesProvider);
        ThemeBind.hintTextColor(this, Theme.key_chat_messagePanelHint, resourcesProvider);
        ThemeBind.cursorColor(this, Theme.key_chat_messagePanelCursor, resourcesProvider);
        ThemeBind.editHandlesColor(this, Theme.key_chat_TextSelectionCursor, resourcesProvider);
    }

    void setRebuildSource(Supplier<DictationRebuild> source) {
        rebuildSource = source;
        invalidate();
    }

    void setTopFade(boolean enabled) {
        topFade = enabled;
        invalidate();
    }

    void setLineAnimation(long start, long end, Interpolator curve) {
        lineEnd = end;
        lineCurve = curve;
    }

    long getLineAnimationDuration(long fallback) {
        long remaining = lineEnd - SystemClock.uptimeMillis();
        return remaining > 0 ? Math.max(16, remaining) : fallback;
    }

    Interpolator getLineAnimationInterpolator(Interpolator fallback) {
        return lineEnd > SystemClock.uptimeMillis() && lineCurve != null ? lineCurve : fallback;
    }

    @Override
    protected Theme.ResourcesProvider getResourcesProvider() {
        return resourcesProvider;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        boolean fade = topFade && getScrollY() > 0 && getLayout() != null;
        int saved = -1;
        if (fade)
            saved = canvas.saveLayer(-dp(4), getScrollY() - dp(48), getWidth() + dp(4), getScrollY() + getHeight() + dp(48), null);
        DictationRebuild rebuild = rebuildSource == null ? null : rebuildSource.get();
        boolean rebuilding = rebuild != null && rebuild.isActive() && getLayout() != null;
        float x = getTotalPaddingLeft(), y = getTotalPaddingTop() + getOffsetY();
        int rebuilt = -1;
        if (rebuilding) rebuilt = rebuild.beginNew(canvas, x, y, getLayout().getWidth(), getLayout().getHeight());
        super.onDraw(canvas);
        if (rebuilding) rebuild.endNew(canvas, rebuilt, x, y, getLayout().getWidth(), getLayout().getHeight());
        if (fade) {
            if (fadeShader == null) {
                fadeShader = new LinearGradient(0, 0, 0, 1,
                    new int[]{0xFF000000, 0xB3000000, 0x00000000},
                    new float[]{0f, .45f, 1f}, Shader.TileMode.CLAMP);
                fadePaint.setShader(fadeShader);
                fadePaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_OUT));
            }
            float top = getScrollY() + getExtendedPaddingTop() - dp(2);
            float height = getLineHeight() * 1.05f;
            fadeMatrix.setScale(1, height);
            fadeMatrix.postTranslate(0, top);
            fadeShader.setLocalMatrix(fadeMatrix);
            canvas.drawRect(-dp(4), getScrollY() - dp(48), getWidth() + dp(4), top + height, fadePaint);
            canvas.restoreToCount(saved);
        }
    }
}
