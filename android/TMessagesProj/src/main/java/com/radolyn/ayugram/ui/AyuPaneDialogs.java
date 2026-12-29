package com.radolyn.ayugram.ui;

import android.app.Dialog;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.BottomSheet;

/** Keeps our dialog inside the fragment's pane without replacing its dismissal callback. */
public final class AyuPaneDialogs {
    private AyuPaneDialogs() {}

    /** The owner calls the returned cleanup from onDialogDismiss or when its view is destroyed. */
    public static Runnable attach(BaseFragment host,Dialog dialog) {
        if (dialog instanceof BottomSheet) return () -> {};
        return bind(host,dialog,false);
    }

    /** The caller's BottomSheet uses fullWidth=true so its content follows the pane window. */
    public static Runnable attachSheet(BaseFragment host,BottomSheet dialog) {
        return bind(host,dialog,true);
    }

    private static Runnable bind(BaseFragment host,Dialog dialog,boolean sheet) {
        View pane=host==null?null:host.getFragmentView();
        Window window=dialog.getWindow();
        if (pane==null || window==null) return () -> {};
        View decor=window.getDecorView();
        View app=host.getParentActivity()==null?null:host.getParentActivity().getWindow().getDecorView();
        Runnable resize=() -> fit(host,dialog,pane,sheet);
        View.OnLayoutChangeListener listener=(v,l,t,r,b,ol,ot,or,ob) -> {
            if (l!=ol || t!=ot || r!=or || b!=ob) pane.post(resize);
        };
        pane.addOnLayoutChangeListener(listener);
        decor.addOnLayoutChangeListener(listener);
        if (app!=null) app.addOnLayoutChangeListener(listener);
        pane.post(resize);
        return () -> {
            pane.removeCallbacks(resize);
            pane.removeOnLayoutChangeListener(listener);
            decor.removeOnLayoutChangeListener(listener);
            if (app!=null) app.removeOnLayoutChangeListener(listener);
        };
    }

    /** For standalone pickers without an existing dismissal listener. */
    public static <T extends Dialog> T show(BaseFragment host,T dialog) {
        dialog.show();
        Runnable cleanup=attach(host,dialog);
        dialog.setOnDismissListener(d -> cleanup.run());
        return dialog;
    }

    private static void fit(BaseFragment host,Dialog dialog,View pane,boolean sheet) {
        View current=host.getFragmentView();
        if (current!=null) pane=current;
        Window window=dialog.getWindow();
        if (window==null || !dialog.isShowing() || pane.getWidth()<=0 || host.getParentActivity()==null) return;
        View app=host.getParentActivity().getWindow().getDecorView();
        int[] panel=new int[2],origin=new int[2];
        pane.getLocationOnScreen(panel);
        app.getLocationOnScreen(origin);
        int width=AyuSettingsLayoutPolicy.dialogWidth(pane.getWidth(),AndroidUtilities.density);
        if (width==0) return;
        int left=AyuSettingsLayoutPolicy.dialogLeft(panel[0]-origin[0],pane.getWidth(),width,app.getWidth());
        WindowManager.LayoutParams params=window.getAttributes();
        int gravity=Gravity.LEFT|(sheet?Gravity.TOP:Gravity.CENTER_VERTICAL);
        if (params.width==width && params.x==left && params.gravity==gravity
                && (!sheet || params.height==WindowManager.LayoutParams.MATCH_PARENT)) return;
        if (sheet) params.height=WindowManager.LayoutParams.MATCH_PARENT;
        params.width=width;
        params.x=left;
        params.y=0;
        params.gravity=gravity;
        window.setAttributes(params);
    }
}
