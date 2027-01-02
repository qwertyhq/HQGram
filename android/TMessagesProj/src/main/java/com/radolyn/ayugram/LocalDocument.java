package com.radolyn.ayugram;

import org.telegram.messenger.*;
import org.telegram.tgnet.*;
import org.telegram.ui.ChatActivity;
import java.io.File;

/** A document made by HQGram and sent exactly as the chat's own attachments are. */
public final class LocalDocument {
    private LocalDocument() {}

    public static TLRPC.TL_document of(int account,File file,String mime) {
        TLRPC.TL_document doc = new TLRPC.TL_document();
        doc.file_reference = new byte[0];
        doc.dc_id = Integer.MIN_VALUE;
        doc.id = SharedConfig.getLastLocalId();
        doc.user_id = UserConfig.getInstance(account).getClientUserId();
        doc.mime_type = mime;
        doc.date = ConnectionsManager.getInstance(account).getCurrentTime();
        doc.size = file.length();
        return doc;
    }

    public static void send(ChatActivity chat,TLRPC.TL_document doc,File file,long stars) {
        var params = SendMessagesHelper.SendMessageParams.of(doc,null,file.getAbsolutePath(),chat.getDialogId(),
            chat.getReplyMessage(),chat.getThreadMessage(),null,null,null,null,true,0,0,0,null,null,false);
        params.replyQuote = chat.getReplyingQuote();
        params.sendMessageChatArguments = chat.getMessageChatSendParams();
        params.monoForumPeer = chat.getSendMonoForumPeerId();
        params.suggestionParams = chat.getSendMessageSuggestionParams();
        params.payStars = stars;
        SendMessagesHelper.getInstance(chat.getCurrentAccount()).sendMessage(params.confirmed()); // asked before the file was made
        sent(chat);
    }

    /** The reply has been used: the next message must not answer the same one again. */
    public static void sent(ChatActivity chat) {
        if (chat.getReplyMessage() == null) return;
        chat.hideFieldPanel(false);
        if (chat.isPaused()) chat.saveDraft(); // otherwise the chat brings the reply back with its draft
    }
}
