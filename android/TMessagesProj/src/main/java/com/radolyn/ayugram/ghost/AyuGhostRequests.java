/*
 * Request interception adapted from AyuGram in NagramXF, GPL-3.0.
 * See NOTICE for source information.
 */
package com.radolyn.ayugram.ghost;

import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.Vector;
import org.telegram.tgnet.tl.TL_account;
import org.telegram.tgnet.tl.TL_feed;
import org.telegram.tgnet.tl.TL_forum;
import org.telegram.tgnet.tl.TL_phone;
import org.telegram.tgnet.tl.TL_stories;

import org.telegram.messenger.DialogObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.WeakHashMap;
import java.util.function.LongPredicate;

public final class AyuGhostRequests {
    private AyuGhostRequests() {}

    // readMessageContents has no wire peer. Bind each ID at creation, before dispatch.
    private static final WeakHashMap<TLRPC.TL_messages_readMessageContents, HashMap<Integer, Long>> contents = new WeakHashMap<>();

    public static synchronized void bindContents(TLRPC.TL_messages_readMessageContents request, int id, long dialog) {
        contents.computeIfAbsent(request, ignored -> new HashMap<>()).put(id, dialog);
    }

    static boolean blockRead(TLObject request, LongPredicate hidden) {
        if (request instanceof TLRPC.TL_messages_readMessageContents) {
            TLRPC.TL_messages_readMessageContents read = (TLRPC.TL_messages_readMessageContents) request;
            HashMap<Integer, Long> peers;
            synchronized (AyuGhostRequests.class) { peers = contents.get(read); }
            ArrayList<Integer> allowed = new ArrayList<>();
            for (int id : read.id) {
                if (!hidden.test(peers == null ? 0 : peers.getOrDefault(id, 0L))) allowed.add(id);
            }
            read.id = allowed;
            return allowed.isEmpty();
        }
        if (request instanceof TLRPC.TL_messages_reportFeedEvents) {
            TLRPC.TL_messages_reportFeedEvents batch = (TLRPC.TL_messages_reportFeedEvents) request;
            batch.events = new ArrayList<>(batch.events);
            batch.events.removeIf(event -> hidden.test(DialogObject.getPeerDialogId(event.peer)));
            return batch.events.isEmpty();
        }
        return hidden.test(dialog(request));
    }

    static long dialog(TLObject request) {
        TLRPC.InputPeer peer = null;
        TLRPC.InputChannel channel = null;
        TLRPC.TL_inputEncryptedChat secret = null;
        if (request instanceof TLRPC.TL_messages_readHistory) peer = ((TLRPC.TL_messages_readHistory) request).peer;
        else if (request instanceof TLRPC.TL_messages_readDiscussion) peer = ((TLRPC.TL_messages_readDiscussion) request).peer;
        else if (request instanceof TLRPC.TL_messages_readSavedHistory) {
            TLRPC.TL_messages_readSavedHistory read = (TLRPC.TL_messages_readSavedHistory) request;
            peer = read.parent_peer != null ? read.parent_peer : read.peer;
        } else if (request instanceof TLRPC.TL_messages_readMentions) peer = ((TLRPC.TL_messages_readMentions) request).peer;
        else if (request instanceof TLRPC.TL_messages_readReactions) peer = ((TLRPC.TL_messages_readReactions) request).peer;
        else if (request instanceof TLRPC.TL_messages_readPollVotes) peer = ((TLRPC.TL_messages_readPollVotes) request).peer;
        else if (request instanceof TLRPC.TL_messages_reportReadMetrics) peer = ((TLRPC.TL_messages_reportReadMetrics) request).peer;
        else if (request instanceof TLRPC.TL_messages_getMessagesViews) peer = ((TLRPC.TL_messages_getMessagesViews) request).peer;
        else if (request instanceof TLRPC.TL_messages_setTyping) peer = ((TLRPC.TL_messages_setTyping) request).peer;
        else if (request instanceof TLRPC.TL_messages_markDialogUnread) {
            TLRPC.TL_messages_markDialogUnread read = (TLRPC.TL_messages_markDialogUnread) request;
            if (read.parentPeer != null) peer = read.parentPeer;
            else if (read.peer instanceof TLRPC.TL_inputDialogPeer) peer = ((TLRPC.TL_inputDialogPeer) read.peer).peer;
        } else if (request instanceof TLRPC.TL_channels_readHistory) channel = ((TLRPC.TL_channels_readHistory) request).channel;
        else if (request instanceof TLRPC.TL_channels_readMessageContents) channel = ((TLRPC.TL_channels_readMessageContents) request).channel;
        else if (request instanceof TLRPC.TL_messages_readEncryptedHistory) secret = ((TLRPC.TL_messages_readEncryptedHistory) request).peer;
        else if (request instanceof TLRPC.TL_messages_setEncryptedTyping) secret = ((TLRPC.TL_messages_setEncryptedTyping) request).peer;
        if (secret != null && secret.chat_id != 0) return DialogObject.makeEncryptedDialogId(secret.chat_id);
        return channel != null ? -channel.channel_id : DialogObject.getPeerDialogId(peer);
    }

    static TLObject history(TLRPC.InputPeer peer, int maxId) {
        if (peer instanceof TLRPC.TL_inputPeerChannel || peer instanceof TLRPC.TL_inputPeerChannelFromMessage) {
            TLRPC.TL_channels_readHistory read = new TLRPC.TL_channels_readHistory();
            if (peer instanceof TLRPC.TL_inputPeerChannelFromMessage) {
                TLRPC.TL_inputChannelFromMessage via = new TLRPC.TL_inputChannelFromMessage();
                via.peer = peer.peer;
                via.msg_id = peer.msg_id;
                read.channel = via;
            } else {
                read.channel = new TLRPC.TL_inputChannel();
                read.channel.access_hash = peer.access_hash;
            }
            read.channel.channel_id = peer.channel_id;
            read.max_id = maxId;
            return read;
        } else {
            TLRPC.TL_messages_readHistory read = new TLRPC.TL_messages_readHistory();
            read.peer = peer;
            read.max_id = maxId;
            return read;
        }
    }

    static void refreshSchedule(TLObject request, int date) {
        if (request instanceof TLRPC.TL_messages_sendMessage) {
            ((TLRPC.TL_messages_sendMessage) request).schedule_date = date;
        } else if (request instanceof TLRPC.TL_messages_sendMedia) {
            ((TLRPC.TL_messages_sendMedia) request).schedule_date = date;
        } else if (request instanceof TLRPC.TL_messages_sendMultiMedia) {
            ((TLRPC.TL_messages_sendMultiMedia) request).schedule_date = date;
        } else if (request instanceof TLRPC.TL_messages_sendInlineBotResult) {
            ((TLRPC.TL_messages_sendInlineBotResult) request).schedule_date = date;
        } else if (request instanceof TLRPC.TL_messages_forwardMessages) {
            ((TLRPC.TL_messages_forwardMessages) request).schedule_date = date;
        }
    }

    static AyuGhostPolicy.Kind kind(TLObject request) {
        if (request instanceof TLRPC.TL_messages_getMessagesViews) {
            return AyuGhostPolicy.Kind.VIEWS;
        }
        if (request instanceof TLRPC.TL_messages_readHistory
                || request instanceof TLRPC.TL_channels_readHistory
                || request instanceof TLRPC.TL_messages_readEncryptedHistory
                || request instanceof TLRPC.TL_messages_readDiscussion
                || request instanceof TLRPC.TL_messages_readSavedHistory
                || request instanceof TLRPC.TL_messages_readMessageContents
                || request instanceof TLRPC.TL_channels_readMessageContents
                || request instanceof TLRPC.TL_messages_readMentions
                || request instanceof TLRPC.TL_messages_readReactions
                || request instanceof TLRPC.TL_messages_readPollVotes
                || request instanceof TLRPC.TL_messages_reportReadMetrics
                || request instanceof TLRPC.TL_messages_reportFeedEvents
                || request instanceof TL_feed.TL_feed_readFeed
                || request instanceof TLRPC.TL_messages_markDialogUnread
                && !((TLRPC.TL_messages_markDialogUnread) request).unread) {
            return AyuGhostPolicy.Kind.READ;
        }
        if (request instanceof TL_stories.TL_stories_readStories
                || request instanceof TL_stories.TL_stories_incrementStoryViews) {
            return AyuGhostPolicy.Kind.STORY;
        }
        if (request instanceof TLRPC.TL_messages_setTyping
                || request instanceof TLRPC.TL_messages_setEncryptedTyping) {
            return AyuGhostPolicy.Kind.TYPING;
        }
        if (request instanceof TL_account.updateStatus) {
            return AyuGhostPolicy.Kind.ONLINE;
        }
        return AyuGhostPolicy.Kind.OTHER;
    }

    /** Explicit actions that can make the server publish presence, even without updateStatus. */
    static boolean isOnlineAction(TLObject request) {
        return request instanceof TLRPC.TL_messages_sendMessage
                || request instanceof TLRPC.TL_messages_sendMedia
                || request instanceof TLRPC.TL_messages_sendMultiMedia
                || request instanceof TLRPC.TL_messages_forwardMessage
                || request instanceof TLRPC.TL_messages_forwardMessages
                || request instanceof TLRPC.TL_messages_sendInlineBotResult
                || request instanceof TLRPC.TL_messages_sendEncrypted
                || request instanceof TLRPC.TL_messages_sendEncryptedFile
                || request instanceof TLRPC.TL_messages_sendEncryptedMultiMedia
                || request instanceof TLRPC.TL_messages_sendEncryptedService
                || request instanceof TLRPC.TL_messages_editMessage
                || request instanceof TLRPC.TL_messages_editInlineBotMessage
                || request instanceof TLRPC.TL_messages_sendScheduledMessages
                || request instanceof TLRPC.TL_messages_sendQuickReplyMessages
                || request instanceof TLRPC.TL_messages_readHistory
                || request instanceof TLRPC.TL_channels_readHistory
                || request instanceof TLRPC.TL_messages_readEncryptedHistory
                || request instanceof TLRPC.TL_messages_readDiscussion
                || request instanceof TLRPC.TL_messages_readSavedHistory
                || request instanceof TLRPC.TL_messages_readMessageContents
                || request instanceof TLRPC.TL_channels_readMessageContents
                || request instanceof TLRPC.TL_messages_readMentions
                || request instanceof TLRPC.TL_messages_readReactions
                || request instanceof TLRPC.TL_messages_readPollVotes
                || request instanceof TLRPC.TL_messages_deleteMessages
                || request instanceof TLRPC.TL_channels_deleteMessages
                || request instanceof TLRPC.TL_messages_deleteHistory
                || request instanceof TLRPC.TL_messages_deleteSavedHistory
                || request instanceof TLRPC.TL_channels_deleteHistory
                || request instanceof TLRPC.TL_messages_sendReaction
                || request instanceof TLRPC.TL_messages_sendPaidReaction
                || request instanceof TLRPC.TL_messages_sendVote
                || request instanceof TLRPC.TL_messages_sendScreenshotNotification
                || request instanceof TLRPC.TL_messages_getBotCallbackAnswer
                || request instanceof TLRPC.TL_messages_startBot
                || request instanceof TLRPC.TL_messages_sendWebViewResultMessage
                || request instanceof TLRPC.TL_messages_sendBotRequestedPeer
                || request instanceof TLRPC.TL_messages_updatePinnedMessage
                || request instanceof TLRPC.TL_messages_createChat
                || request instanceof TLRPC.TL_channels_createChannel
                || request instanceof TLRPC.TL_channels_joinChannel
                || request instanceof TLRPC.TL_channels_leaveChannel
                || request instanceof TLRPC.TL_messages_importChatInvite
                || request instanceof TL_forum.TL_messages_createForumTopic
                || request instanceof TL_forum.TL_messages_editForumTopic
                || request instanceof TL_forum.TL_messages_deleteTopicHistory
                || request instanceof TL_phone.requestCall
                || request instanceof TL_phone.acceptCall
                || request instanceof TL_phone.confirmCall
                || request instanceof TL_stories.TL_stories_readStories
                || request instanceof TL_stories.TL_stories_sendStory
                || request instanceof TL_stories.TL_stories_editStory
                || request instanceof TL_stories.TL_stories_deleteStories
                || request instanceof TL_stories.TL_stories_sendReaction
                || request instanceof TL_feed.TL_feed_likePost
                || request instanceof TL_feed.TL_feed_dislikePost;
    }

    static TLObject localResponse(TLObject request) {
        if (request instanceof TLRPC.TL_messages_readHistory
                || request instanceof TLRPC.TL_messages_readMessageContents) {
            TLRPC.TL_messages_affectedMessages result = new TLRPC.TL_messages_affectedMessages();
            result.pts = -1;
            return result;
        }
        if (request instanceof TLRPC.TL_messages_readMentions
                || request instanceof TLRPC.TL_messages_readReactions
                || request instanceof TLRPC.TL_messages_readPollVotes) {
            TLRPC.TL_messages_affectedHistory result = new TLRPC.TL_messages_affectedHistory();
            result.pts = -1;
            return result;
        }
        if (request instanceof TL_stories.TL_stories_readStories) {
            return new Vector<>(Vector.Int::TLDeserialize);
        }
        if (request instanceof TL_feed.TL_feed_readFeed) {
            return new TLRPC.TL_updates();
        }
        return new TLRPC.TL_boolTrue();
    }
}
