package com.radolyn.ayugram.report;

import androidx.collection.LongSparseArray;
import com.radolyn.ayugram.LocalDocument;
import org.telegram.messenger.*;
import org.telegram.tgnet.TLMethod;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.tlgen.*;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.Components.Forum.ForumUtilities;
import org.telegram.ui.Components.JoinGroupAlert;

import java.io.File;
import java.util.function.Consumer;

final class ReportSender {
    private static final String GROUP = "hq_gram_group";
    private static final int TOPIC = 15;
    private final ReportActivity page;
    private final MessagesController messages;
    private int token;
    private boolean cancelled;
    private final Runnable timeout = this::fail;

    ReportSender(ReportActivity page) {
        this.page = page;
        messages = page.getMessagesController();
    }

    void start() {
        TLMethod_contacts_resolveUsername resolve = new TLMethod_contacts_resolveUsername();
        resolve.username = GROUP;
        AndroidUtilities.runOnUIThread(timeout, 20000);
        request(resolve, response -> {
            if (response instanceof TLGen_contacts_ResolvedPeer peer && peer.peer != null) {
                for (TLGen_Chat chat : peer.chats) {
                    if (chat.id != peer.peer.channel_id || !chat.megagroup || !chat.forum || chat.min) continue;
                    messages.putUsers(peer.users, false);
                    messages.putChats(peer.chats, false);
                    if (ChatObject.isNotInChat(chat)) {
                        cancel();
                        page.done();
                        page.showDialog(new JoinGroupAlert(page.getParentActivity(), chat, null, page, page.getResourceProvider()));
                    } else {
                        topic(chat);
                    }
                    return;
                }
            }
            fail();
        });
    }

    private void request(TLMethod<?> query, Consumer<TLObject> result) {
        token = page.getConnectionsManager().sendRequest(query, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            if (cancelled) return;
            token = 0;
            if (error != null || !page.active()) fail();
            else result.accept(response);
        }));
        page.getConnectionsManager().bindRequestToGuid(token, page.getClassGuid());
    }

    private void topic(TLGen_Chat chat) {
        TLMethod_messages_getForumTopicsByID query = new TLMethod_messages_getForumTopicsByID();
        query.peer = MessagesController.getInputPeer(chat);
        query.topics.add(TOPIC);
        request(query, response -> {
            if (response instanceof TLGen_messages_ForumTopics result) {
                for (TLRPC.TL_forumTopic topic : result.topics) {
                    if (topic.id != TOPIC || topic instanceof TLRPC.TL_forumTopicDeleted || topic.closed) continue;
                    messages.putUsers(result.users, false);
                    messages.putChats(result.chats, false);
                    LongSparseArray<TLRPC.Message> map = new LongSparseArray<>();
                    for (TLRPC.Message message : result.messages) map.put(message.id, message);
                    TopicsController topics = messages.getTopicsController();
                    topics.processTopics(chat.id, result.topics, map, false, TopicsController.LOAD_TYPE_LOAD_UNKNOWN, -1);
                    ChatActivity target = ForumUtilities.getChatActivityForTopic(page, chat.id, topics.findTopic(chat.id, TOPIC), 0, null);
                    if (target == null || target.getThreadMessage() == null || target.getThreadMessage().getId() != TOPIC) break;
                    AndroidUtilities.cancelRunOnUIThread(timeout);
                    page.file(false, file -> send(chat.id, target, file));
                    return;
                }
            }
            fail();
        });
    }

    private void send(long id, ChatActivity target, File file) {
        TLGen_Chat chat = messages.getChat(id);
        if (!ChatObject.isInChat(chat) || !ChatObject.canSendDocument(chat) || messages.getSendPaidMessagesStars(-id) > 0) {
            ProblemReports.io.execute(file::delete);
            fail();
            return;
        }
        TLRPC.TL_document document = LocalDocument.of(page.getCurrentAccount(), file, "text/plain");
        TLRPC.TL_documentAttributeFilename name = new TLRPC.TL_documentAttributeFilename();
        name.file_name = ReportStore.NAME;
        document.attributes.add(name);
        MessageObject root = target.getThreadMessage();
        int before = page.getUserConfig().lastSendMessageId;
        try {
            page.getSendMessagesHelper().sendMessage(SendMessagesHelper.SendMessageParams.of(document, null,
                    file.getAbsolutePath(), -id, root, root, page.caption(), null, null, null, true, 0, 0, 0, null, null, false));
        } catch (RuntimeException ignored) {
            fail();
            return;
        }
        if (before == page.getUserConfig().lastSendMessageId) {
            fail();
            return;
        }
        page.done();
        page.presentFragment(target);
    }

    private void fail() {
        cancel();
        page.failed();
    }

    void cancel() {
        cancelled = true;
        AndroidUtilities.cancelRunOnUIThread(timeout);
        if (token != 0) page.getConnectionsManager().cancelRequest(token, true);
    }
}
