package com.radolyn.ayugram.online;

import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.View;
import com.radolyn.ayugram.ui.AyuSettingsPage;
import org.telegram.messenger.*;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tlgen.*;
import org.telegram.ui.ActionBar.ActionBarAnimatedSubtitleOverlayContainer;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.DialogsActivity;
import org.telegram.ui.Components.*;
import java.text.Collator;
import java.util.*;
import static org.telegram.messenger.LocaleController.getString;

public final class OnlineNow implements NotificationCenter.NotificationCenterDelegate {
    private static final Set<OnlineNow> visible = Collections.newSetFromMap(new WeakHashMap<>());
    private final int account;
    private DialogsActivity header;
    private People page;
    private boolean overlay,attached;
    private String previous;
    private final Runnable change = this::refresh;
    private final int[] events = {NotificationCenter.contactsDidLoad, NotificationCenter.updateInterfaces,
        NotificationCenter.dialogsNeedReload, NotificationCenter.didUpdateConnectionState};

    public OnlineNow(DialogsActivity screen) {
        header = screen;
        account = screen.getCurrentAccount();
    }

    private OnlineNow(People screen) {
        page = screen;
        account = screen.getCurrentAccount();
    }

    private static SharedPreferences prefs(int a) {
        return ApplicationLoader.applicationContext.getSharedPreferences("hq_online_"+UserConfig.getInstance(a).getClientUserId(),0);
    }
    public static boolean enabled(int a) { return prefs(a).getBoolean("show",false); }
    public static void toggle(int a) {
        prefs(a).edit().putBoolean("show",!enabled(a)).apply();
        for (OnlineNow item : new ArrayList<>(visible)) if (item.account == a) item.refresh();
    }

    public void start() {
        if (!attached) {
            attached = true;
            visible.add(this);
            for (int id : events) NotificationCenter.getInstance(account).addObserver(this,id);
        }
        refresh();
    }
    public void stop() {
        attached = false;
        visible.remove(this);
        for (int id : events) NotificationCenter.getInstance(account).removeObserver(this,id);
        AndroidUtilities.cancelRunOnUIThread(change);
    }

    public void overlay(boolean present) {
        if (overlay != present) previous = null;
        overlay = present;
        if (attached) refresh();
    }

    @Override public void didReceivedNotification(int id,int a,Object... args) {
        if (id == NotificationCenter.updateInterfaces && args.length > 0 && args[0] instanceof Integer mask &&
                (mask & (MessagesController.UPDATE_MASK_STATUS|MessagesController.UPDATE_MASK_NAME|MessagesController.UPDATE_MASK_AVATAR)) == 0) return;
        if (header != null && !enabled(account)) return;
        AndroidUtilities.cancelRunOnUIThread(change);
        AndroidUtilities.runOnUIThread(change,75);
    }

    private void refresh() {
        AndroidUtilities.cancelRunOnUIThread(change);
        if (!attached) return;
        ConnectionsManager network = ConnectionsManager.getInstance(account);
        if (header != null && (!enabled(account) || overlay || network.getConnectionState()!=ConnectionsManager.ConnectionStateConnected)) {
            show(null);
            return;
        }
        long self = UserConfig.getInstance(account).getClientUserId();
        MessagesController controller = MessagesController.getInstance(account);
        Set<Long> candidates = new HashSet<>();
        for (var c : ContactsController.getInstance(account).contacts) candidates.add(c.user_id);
        for (var d : controller.getAllDialogs()) if (DialogObject.isUserDialog(d.id)) candidates.add(d.id);
        int now = network.getCurrentTime(), expiry = Integer.MAX_VALUE;
        List<TLGen_User> people = new ArrayList<>();
        for (long id : candidates) {
            TLGen_User user = controller.getUser(id);
            if (user == null || user.status == null || !OnlinePolicy.visible(id,self,user.status instanceof TLGen_UserStatus_userStatusOnline,
                    user.status.expires,now,user.bot || user.deleted)) continue;
            people.add(user);
            expiry = Math.min(expiry,user.status.expires);
        }
        if (expiry < Integer.MAX_VALUE) AndroidUtilities.runOnUIThread(change,1000L*(expiry-now)+100);
        if (page != null) {
            Collator order = Collator.getInstance();
            people.sort((x,y) -> order.compare(UserObject.getUserName(x),UserObject.getUserName(y)));
            page.people = people;
            if (page.listReady()) page.updateRows();
        } else show(LocaleController.formatString(R.string.HqOnlineCount,people.size()));
    }

    private void show(String text) {
        if (header.getActionBar() == null) return;
        var title = (ActionBarAnimatedSubtitleOverlayContainer)header.getActionBar().getAdditionalSubTitleOverlayContainer();
        if (title == null) return;
        if (Objects.equals(previous,text) && text != null) return;
        if (previous == null && text == null && !overlay && !title.isClickable()) return;
        boolean clear = previous != null;
        previous = text;
        View.OnClickListener tap = text == null ? null : v -> {
            People people = new People();
            people.setCurrentAccount(account);
            header.presentFragment(people);
        };
        bind(title,text,tap,clear);
        if (header.dialogStoriesCell != null) bind(header.dialogStoriesCell.onlineSubtitle(),text,tap,clear);
    }

    private void bind(ActionBarAnimatedSubtitleOverlayContainer view,String text,View.OnClickListener tap,boolean clear) {
        if (view == null) return;
        if (!overlay && (text != null || clear)) view.setText(text,true);
        view.setOnClickListener(tap);
        view.setClickable(tap != null);
    }

    public static final class People extends AyuSettingsPage {
        private List<TLGen_User> people = Collections.emptyList();
        private OnlineNow watch;
        @Override public void onResume() {
            super.onResume();
            if (watch == null) watch = new OnlineNow(this);
            watch.start();
        }
        @Override public void onPause() {
            if (watch != null) watch.stop();
            super.onPause();
        }
        @Override public void onFragmentDestroy() {
            if (watch != null) watch.stop();
            super.onFragmentDestroy();
        }
        boolean listReady() { return listView != null && listView.adapter != null; }
        void updateRows() { listView.adapter.update(true); }
        @Override protected CharSequence getTitle() { return getString(R.string.HqOnlineNow); }
        @Override protected void fillItems(ArrayList<UItem> items,UniversalAdapter adapter) {
            if (people.isEmpty()) items.add(UItem.asShadow(getString(R.string.HqOnlineEmpty)));
            for (TLGen_User user : people) items.add(UItem.asProfileCell(user));
        }
        @Override protected void onClick(UItem item,View view,int position,float x,float y) {
            if (!(item.object instanceof TLGen_User user)) return;
            Bundle args = new Bundle();
            args.putLong("user_id",user.id);
            if (getMessagesController().checkCanOpenChat(args,this)) presentFragment(new ChatActivity(args));
        }
        @Override protected boolean onLongClick(UItem item,View view,int position,float x,float y) { return false; }
    }
}