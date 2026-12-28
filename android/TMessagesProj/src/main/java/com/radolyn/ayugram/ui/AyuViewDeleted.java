/* AyuGram deleted messages viewer, GNU GPL version 3 or later. */
package com.radolyn.ayugram.ui;

import com.radolyn.ayugram.messages.AyuMessagesController;

import org.telegram.messenger.MessageObject;
import org.telegram.messenger.R;

import java.util.ArrayList;
import java.util.function.Consumer;

public class AyuViewDeleted extends AyuMessageArchive {
    private final long dialogId;
    private final long topicId;

    public AyuViewDeleted(int account, long dialogId, long topicId) {
        super(account, R.string.AyuDeletedMessages, R.string.AyuDeletedEmpty);
        this.dialogId = dialogId;
        this.topicId = topicId;
    }

    @Override
    protected boolean supportsRemoval() { return true; }

    @Override
    protected long archiveDialogId() { return dialogId; }

    @Override
    protected int pageSize() { return 80; }

    @Override
    protected void loadMessages(int offset, int limit, Consumer<ArrayList<MessageObject>> callback) {
        AyuMessagesController.loadDeleted(currentAccount, dialogId, topicId, offset, limit, result -> {
            for (MessageObject message : result) {
                message.realDate = message.messageOwner.date;
            }
            callback.accept(result);
        });
    }
}
