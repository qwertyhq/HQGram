package com.radolyn.ayugram.ai;

import android.content.Context;
import android.widget.TextView;
import org.telegram.messenger.LocaleController;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.RadioCell;

import static org.telegram.messenger.AndroidUtilities.dp;

/** Keep the native radio button clear of long model and provider names. */
final class PickerRadioCell extends RadioCell {
    private final TextView title;

    PickerRadioCell(Context context, Theme.ResourcesProvider resources) {
        super(context, true, 21, resources);
        title = (TextView) getChildAt(0);
        title.setSingleLine(false);
        title.setMaxLines(Integer.MAX_VALUE);
        title.setEllipsize(null);
        title.setPadding(0, dp(12), 0, dp(12));
        LayoutParams params = (LayoutParams) title.getLayoutParams();
        params.height = LayoutParams.WRAP_CONTENT;
        if (LocaleController.isRTL) params.leftMargin = dp(55);
        else params.rightMargin = dp(55);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        super.onMeasure(widthSpec, heightSpec);
        LayoutParams params = (LayoutParams) title.getLayoutParams();
        int width = Math.max(0, getMeasuredWidth() - params.leftMargin - params.rightMargin);
        title.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        setMeasuredDimension(getMeasuredWidth(), Math.max(dp(50), title.getMeasuredHeight()));
    }
}
