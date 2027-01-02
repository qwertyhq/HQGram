package com.radolyn.ayugram.lock;

import android.os.SystemClock;
import android.util.AtomicFile;
import org.telegram.messenger.*;
import org.telegram.tlgen.TLGen_Chat;
import java.io.*;
import java.util.*;

public final class ChatLocks {
    private static final Map<Long,LockPolicy> users = new HashMap<>();
    private static final String PREFIX = "hq_chat_locks_";
    private static volatile int generation;

    static long user(int account) { return UserConfig.getInstance(account).getClientUserId(); }

    private static File file(long owner) {
        return new File(ApplicationLoader.applicationContext.getNoBackupFilesDir(),PREFIX + owner);
    }

    private static LockPolicy state(long owner) {
        LockPolicy p = users.get(owner);
        if (p != null) return p;
        p = new LockPolicy();
        if (owner <= 0) { p.unreadable = true; return p; }
        try {
            File f = file(owner);
            if (f.exists() || new File(f + ".bak").exists()) {
                try (DataInputStream in = new DataInputStream(new AtomicFile(f).openRead())) {
                    if (in.readLong() != owner) throw new IOException();
                    int mode = in.readInt();
                    int n = in.readInt();
                    if (mode < 0 || mode > 2 || n < 0 || n > 1000000) throw new IOException();
                    p.mode = mode;
                    for (int i = 0; i < n; i++) {
                        long id = in.readLong();
                        if (id == 0 || !p.protectedIds.add(id)) throw new IOException();
                    }
                    if (in.readInt() != 0x484c3031 || in.read() != -1) throw new IOException();
                }
            }
        } catch (Exception failure) { p.unreadable = true; }
        users.put(owner,p);
        return p;
    }

    private static boolean save(long owner, LockPolicy p) {
        if (owner <= 0 || p.unreadable) return false;
        AtomicFile target = new AtomicFile(file(owner));
        FileOutputStream stream = null;
        try {
            stream = target.startWrite();
            DataOutputStream out = new DataOutputStream(stream);
            out.writeLong(owner);
            out.writeInt(p.mode);
            out.writeInt(p.protectedIds.size());
            for (long id : p.protectedIds) out.writeLong(id);
            out.writeInt(0x484c3031);
            out.flush();
            target.finishWrite(stream);
            return true;
        } catch (Exception error) {
            FileLog.e(error);
            target.failWrite(stream);
            return false;
        }
    }

    /** Without an app passcode there is nothing to open a chat with, so nothing is closed. */
    private static boolean enabled() { return !SharedConfig.passcodeHash.isEmpty(); }

    public static synchronized boolean closed(int account, long id) {
        if (id == 0 || DialogObject.isFolderDialogId(id) || !enabled()) return false;
        if (!UserConfig.isValidAccount(account)) return true;
        LockPolicy p = state(user(account));
        return p.closed(id,SystemClock.elapsedRealtime()) || SharedConfig.appLocked && p.protectedIds.contains(id);
    }

    public static boolean hidden(MessageObject msg) {
        return msg != null && msg.messageOwner != null && closed(msg.currentAccount,msg.getDialogId());
    }

    public static synchronized boolean configured(int a, long id) {
        if (id == 0 || DialogObject.isFolderDialogId(id) || !enabled()) return false;
        LockPolicy p = state(user(a));
        return p.unreadable || p.protectedIds.contains(id);
    }

    public static synchronized boolean hasLockedChannels(int a) {
        if (!enabled()) return false;
        LockPolicy p = state(user(a));
        return p.unreadable || !p.protectedIds.isEmpty();
    }

    /** Notifications, widgets and News stay silent about a protected chat even while it is open. */
    public static boolean quiet(MessageObject msg) {
        return msg != null && msg.messageOwner != null && configured(msg.currentAccount,msg.getDialogId());
    }

    /** The message quotes another chat, and that chat is closed. */
    public static boolean foreignReply(int account, MessageObject msg) {
        if (msg == null || msg.messageOwner == null) return false;
        long own = msg.getDialogId();
        MessageObject reply = msg.replyMessageObject;
        if (reply != null && reply.messageOwner != null && reply.getDialogId() != own && hidden(reply)) return true;
        long source = MessageObject.getReplyToDialogId(msg.messageOwner);
        return source != 0 && source != own && closed(account,source);
    }

    /** Grows with every change of the list of protected chats. */
    public static int generation() { return generation; }

    public static synchronized Set<Long> ids(int a) { return new HashSet<>(state(user(a)).protectedIds); }

    public static synchronized boolean unavailable(int a) { return state(user(a)).unreadable; }

    static synchronized int mode(int a) { return state(user(a)).mode; }

    static synchronized void mode(int a, int mode) {
        long owner = user(a);
        LockPolicy p = state(owner);
        p.recover();
        p.mode = mode;
        p.background();
        save(owner,p);
        refresh(a,true);
    }

    public static synchronized void migrate(int a, long from, long to) {
        long owner = user(a);
        LockPolicy p = state(owner);
        if (p.migrate(from,to)) { save(owner,p); refresh(a,true); }
    }

    /** Locked ids of the basic groups that became this supergroup. Waits for the database, so never under this class's lock. */
    static List<Long> former(int a, long id) {
        List<Long> result = new ArrayList<>();
        if (!DialogObject.isChatDialog(id)) return result;
        for (long old : ids(a)) {
            if (old == id || !DialogObject.isChatDialog(old)) continue;
            TLGen_Chat chat = MessagesController.getInstance(a).getChat(-old);
            if (chat == null) chat = MessagesStorage.getInstance(a).getChatSync(-old);
            if (chat != null && chat.migrated_to != null && -chat.migrated_to.channel_id == id) result.add(old);
        }
        return result;
    }

    static boolean change(int a, long id, boolean lock) {
        return change(a,id,lock,lock ? Collections.emptyList() : former(a,id));
    }

    private static synchronized boolean change(int a, long id, boolean lock, List<Long> former) {
        long owner = user(a);
        LockPolicy p = state(owner);
        p.recover();
        if (lock) p.lock(id); else p.remove(id,former);
        boolean saved = save(owner,p);
        refresh(a,true);
        return saved;
    }

    static synchronized boolean open(int a, long id) {
        LockPolicy p = state(user(a));
        if (SharedConfig.appLocked) return false;
        boolean changed = p.closed(id,SystemClock.elapsedRealtime());
        p.open(id);
        if (changed) refresh(a,false);
        return true;
    }

    public static synchronized void leave(int a, long id) {
        LockPolicy p = state(user(a));
        if (!p.unreadable && !p.protectedIds.contains(id)) return;
        p.leave(id,SystemClock.elapsedRealtime());
        if (p.mode == LockPolicy.FIVE_MINUTES) refreshLater(a);
        else if (p.mode == LockPolicy.EXIT) refresh(a,false);
    }

    /** @param strict the app itself is locked, so no grace period survives */
    static synchronized void background(boolean strict) {
        long now = SystemClock.elapsedRealtime();
        for (LockPolicy p : users.values()) {
            if (strict) p.background(); else p.minimise(now);
        }
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            LockPolicy p = users.get(user(a));
            if (p == null || p.protectedIds.isEmpty() && !p.unreadable) continue;
            if (!strict && p.mode == LockPolicy.FIVE_MINUTES) refreshLater(a);
            else refresh(a,false);
        }
    }

    private static void refreshLater(int a) {
        AndroidUtilities.runOnUIThread(() -> refresh(a,false),LockPolicy.GRACE + 50);
    }

    public static synchronized boolean any() {
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            long owner = user(a);
            if (owner > 0 && (state(owner).unreadable || !state(owner).protectedIds.isEmpty())) return true;
        }
        return false;
    }

    public static synchronized void passcodeChanged() {
        for (LockPolicy p : users.values()) p.passcodeChanged(true);
    }

    public static synchronized void disablePasscode() {
        File[] files = ApplicationLoader.applicationContext.getNoBackupFilesDir().listFiles((dir,name) -> name.startsWith(PREFIX));
        if (files != null) for (File f : files) new AtomicFile(f).delete();
        for (LockPolicy p : users.values()) p.passcodeChanged(false);
        for (int i = 0; i < UserConfig.MAX_ACCOUNT_COUNT; i++) if (user(i) > 0) refresh(i,true);
    }

    /** @param listChanged protected chats were added or removed, so notifications and widgets are drawn again */
    private static void refresh(int a, boolean listChanged) {
        if (listChanged) generation++;
        AndroidUtilities.runOnUIThread(() -> {
            NotificationCenter.getInstance(a).postNotificationName(NotificationCenter.dialogsNeedReload);
            NotificationCenter.getInstance(a).postNotificationName(NotificationCenter.updateInterfaces, MessagesController.UPDATE_MASK_ALL);
            MediaController media = MediaController.getInstance();
            if (hidden(media.getPlayingMessageObject())) media.cleanupPlayer(true,true);
            if (org.telegram.ui.PhotoViewer.hasInstance()) {
                org.telegram.ui.PhotoViewer viewer = org.telegram.ui.PhotoViewer.getInstance();
                if (hidden(viewer.getCurrentMessageObject())) viewer.closePhoto(false,false);
            }
            org.telegram.ui.PhotoViewer pip = org.telegram.ui.PhotoViewer.getPipInstance();
            if (pip != null && hidden(pip.getCurrentMessageObject())) pip.closePhoto(false,false);
            if (!listChanged) return;
            android.content.Context context = ApplicationLoader.applicationContext;
            android.appwidget.AppWidgetManager widgets = android.appwidget.AppWidgetManager.getInstance(context);
            if (widgets != null) for (Class<?> provider : new Class<?>[]{ChatsWidgetProvider.class,FeedWidgetProvider.class,ContactsWidgetProvider.class}) {
                int[] ids = widgets.getAppWidgetIds(new android.content.ComponentName(context,provider));
                if (ids.length != 0) widgets.notifyAppWidgetViewDataChanged(ids,org.telegram.messenger.R.id.list_view);
            }
            NotificationsController controller = NotificationsController.getInstance(a);
            controller.refreshLockedChannelNames();
            controller.hideNotifications();
            controller.showNotifications();
        });
    }
}
