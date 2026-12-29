/*

 This is the source code of exteraGram for Android.

 We do not and cannot prevent the use of our code,
 but be respectful and credit the original author.

 Copyright @exteraGram, 2022-2026

 Licensed under the GNU GPL v. 3 or later, with the additional terms
 in ADDITIONAL_TERMS.md at the root of the repository.

 Изменено для HQGram.

*/

package com.radolyn.ayugram.swipe;

import android.graphics.*;
import android.view.View;
import org.telegram.messenger.*;
import org.telegram.ui.ActionBar.Theme;
import java.util.List;

public final class SwipeChoices {
    private static final Paint text=new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint background=new Paint(Paint.ANTI_ALIAS_FLAG);
    private SwipeChoices() {}
    public static void draw(View parent,Canvas canvas,SwipePolicy gesture,float centerX,float centerY,
                            Theme.ResourcesProvider resources,float alpha) {
        List<SwipePolicy.Action> actions=gesture.actions();
        if(actions.size()<2 || alpha<=0) return;
        int selected=actions.indexOf(gesture.selected());
        text.setTypeface(AndroidUtilities.bold());
        text.setTextSize(AndroidUtilities.dp(12)*parent.getResources().getConfiguration().fontScale);
        text.setColor(Theme.getColor(Theme.key_chat_serviceText,resources));
        text.setAlpha((int)(255*alpha));
        background.setColor(Theme.getColor(Theme.key_chat_serviceBackground,resources));
        background.setAlpha((int)(225*alpha));
        float max=Math.max(0,Math.min(AndroidUtilities.dp(210),parent.getWidth()-AndroidUtilities.dp(32)));
        float step=AndroidUtilities.dp(36);
        for (int i=Math.max(0,selected-2);i<Math.min(actions.size(),selected+3);i++) {
            float y=centerY+(i-selected)*(gesture.upwards()?-step:step);
            if(y<AndroidUtilities.dp(22) || y>parent.getHeight()-AndroidUtilities.dp(22)) continue;
            String label=LocaleController.getString(SwipeSettings.title(actions.get(i)));
            label=(i==selected?"● ":"○ ")+label;
            while(text.measureText(label)>max && label.length()>2) label=label.substring(0,label.length()-2)+"…";
            float width=Math.min(max,text.measureText(label))+AndroidUtilities.dp(20);
            float right=Math.max(width+AndroidUtilities.dp(8),Math.min(parent.getWidth()-AndroidUtilities.dp(8),centerX-AndroidUtilities.dp(25)));
            RectF rect=new RectF(right-width,y-AndroidUtilities.dp(14),right,y+AndroidUtilities.dp(14));
            canvas.drawRoundRect(rect,AndroidUtilities.dp(14),AndroidUtilities.dp(14),background);
            text.setAlpha((int)(255*alpha*(i==selected?1f:.75f)));
            canvas.drawText(label,rect.left+AndroidUtilities.dp(10),y-(text.ascent()+text.descent())/2,text);
        }
    }
}
