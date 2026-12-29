/* HQGram sectioned settings, GNU GPL version 3 or later. */
package com.radolyn.ayugram.ui;

import android.content.Context;
import android.app.Dialog;
import android.view.Gravity;
import android.widget.FrameLayout;
import java.util.IdentityHashMap;
import java.util.Map;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.INavigationLayout;
import android.view.View;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.UniversalFragment;

/** Use Telegram's own glass header and system-bar insets on each settings page. */
public abstract class AyuSettingsPage extends UniversalFragment {
    private final Map<Dialog,Runnable> dialogBindings=new IdentityHashMap<>();

    @Override protected boolean useSimpleActionBar() { return true; }
    @Override public boolean isSupportEdgeToEdge() { return true; }
    @Override protected RecyclerListView getListViewForSimpleGlass() { return listView; }

    @Override public View createView(Context context) {
        setHasOwnBackground(true);
        super.createView(context);
        listView.setSections();
        listView.setSectionsDrawBackground(true);
        contentView.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> resizeList(r-l));
        contentView.post(() -> resizeList(contentView.getWidth()));
        return fragmentView;
    }
    private void resizeList(int paneWidth) {
        int width=AyuSettingsLayoutPolicy.contentWidth(paneWidth,AndroidUtilities.density);
        if (width<=0 || !(listView.getLayoutParams() instanceof FrameLayout.LayoutParams params)
                || params.width==width) return;
        int first=listView.layoutManager.findFirstVisibleItemPosition();
        View top=first<0?null:listView.layoutManager.findViewByPosition(first);
        int offset=top==null?0:top.getTop()-listView.getPaddingTop();
        params.width=width;
        params.gravity=Gravity.TOP|Gravity.CENTER_HORIZONTAL;
        listView.setLayoutParams(params);
        if (first>=0) listView.post(() -> listView.layoutManager.scrollToPositionWithOffset(first,offset));
    }

    @Override public boolean presentFragment(BaseFragment child) {
        if (child instanceof AyuSettingsPage)
            return super.presentFragment(new INavigationLayout.NavigationParams(child).forceRightLayout());
        return super.presentFragment(child);
    }

    @Override public Dialog showDialog(Dialog dialog,boolean allowInTransition,Dialog.OnDismissListener dismiss) {
        Dialog shown=super.showDialog(dialog,allowInTransition,dismiss);
        if (shown!=null) dialogBindings.put(shown,AyuPaneDialogs.attach(this,shown));
        return shown;
    }

    @Override protected void onDialogDismiss(Dialog dialog) {
        Runnable clear=dialogBindings.remove(dialog);
        if (clear!=null) clear.run();
        super.onDialogDismiss(dialog);
    }

    @Override public void onFragmentDestroy() {
        for (Runnable clear:dialogBindings.values()) clear.run();
        dialogBindings.clear();
        super.onFragmentDestroy();
    }
}
