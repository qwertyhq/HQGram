/* AyuGram indexed archive ownership, GNU GPL version 3 or later. */
package com.radolyn.ayugram.database;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Index;

@Entity(tableName = "media_ownership",
        primaryKeys = {"userId", "fileName", "dialogId", "messageId", "kind", "version"},
        foreignKeys = @ForeignKey(entity = MessageSnapshot.class,
                parentColumns = {"userId", "dialogId", "messageId", "kind", "version"},
                childColumns = {"userId", "dialogId", "messageId", "kind", "version"},
                onDelete = ForeignKey.CASCADE),
        indices = @Index({"userId", "dialogId", "messageId", "kind", "version"}))
public class MediaOwnership {
    public long userId;
    @NonNull public String fileName = "";
    public long dialogId;
    public int messageId;
    public int kind;
    @NonNull public String version = "";

    public static MediaOwnership forSnapshot(MessageSnapshot snapshot, String name) {
        MediaOwnership owner = new MediaOwnership();
        owner.userId = snapshot.userId;
        owner.fileName = name;
        owner.dialogId = snapshot.dialogId;
        owner.messageId = snapshot.messageId;
        owner.kind = snapshot.kind;
        owner.version = snapshot.version;
        return owner;
    }
}
