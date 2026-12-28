/* AyuGram edit history viewer, GNU GPL version 3 or later. */
package com.radolyn.ayugram.ui;

import com.radolyn.ayugram.messages.AyuMessagesController;

import org.telegram.messenger.MessageObject;
import org.telegram.messenger.R;

import java.util.ArrayList;
import java.util.function.Consumer;

public class AyuMessageHistory extends AyuMessageArchive {
    @Override public long lockDialogId() { return message.getDialogId(); }
    private final MessageObject message;

    public AyuMessageHistory(MessageObject message) {
        super(message.currentAccount, R.string.AyuHistory, R.string.AyuHistoryEmpty);
        this.message = message;
    }

    @Override
    protected void loadMessages(int offset, int limit, Consumer<ArrayList<MessageObject>> callback) {
        AyuMessagesController.loadRevisions(currentAccount, message.getDialogId(), message.getId(), result -> {
            for (MessageObject version : result) {
                version.realDate = version.messageOwner.edit_date != 0 ? version.messageOwner.edit_date : version.messageOwner.date;
            }
            java.util.Collections.reverse(result);
            callback.accept(result);
        });
    }
}
