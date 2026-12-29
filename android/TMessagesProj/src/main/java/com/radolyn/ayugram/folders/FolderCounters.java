/*

 This is the source code of exteraGram for Android.

 We do not and cannot prevent the use of our code,
 but be respectful and credit the original author.

 Copyright @exteraGram, 2022-2026

 Licensed under the GNU GPL v. 3 or later, with the additional terms
 in ADDITIONAL_TERMS.md at the root of the repository.

 Изменено для HQGram.

*/
package com.radolyn.ayugram.folders;

import androidx.collection.LongSparseArray;
import com.radolyn.ayugram.lock.ChatLocks;
import org.telegram.SQLite.SQLiteCursor;
import org.telegram.messenger.*;
import org.telegram.messenger.support.LongSparseIntArray;
import org.telegram.tgnet.TLRPC;
import java.util.*;

/** Recounts the full native unread snapshot, including dialogs not loaded into the visible list. */
public final class FolderCounters {
    private static final Map<Integer,Snapshot> snapshots=new java.util.concurrent.ConcurrentHashMap<>();
    private static final Set<Integer> scheduled=java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final class Snapshot {
        final long owner;
        final boolean soundOnly;
        final int main;
        final Map<Integer,Integer> filters;
        Snapshot(long owner,boolean soundOnly,int main,Map<Integer,Integer> filters) {
            this.owner=owner;this.soundOnly=soundOnly;this.main=main;this.filters=filters;
        }
    }
    private FolderCounters() {}
    public static boolean isUnmutedOnly(int account) { return FolderRoles.preferences(account).getBoolean("unmuted_only",false); }
    public static void setUnmutedOnly(int account,boolean value) {
        if (isUnmutedOnly(account)==value) return;
        FolderRoles.preferences(account).edit().putBoolean("unmuted_only",value).apply();
        scheduleRecount(account);
    }
    private static Snapshot snapshot(int account) {
        Snapshot value=snapshots.get(account);
        return value!=null && value.owner==UserConfig.getInstance(account).getClientUserId()?value:null;
    }
    public static int getMainUnreadCount(int account) {
        if (!isUnmutedOnly(account)) return MessagesStorage.getInstance(account).getMainUnreadCount();
        Snapshot value=snapshot(account);
        return value!=null && value.soundOnly?value.main:0;
    }
    public static int getUnreadCount(int account,MessagesController.DialogFilter filter) {
        if (!isUnmutedOnly(account) && FolderRoles.getMode(account,filter.id)==FolderPolicy.NONE) return filter.unreadCount;
        Snapshot value=snapshot(account);
        return value==null || value.soundOnly!=isUnmutedOnly(account)?0:value.filters.getOrDefault(filter.id,0);
    }
    public static void clear(int account) { snapshots.remove(account); }
    public static void scheduleRecount(int account) {
        if ((!isUnmutedOnly(account) && !FolderRoles.hasAny(account)) || !scheduled.add(account)) return;
        MessagesStorage storage=MessagesStorage.getInstance(account);
        storage.getStorageQueue().postRunnable(()->{
            AndroidUtilities.runOnUIThread(()->scheduled.remove(account));
            storage.resetAllUnreadCounters(false);
        },500);
    }
    public static void update(int account,List<MessagesController.DialogFilter> filters,
            LongSparseArray<TLRPC.User> users,LongSparseArray<TLRPC.User> encryptedUsers,
            LongSparseIntArray encryptedCounts,LongSparseArray<TLRPC.Chat> chats,
            LongSparseArray<Boolean> muted,LongSparseArray<Boolean> archived,LongSparseArray<Integer> mentions) {
        boolean soundOnly=isUnmutedOnly(account);
        if (!soundOnly && !FolderRoles.hasAny(account)) return;
        long owner=UserConfig.getInstance(account).getClientUserId();
        if (owner<=0) return;
        MessagesController mc=MessagesController.getInstance(account);
        Map<Long,Boolean> forumMutes=soundOnly?forumMutes(account):Collections.emptyMap();
        List<FolderPolicy.Row> rows=new ArrayList<>();
        for (int i=0;i<users.size();i++) {
            TLRPC.User u=users.valueAt(i);
            if (u==null || ChatLocks.configured(account,u.id) || mc.isNewsOnlyDialog(u.id)) continue;
            int type=u.bot?16:u.self || u.contact?1:2;
            if (ChatObject.isUserCollapsedInCommunity(account,u)) type=31;
            rows.add(new FolderPolicy.Row(u.id,type,1,archived.containsKey(u.id),forumMutes.getOrDefault(u.id,muted.containsKey(u.id)),false));
        }
        // Secret conversations retain native handling in the ordinary count. Local custom rules never reveal them.
        for (int i=0;i<chats.size();i++) {
            TLRPC.Chat stored=chats.valueAt(i);
            if (stored==null || ChatObject.isCommunity(stored) || stored.migrated_to!=null || ChatObject.isNotInChat(stored)) continue;
            long id=-stored.id;
            if (ChatLocks.configured(account,id) || mc.isNewsOnlyDialog(id)) continue;
            TLRPC.Chat current=mc.getChat(stored.id);
            TLRPC.Chat chat=current==null?stored:current;
            int type=ChatObject.isChannel(chat) && !chat.megagroup?8:4;
            if (ChatObject.isChatCollapsedInCommunity(account,chat)) type=31;
            boolean silent=forumMutes.getOrDefault(id,muted.containsKey(id));
            // Mentions make native exclude-muted folders visible, but do not turn sound back on.
            boolean counterMuted=soundOnly?silent:silent && !mentions.containsKey(id);
            rows.add(new FolderPolicy.Row(id,type,1,archived.containsKey(id),counterMuted,ChatObject.hasAdminRights(chat)));
        }
        Map<Integer,Integer> counts=new HashMap<>();
        for (MessagesController.DialogFilter filter:filters) {
            boolean role=FolderRoles.getMode(account,filter.id)==FolderPolicy.ADMIN;
            if (soundOnly || role) counts.put(filter.id,FolderPolicy.count(rows,filter.flags,new HashSet<>(filter.alwaysShow),new HashSet<>(filter.neverShow),role,soundOnly));
        }
        int main=soundOnly?FolderPolicy.count(rows,31|128,Collections.emptySet(),Collections.emptySet(),false,true):0;
        Snapshot value=new Snapshot(owner,soundOnly,main,counts);
        AndroidUtilities.runOnUIThread(()->{
            if (owner==UserConfig.getInstance(account).getClientUserId()) snapshots.put(account,value);
        });
    }
    private static Map<Long,Boolean> forumMutes(int account) {
        Map<Long,Boolean> result=new HashMap<>();
        SQLiteCursor cursor=null;
        try {
            MessagesController mc=MessagesController.getInstance(account);
            cursor=MessagesStorage.getInstance(account).getDatabase().queryFinalized("SELECT did, topic_id FROM topics WHERE unread_count > 0 OR unread_mentions > 0");
            while (cursor.next()) {
                long id=cursor.longValue(0);
                if (Boolean.FALSE.equals(result.get(id))) continue;
                boolean silent=mc.isDialogMuted(id,cursor.longValue(1));
                result.put(id,silent);
            }
        } catch (Exception ignored) {
            // The native chat mute remains the fallback if this optional topic query cannot be read.
        } finally { if (cursor!=null) cursor.dispose(); }
        return result;
    }
}
