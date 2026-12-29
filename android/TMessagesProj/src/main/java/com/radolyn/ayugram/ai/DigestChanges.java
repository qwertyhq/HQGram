package com.radolyn.ayugram.ai;

import java.util.*;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.NotificationCenter;
import org.telegram.tgnet.TLRPC;

/** Tracks invalidations even for messages outside the dialog's cached last page. UI thread only. */
final class DigestChanges implements NotificationCenter.NotificationCenterDelegate {
    // Channel ids have separate message number spaces. All ordinary peers share one.
    private final Map<Long,Set<Integer>> excluded=new HashMap<>();
    private NotificationCenter center;

    void listen(int account) {
        center=NotificationCenter.getInstance(account);
        center.addObserver(this,NotificationCenter.messagesDeleted);
        center.addObserver(this,NotificationCenter.replaceMessagesObjects);
    }

    void close() {
        if (center==null) return;
        center.removeObserver(this,NotificationCenter.messagesDeleted);
        center.removeObserver(this,NotificationCenter.replaceMessagesObjects);
        center=null;
        excluded.clear();
    }

    @Override public void didReceivedNotification(int event,int account,Object... args) {
        if (event==NotificationCenter.messagesDeleted && !Boolean.TRUE.equals(args[2])) {
            long channel=((Number)args[1]).longValue();
            for (Object id:(List<?>)args[0]) exclude(channel,(Integer)id);
        } else if (event==NotificationCenter.replaceMessagesObjects) {
            long dialog=((Number)args[0]).longValue();
            for (Object value:(List<?>)args[1]) {
                if (!(value instanceof MessageObject item) || item.scheduled || item.messageOwner==null) continue;
                if (item.deleted || !ChatHistory.valid(account,dialog,item.messageOwner,false))
                    exclude(item.getChannelId(),item.getId());
            }
        }
    }

    void exclude(long channel,int id) {
        excluded.computeIfAbsent(channel,k->new HashSet<>()).add(id);
    }

    boolean removed(long dialog,TLRPC.Message message) {
        return message==null || message.peer_id==null || MessageObject.getPeerId(message.peer_id)!=dialog
            || removed(message.peer_id.channel_id,message.id);
    }

    boolean removed(long channel,int id) {
        return excluded.getOrDefault(channel,Collections.emptySet()).contains(id);
    }
}
