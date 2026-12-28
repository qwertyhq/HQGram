/*
 * AyuGram message preservation, adapted from AyuGram for Android.
 * Copyright @Radolyn, 2023
 * Licensed under GNU GPL version 3 or later.
 */
package com.radolyn.ayugram.database;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.Index;

@Entity(tableName = "message_snapshots", primaryKeys = {"userId", "dialogId", "messageId", "kind", "version"},
        indices = {@Index({"userId", "dialogId", "kind", "topicId", "messageId"})})
public class MessageSnapshot {
    public long userId;
    public long dialogId;
    public int messageId;
    public int kind;
    @NonNull public String version = "";
    public long topicId;
    public long threadId;
    public int date;
    public int editDate;
    public long savedAt;
    @NonNull public byte[] data = new byte[0];
    public String attachmentPath;
    @NonNull @androidx.room.ColumnInfo(defaultValue = "''") public String searchText = "";
    @androidx.room.ColumnInfo(defaultValue = "0") public long senderId;

    public boolean indexContent() {
        org.telegram.tgnet.SerializedData bytes = new org.telegram.tgnet.SerializedData(data);
        try {
            org.telegram.tgnet.TLRPC.Message m = org.telegram.tgnet.TLRPC.Message.TLdeserialize(bytes, bytes.readInt32(true), true);
            if (m == null) return false;
            senderId = m.from_id != null ? org.telegram.messenger.MessageObject.getPeerId(m.from_id)
                    : m.out ? userId : dialogId;
            searchText = m.message == null ? "" : m.message.toLowerCase(java.util.Locale.ROOT);
            return m.id == messageId;
        } catch (RuntimeException e) {
            return false;
        } finally { bytes.cleanup(); }
    }
}
