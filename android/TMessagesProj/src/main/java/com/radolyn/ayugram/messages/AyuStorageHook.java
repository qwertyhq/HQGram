/* AyuGram storage hooks, GNU GPL version 3 or later. */
package com.radolyn.ayugram.messages;

import android.text.TextUtils;
import com.radolyn.ayugram.ghost.AyuExclusions;
import java.util.ArrayList;
import java.util.List;

import org.telegram.SQLite.SQLiteCursor;
import org.telegram.SQLite.SQLiteDatabase;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.NativeByteBuffer;
import org.telegram.tgnet.TLRPC;

public final class AyuStorageHook {
    private AyuStorageHook() {}

    public static void onDialogDeleted(SQLiteDatabase database, int account, long did, AyuDeletion permit) {
        if (did != 0 && AyuDeletion.permitsDialog(account, did, permit)) {
            AyuMessagesController.purge(account, did, null, null);
        } else {
            archiveDeleted(database, account, "uid = " + did);
        }
    }

    public static void onMessagesDeleted(SQLiteDatabase database, int account, long did, List<Integer> event) {
        ArrayList<Integer> local = new ArrayList<>();
        ArrayList<Integer> remote = new ArrayList<>();
        for (int id : event) {
            if (AyuDeletion.isPermitted(account, did, id, event)) local.add(id);
            // Outside secret chats a negative ID is our own unsent copy, for example of a video the server moved to scheduled.
            else if (id > 0 || DialogObject.isEncryptedDialog(did)) remote.add(id);
        }
        if (!local.isEmpty() && did != 0) AyuMessagesController.purge(account, did, local, null);
        if (!local.isEmpty() && did == 0) {
            // Call history can span several private dialogs. Never pass 0 as a purge wildcard.
            SQLiteCursor cursor = null;
            try {
                cursor = database.queryFinalized("SELECT uid, mid FROM messages_v2 WHERE is_channel = 0 AND mid IN(" + TextUtils.join(",", local) + ")");
                java.util.HashMap<Long, ArrayList<Integer>> groups = new java.util.HashMap<>();
                while (cursor.next()) groups.computeIfAbsent(cursor.longValue(0), ignored -> new ArrayList<>()).add(cursor.intValue(1));
                groups.forEach((uid, ids) -> { if (uid != 0) AyuMessagesController.purge(account, uid, ids, null); });
            } catch (Exception e) { FileLog.e(e); }
            finally { if (cursor != null) cursor.dispose(); }
        }
        if (!remote.isEmpty()) archiveDeleted(database, account, "mid IN(" + TextUtils.join(",", remote)
                + ") AND " + (did == 0 ? "is_channel = 0" : "uid = " + did));
    }

    // AyuGram
    public static void saveRevision(SQLiteDatabase database, int currentAccount, TLRPC.Message message) {
        if (message == null || message.edit_date == 0) return;
        SQLiteCursor cursor = null;
        try {
            long dialogId = MessageObject.getDialogId(message);
            if (!AyuExclusions.saveHistory(currentAccount, dialogId)) return;
            cursor = database.queryFinalized("SELECT data FROM messages_v2 WHERE uid = " + dialogId + " AND mid = " + message.id);
            if (cursor.next()) {
                NativeByteBuffer data = cursor.byteBufferValue(0);
                if (data != null) {
                    try {
                        TLRPC.Message old = TLRPC.Message.TLdeserialize(data, data.readInt32(false), false);
                        if (old != null) {
                            old.readAttachPath(data, UserConfig.getInstance(currentAccount).getClientUserId());
                            old.dialog_id = dialogId;
                            if (message.edit_date >= old.edit_date) com.radolyn.ayugram.messages.AyuMessagesController.saveRevisionSync(currentAccount, dialogId, old, message);
                        }
                    } finally { data.reuse(); }
                }
            }
        } catch (Exception e) { FileLog.e(e); }
        finally { if (cursor != null) cursor.dispose(); }
    }

    // AyuGram
    public static void archiveDeleted(SQLiteDatabase database, int currentAccount, String where) {
        SQLiteCursor cursor = null;
        try {
            cursor = database.queryFinalized("SELECT uid, mid, data FROM messages_v2 WHERE " + where);
            while (cursor.next()) {
                if (!AyuExclusions.saveDeleted(currentAccount, cursor.longValue(0))) continue;
                NativeByteBuffer data = cursor.byteBufferValue(2);
                if (data == null) continue;
                try {
                    TLRPC.Message message = TLRPC.Message.TLdeserialize(data, data.readInt32(false), false);
                    if (message == null) continue;
                    message.readAttachPath(data, UserConfig.getInstance(currentAccount).getClientUserId());
                    message.id = cursor.intValue(1);
                    message.dialog_id = cursor.longValue(0);
                    com.radolyn.ayugram.messages.AyuMessagesController.saveDeletedSync(currentAccount, message.dialog_id, message);
                } finally { data.reuse(); }
            }
        } catch (Exception e) { FileLog.e(e); }
        finally { if (cursor != null) cursor.dispose(); }
    }

}
