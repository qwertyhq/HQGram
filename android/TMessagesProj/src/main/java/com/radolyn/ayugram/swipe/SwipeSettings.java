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

import org.telegram.messenger.*;
import org.telegram.ui.ActionBar.*;
import com.radolyn.ayugram.ui.AyuPaneDialogs;
import java.util.*;
import static org.telegram.messenger.LocaleController.getString;

public final class SwipeSettings {
    private static final String KEY="hq_swipe_actions";
    private SwipeSettings() {}
    public static List<SwipePolicy.Action> enabled(int account) {
        return SwipePolicy.parse(MessagesController.getMainSettings(account).getString(KEY,"REPLY"));
    }
    private static void save(int account,List<SwipePolicy.Action> actions) {
        StringJoiner joined=new StringJoiner(",");
        for (SwipePolicy.Action a:actions) joined.add(a.name());
        MessagesController.getMainSettings(account).edit().putString(KEY,joined.toString()).apply();
    }
    public static int title(SwipePolicy.Action action) {
        return switch(action) {
            case REPLY -> R.string.Reply;
            case FORWARD -> R.string.Forward;
            case SAVE -> R.string.SavedMessages;
            case COPY -> R.string.Copy;
            case TRANSLATE -> R.string.TranslateMessage;
            case REMIND -> R.string.SetReminder;
            case ASSISTANT -> R.string.HqAiTitle;
            case DELETE -> R.string.Delete;
        };
    }
    public static int icon(SwipePolicy.Action action) {
        return switch(action) {
            case REPLY -> R.drawable.menu_reply;
            case FORWARD -> R.drawable.msg_forward;
            case SAVE -> R.drawable.msg_saved;
            case COPY -> R.drawable.msg_copy;
            case TRANSLATE -> R.drawable.msg_translate;
            case REMIND -> R.drawable.msg_calendar2;
            case ASSISTANT -> R.drawable.msg_bot;
            case DELETE -> R.drawable.msg_delete;
        };
    }
    private static void show(BaseFragment host,AlertDialog dialog) {
        Runnable[] clear={()->{}};
        android.app.Dialog shown=host.showDialog(dialog,d->clear[0].run());
        if (shown!=null) clear[0]=AyuPaneDialogs.attach(host,shown);
    }
    public static void show(BaseFragment host) {
        if (host.getParentActivity()==null) return;
        int account=host.getCurrentAccount();
        List<SwipePolicy.Action> selected=new ArrayList<>(enabled(account));
        List<SwipePolicy.Action> rows=new ArrayList<>(selected);
        for (SwipePolicy.Action action:SwipePolicy.Action.values()) if (!rows.contains(action)) rows.add(action);
        CharSequence[] labels=new CharSequence[rows.size()];
        for(int i=0;i<rows.size();i++) labels[i]=(selected.contains(rows.get(i))?"✓ ":"    ")+getString(title(rows.get(i)));
        show(host,new AlertDialog.Builder(host.getParentActivity(),host.getResourceProvider())
            .setTitle(getString(R.string.AyuSwipeActions)).setItems(labels,(d,which)->{
                if (host.getParentActivity()==null || host.getCurrentAccount()!=account) return;
                SwipePolicy.Action action=rows.get(which);
                boolean on=selected.contains(action);
                CharSequence[] choices=on?new CharSequence[]{getString(R.string.AyuSwipeDisable),getString(R.string.AyuSwipeUp),getString(R.string.AyuSwipeDown)}:
                    new CharSequence[]{getString(R.string.AyuSwipeEnable)};
                show(host,new AlertDialog.Builder(host.getParentActivity(),host.getResourceProvider())
                    .setTitle(getString(title(action))).setItems(choices,(dialog,index)->{
                        if (host.getCurrentAccount()!=account) return;
                        if (index==0) {
                            if(on) { if(selected.size()>1) selected.remove(action); }
                            else selected.add(action);
                        } else {
                            List<SwipePolicy.Action> moved=SwipePolicy.move(selected,action,index==1?-1:1);
                            selected.clear();selected.addAll(moved);
                        }
                        save(account,selected);
                        show(host);
                    }).setNegativeButton(getString(R.string.Cancel),(dialog,index)->show(host)).create());
            }).setNegativeButton(getString(R.string.Close),null).create());
    }
}
