/*
 * PDF viewer inspired by exteraGram for Android.
 * Copyright @exteraGram, 2022-2026.
 * Licensed under the GNU GPL v. 3 or later.
 * Изменено для HQGram.
 */
package com.radolyn.ayugram.pdf;

import android.os.Build;
import android.view.View;
import com.radolyn.ayugram.lock.ChatLocks;
import org.telegram.messenger.*;
import org.telegram.tgnet.TLRPC;
import org.telegram.tlgen.*;
import org.telegram.ui.LaunchActivity;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.INavigationLayout;
import java.io.File;
import java.util.List;

/** Telegram retains ownership of downloaded files and of all original protection rules. */
public final class HqPdf {
    private HqPdf() {}
    public static boolean open(BaseFragment host,MessageObject message) {
        if (host==null || host.getParentActivity()==null || message==null || host.getCurrentAccount()!=message.currentAccount
                || !com.radolyn.ayugram.ExtraOptions.enabled(message.currentAccount,"pdf") || !available(message)) return false;
        TLRPC.Document document=message.getDocument();
        if (document==null || !("application/pdf".equalsIgnoreCase(document.mime_type)
                || FileLoader.getDocumentFileName(document).toLowerCase(java.util.Locale.ROOT).endsWith(".pdf"))) return false;
        File file=null;
        String attached=message.messageOwner.attachPath;
        if (attached!=null && !attached.isEmpty()) {
            File candidate=new File(attached);
            if (candidate.isFile()) file=candidate;
        }
        if (file==null) file=FileLoader.getInstance(message.currentAccount).getPathToMessage(message.messageOwner);
        if (!file.isFile()) return false;
        if (!PdfPolicy.file(file.length())) {
            android.widget.Toast.makeText(host.getParentActivity(),LocaleController.getString(R.string.HqPdfTooLarge),android.widget.Toast.LENGTH_LONG).show();
            return false;
        }
        PdfViewer screen=new PdfViewer(message,file,host instanceof ChatActivity);
        if (host.getParentActivity() instanceof LaunchActivity launch && launch.getRightActionBarLayout()!=null
                && launch.getRightActionBarLayout().getView().getVisibility()==View.VISIBLE
                && launch.getRightActionBarLayout().getLastFragment() instanceof ChatActivity) {
            return launch.getActionBarLayout().presentFragment(new INavigationLayout.NavigationParams(screen).setCheckPresentFromDelegate(false));
        }
        return host.presentFragment(new INavigationLayout.NavigationParams(screen).forceRightLayout());
    }
    static boolean available(MessageObject message) {
        if (message==null || message.messageOwner==null || message.deleted || message.isSponsored()) return false;
        long dialog=message.getDialogId();
        TLRPC.Message m=message.messageOwner;
        return dialog!=0 && !DialogObject.isEncryptedDialog(dialog) && !ChatLocks.configured(message.currentAccount,dialog)
            && !ChatLocks.closed(message.currentAccount,dialog) && !message.isEphemeral()
            && m.ttl_period==0 && m.ttl==0 && m.destroyTime==0 && m.destroyTimeMillis==0
            && (m.media==null || m.media.ttl_seconds==0);
    }
    static boolean copyable(MessageObject message) {
        if (!available(message)) return false;
        long dialog=message.getDialogId();
        MessagesController mc=MessagesController.getInstance(message.currentAccount);
        TLGen_Chat group=dialog<0?mc.getChat(-dialog):null;
        TLRPC.Message m=message.messageOwner;
        return PdfPolicy.copy(Build.VERSION.SDK_INT>=35,false,false,
            m.noforwards || mc.isPeerNoForwards(dialog) || group!=null && group.noforwards,
            m.paid_message_stars!=0 || m.paid_suggested_post_stars || m.paid_suggested_post_ton || m.media instanceof TLRPC.TL_messageMediaPaidMedia);
    }
    static void external(BaseFragment host,MessageObject message) {
        if (host.getParentActivity()==null || !available(message) || !canExport(message)) return;
        try { AndroidUtilities.openForView(message,host.getParentActivity(),host.getResourceProvider(),false); }
        catch (Exception unavailable) { android.widget.Toast.makeText(host.getParentActivity(),LocaleController.getString(R.string.HqPdfExternalError),android.widget.Toast.LENGTH_LONG).show(); }
    }
    static boolean canExport(MessageObject message) {
        if (!available(message)) return false;
        MessagesController mc=MessagesController.getInstance(message.currentAccount);
        TLRPC.Message m=message.messageOwner;
        TLGen_Chat group=message.getDialogId()<0?mc.getChat(-message.getDialogId()):null;
        return !m.noforwards && !mc.isPeerNoForwards(message.getDialogId()) && (group==null || !group.noforwards)
            && m.paid_message_stars==0 && !m.paid_suggested_post_stars && !m.paid_suggested_post_ton
            && !(m.media instanceof TLRPC.TL_messageMediaPaidMedia);
    }

    /** Called after Telegram redistributes its stacks. The PDF stays opposite the chat when expanded. */
    public static void layout(LaunchActivity launch,boolean split) {
        INavigationLayout left=launch.getActionBarLayout(),right=launch.getRightActionBarLayout();
        if (left==null || right==null) return;
        if (split) {
            // A lone PDF stays: moving it would leave the visible right pane empty.
            if (right.getFragmentStack().size()<2 || !(right.getLastFragment() instanceof PdfViewer pdf) || !pdf.besideChat) return;
            move(pdf,right,left);
        } else {
            List<BaseFragment> stack=left.getFragmentStack();
            for (int i=stack.size()-2;i>0;i--) if (stack.get(i) instanceof PdfViewer pdf && pdf.besideChat) {
                for (int j=i+1;j<stack.size();j++) if (!(stack.get(j) instanceof ChatActivity)) return;
                move(pdf,left,left);return;
            }
        }
    }
    private static void move(PdfViewer pdf,INavigationLayout from,INavigationLayout to) {
        pdf.movingPane();pdf.onPause();pdf.onFragmentDestroy();pdf.setParentLayout(null);
        from.getFragmentStack().remove(pdf);
        to.addFragmentToStack(pdf);
        from.rebuildFragments(INavigationLayout.REBUILD_FLAG_REBUILD_LAST);
        if (from!=to) to.rebuildFragments(INavigationLayout.REBUILD_FLAG_REBUILD_LAST);
    }
}
