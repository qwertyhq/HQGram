/* Adapted from NagramXF's AyuMessageKey. GNU GPL version 3 or later. */
package com.radolyn.ayugram.messages;

/** Identifies a message by account user id, dialog id and message id. */
public final class AyuMessageKey {
    public final long userId;
    public final long dialogId;
    public final int messageId;

    public AyuMessageKey(long dialogId, int messageId) {
        this(0, dialogId, messageId);
    }

    public AyuMessageKey(long userId, long dialogId, int messageId) {
        this.userId = userId;
        this.dialogId = dialogId;
        this.messageId = messageId;
    }

    @Override
    public boolean equals(Object object) {
        return object instanceof AyuMessageKey key && userId == key.userId && dialogId == key.dialogId && messageId == key.messageId;
    }

    @Override
    public int hashCode() {
        return 31 * (31 * Long.hashCode(userId) + Long.hashCode(dialogId)) + messageId;
    }
}
