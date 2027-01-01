package com.radolyn.ayugram.filters;

import android.content.SharedPreferences;
import org.telegram.messenger.*;
import org.telegram.tgnet.TLRPC;
import org.telegram.tlgen.*;
import java.util.*;

public final class HiddenPeers {
    public static final int ACTION = 74604;
    public static int generation;
    private static SharedPreferences prefs(int account) {
        return ApplicationLoader.applicationContext.getSharedPreferences("hq_hidden_" + UserConfig.getInstance(account).getClientUserId(), 0);
    }
    public static boolean blocked(int a) { return prefs(a).getBoolean("blocked", false); }
    public static void toggleBlocked(int a) {
        boolean enabled = !blocked(a);
        prefs(a).edit().putBoolean("blocked", enabled).apply();
        if (enabled) MessagesController.getInstance(a).getBlockedPeers(true);
        changed(a);
    }
    public static boolean hidden(int a, long peer) { return prefs(a).contains("peer" + peer); }
    public static int label(int a, long peer) { return hidden(a, peer) ? R.string.HqUnhide : R.string.HqHidePeer; }
    public static void toggle(int a, long peer) {
        if (peer == 0 || peer == UserConfig.getInstance(a).getClientUserId()) return;
        SharedPreferences.Editor e = prefs(a).edit();
        if (hidden(a, peer)) e.remove("peer"+peer); else e.putBoolean("peer"+peer, true);
        e.apply();
        changed(a);
    }
    private static void changed(int a) {
        generation++;
        NotificationCenter.getInstance(a).postNotificationName(NotificationCenter.updateInterfaces, MessagesController.UPDATE_MASK_ALL);
        NotificationCenter.getInstance(a).postNotificationName(NotificationCenter.dialogsNeedReload);
    }
    public static ArrayList<Long> peers(int a) {
        ArrayList<Long> result = new ArrayList<>();
        for (String key : prefs(a).getAll().keySet()) if (key.startsWith("peer")) result.add(Long.parseLong(key.substring(4)));
        Collections.sort(result);
        return result;
    }
    public static String title(int a, long id) {
        MessagesController mc = MessagesController.getInstance(a);
        TLGen_Chat chat = id < 0 ? mc.getChat(-id) : null;
        TLGen_User user = id > 0 ? mc.getUser(id) : null;
        return chat != null ? chat.title : user != null ? UserObject.getUserName(user) : Long.toString(id);
    }
    static boolean applies(long dialog, long peer, long self, boolean outgoing, boolean broadcast) {
        return dialog < 0 && peer != 0 && peer != dialog && peer != self && !outgoing && !broadcast;
    }
    public static boolean hide(int a, MessageObject obj) {
        if (obj == null || obj.messageOwner == null || obj.getDialogId() >= 0 || obj.isOutOwner()) return false;
        long peer = obj.getSenderId();
        TLGen_Chat chat = MessagesController.getInstance(a).getChat(-obj.getDialogId());
        if (!applies(obj.getDialogId(), peer, UserConfig.getInstance(a).getClientUserId(), obj.isOutOwner(),
                ChatObject.isChannel(chat) && !chat.megagroup || obj.localChannel && !obj.localSupergroup)) return false;
        return hidden(a, peer) || blocked(a) && MessagesController.getInstance(a).blockePeers.indexOfKey(peer) >= 0;
    }
    public static boolean reply(int a, MessageObject obj) {
        if (obj.getDialogId() >= 0) return false;
        if (hide(a, obj.replyMessageObject)) return true;
        TLRPC.MessageReplyHeader header = obj.messageOwner.reply_to;
        if (header == null || header.reply_from == null || header.reply_from.from_id == null) return false;
        long peer = MessageObject.getPeerId(header.reply_from.from_id);
        return hidden(a, peer) || blocked(a) && MessagesController.getInstance(a).blockePeers.indexOfKey(peer) >= 0;
    }
}
