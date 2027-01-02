/*
 * Request interception adapted from AyuGram in NagramXF, GPL-3.0.
 * See NOTICE for source information.
 */
package com.radolyn.ayugram.ghost;

import org.telegram.tgnet.TLEnumObject;
import org.telegram.tgnet.TLMethod;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.Vector;
import org.telegram.tlgen.*;

import org.telegram.messenger.DialogObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.WeakHashMap;
import java.util.function.LongPredicate;

public final class AyuGhostRequests {
    private AyuGhostRequests() {}

    // readMessageContents has no wire peer. Bind each ID at creation, before dispatch.
    private static final WeakHashMap<TLMethod_messages_readMessageContents, HashMap<Integer, Long>> contents = new WeakHashMap<>();

    public static synchronized void bindContents(TLMethod_messages_readMessageContents request, int id, long dialog) {
        contents.computeIfAbsent(request, ignored -> new HashMap<>()).put(id, dialog);
    }

    static boolean blockRead(TLObject request, LongPredicate hidden) {
        if (request instanceof TLMethod_messages_readMessageContents) {
            TLMethod_messages_readMessageContents read = (TLMethod_messages_readMessageContents) request;
            HashMap<Integer, Long> peers;
            synchronized (AyuGhostRequests.class) { peers = contents.get(read); }
            ArrayList<Integer> allowed = new ArrayList<>();
            for (int id : read.id) {
                if (!hidden.test(peers == null ? 0 : peers.getOrDefault(id, 0L))) allowed.add(id);
            }
            read.id = allowed;
            return allowed.isEmpty();
        }
        if (request instanceof TLMethod_messages_reportFeedEvents) {
            TLMethod_messages_reportFeedEvents batch = (TLMethod_messages_reportFeedEvents) request;
            batch.events = new ArrayList<>(batch.events);
            batch.events.removeIf(event -> hidden.test(DialogObject.getPeerDialogId(event.peer)));
            return batch.events.isEmpty();
        }
        return hidden.test(dialog(request));
    }

    static long dialog(TLObject request) {
        TLGen_InputPeer peer = null;
        TLGen_InputChannel channel = null;
        TLGen_InputEncryptedChat secret = null;
        if (request instanceof TLMethod_messages_readHistory) peer = ((TLMethod_messages_readHistory) request).peer;
        else if (request instanceof TLMethod_messages_readDiscussion) peer = ((TLMethod_messages_readDiscussion) request).peer;
        else if (request instanceof TLMethod_messages_readSavedHistory) {
            TLMethod_messages_readSavedHistory read = (TLMethod_messages_readSavedHistory) request;
            peer = read.parent_peer != null ? read.parent_peer : read.peer;
        } else if (request instanceof TLMethod_messages_readMentions) peer = ((TLMethod_messages_readMentions) request).peer;
        else if (request instanceof TLMethod_messages_readReactions) peer = ((TLMethod_messages_readReactions) request).peer;
        else if (request instanceof TLMethod_messages_readPollVotes) peer = ((TLMethod_messages_readPollVotes) request).peer;
        else if (request instanceof TLMethod_messages_reportReadMetrics) peer = ((TLMethod_messages_reportReadMetrics) request).peer;
        else if (request instanceof TLMethod_messages_getMessagesViews) peer = ((TLMethod_messages_getMessagesViews) request).peer;
        else if (request instanceof TLMethod_messages_setTyping) peer = ((TLMethod_messages_setTyping) request).peer;
        else if (request instanceof TLMethod_messages_markDialogUnread) {
            TLMethod_messages_markDialogUnread read = (TLMethod_messages_markDialogUnread) request;
            if (read.parent_peer != null) peer = read.parent_peer;
            else if (read.peer instanceof TLGen_InputDialogPeer_inputDialogPeer) peer = ((TLGen_InputDialogPeer_inputDialogPeer) read.peer).peer;
        } else if (request instanceof TLMethod_channels_readHistory) channel = ((TLMethod_channels_readHistory) request).channel;
        else if (request instanceof TLMethod_channels_readMessageContents) channel = ((TLMethod_channels_readMessageContents) request).channel;
        else if (request instanceof TLMethod_messages_readEncryptedHistory) secret = ((TLMethod_messages_readEncryptedHistory) request).peer;
        else if (request instanceof TLMethod_messages_setEncryptedTyping) secret = ((TLMethod_messages_setEncryptedTyping) request).peer;
        if (secret != null && secret.chat_id != 0) return DialogObject.makeEncryptedDialogId(secret.chat_id);
        return channel != null ? -channel.channel_id : DialogObject.getPeerDialogId(peer);
    }

    static TLMethod<?> history(TLGen_InputPeer peer, int maxId) {
        if (peer instanceof TLGen_InputPeer_inputPeerChannel || peer instanceof TLGen_InputPeer_inputPeerChannelFromMessage) {
            TLMethod_channels_readHistory read = new TLMethod_channels_readHistory();
            if (peer instanceof TLGen_InputPeer_inputPeerChannelFromMessage) {
                TLGen_InputChannel_inputChannelFromMessage via = new TLGen_InputChannel_inputChannelFromMessage();
                via.peer = peer.peer;
                via.msg_id = peer.msg_id;
                read.channel = via;
            } else {
                read.channel = new TLGen_InputChannel_inputChannel();
                read.channel.access_hash = peer.access_hash;
            }
            read.channel.channel_id = peer.channel_id;
            read.max_id = maxId;
            return read;
        } else {
            TLMethod_messages_readHistory read = new TLMethod_messages_readHistory();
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
        } else if (request instanceof TLMethod_messages_sendMultiMedia) {
            ((TLMethod_messages_sendMultiMedia) request).schedule_date = date;
        } else if (request instanceof TLMethod_messages_sendInlineBotResult) {
            ((TLMethod_messages_sendInlineBotResult) request).schedule_date = date;
        } else if (request instanceof TLMethod_messages_forwardMessages) {
            ((TLMethod_messages_forwardMessages) request).schedule_date = date;
        }
    }

    static AyuGhostPolicy.Kind kind(TLObject request) {
        if (request instanceof TLMethod_messages_getMessagesViews) {
            return AyuGhostPolicy.Kind.VIEWS;
        }
        if (request instanceof TLMethod_messages_readHistory
                || request instanceof TLMethod_channels_readHistory
                || request instanceof TLMethod_messages_readEncryptedHistory
                || request instanceof TLMethod_messages_readDiscussion
                || request instanceof TLMethod_messages_readSavedHistory
                || request instanceof TLMethod_messages_readMessageContents
                || request instanceof TLMethod_channels_readMessageContents
                || request instanceof TLMethod_messages_readMentions
                || request instanceof TLMethod_messages_readReactions
                || request instanceof TLMethod_messages_readPollVotes
                || request instanceof TLMethod_messages_reportReadMetrics
                || request instanceof TLMethod_messages_reportFeedEvents
                || request instanceof TLMethod_feed_readFeed
                || request instanceof TLMethod_messages_reportMusicListen
                || request instanceof TLMethod_messages_markDialogUnread
                && !((TLMethod_messages_markDialogUnread) request).unread) {
            return AyuGhostPolicy.Kind.READ;
        }
        if (request instanceof TLMethod_stories_readStories
                || request instanceof TLMethod_stories_incrementStoryViews) {
            return AyuGhostPolicy.Kind.STORY;
        }
        if (request instanceof TLMethod_messages_setTyping
                || request instanceof TLMethod_messages_setEncryptedTyping) {
            return AyuGhostPolicy.Kind.TYPING;
        }
        if (request instanceof TLMethod_account_updateStatus) {
            return AyuGhostPolicy.Kind.ONLINE;
        }
        return AyuGhostPolicy.Kind.OTHER;
    }

    /** Explicit actions that can make the server publish presence, even without updateStatus. */
    static boolean isOnlineAction(TLObject request) {
        return request instanceof TLRPC.TL_messages_sendMessage
                || request instanceof TLRPC.TL_messages_sendMedia
                || request instanceof TLMethod_messages_sendMultiMedia
                || request instanceof TLMethod_messages_forwardMessages
                || request instanceof TLMethod_messages_sendInlineBotResult
                || request instanceof TLMethod_messages_sendEncrypted
                || request instanceof TLMethod_messages_sendEncryptedFile
                || request instanceof TLRPC.TL_messages_sendEncryptedMultiMedia
                || request instanceof TLMethod_messages_sendEncryptedService
                || request instanceof TLMethod_messages_editMessage
                || request instanceof TLMethod_messages_editInlineBotMessage
                || request instanceof TLMethod_messages_sendScheduledMessages
                || request instanceof TLMethod_messages_sendQuickReplyMessages
                || request instanceof TLMethod_messages_readHistory
                || request instanceof TLMethod_channels_readHistory
                || request instanceof TLMethod_messages_readEncryptedHistory
                || request instanceof TLMethod_messages_readDiscussion
                || request instanceof TLMethod_messages_readSavedHistory
                || request instanceof TLMethod_messages_readMessageContents
                || request instanceof TLMethod_channels_readMessageContents
                || request instanceof TLMethod_messages_readMentions
                || request instanceof TLMethod_messages_readReactions
                || request instanceof TLMethod_messages_readPollVotes
                || request instanceof TLMethod_messages_deleteMessages
                || request instanceof TLMethod_channels_deleteMessages
                || request instanceof TLMethod_messages_deleteHistory
                || request instanceof TLMethod_messages_deleteSavedHistory
                || request instanceof TLMethod_channels_deleteHistory
                || request instanceof TLMethod_messages_sendReaction
                || request instanceof TLMethod_messages_sendPaidReaction
                || request instanceof TLMethod_messages_sendVote
                || request instanceof TLMethod_messages_sendScreenshotNotification
                || request instanceof TLMethod_messages_getBotCallbackAnswer
                || request instanceof TLMethod_messages_startBot
                || request instanceof TLMethod_messages_sendWebViewData
                || request instanceof TLMethod_messages_sendBotRequestedPeer
                || request instanceof TLMethod_messages_updatePinnedMessage
                || request instanceof TLMethod_messages_createChat
                || request instanceof TLMethod_channels_createChannel
                || request instanceof TLMethod_channels_joinChannel
                || request instanceof TLMethod_channels_leaveChannel
                || request instanceof TLMethod_messages_importChatInvite
                || request instanceof TLMethod_messages_createForumTopic
                || request instanceof TLMethod_messages_editForumTopic
                || request instanceof TLMethod_messages_deleteTopicHistory
                || request instanceof TLMethod_phone_requestCall
                || request instanceof TLMethod_phone_acceptCall
                || request instanceof TLMethod_phone_confirmCall
                || request instanceof TLMethod_stories_readStories
                || request instanceof TLMethod_stories_sendStory
                || request instanceof TLMethod_stories_editStory
                || request instanceof TLMethod_stories_deleteStories
                || request instanceof TLMethod_stories_sendReaction
                || request instanceof TLMethod_feed_likePost
                || request instanceof TLMethod_feed_dislikePost;
    }

    static TLObject localResponse(TLObject request) {
        if (request instanceof TLMethod_messages_getMessagesViews) {
            return new TLGen_messages_MessageViews();
        }
        if (request instanceof TLMethod_messages_readHistory
                || request instanceof TLMethod_messages_readMessageContents) {
            TLGen_messages_AffectedMessages result = new TLGen_messages_AffectedMessages();
            result.pts = -1;
            return result;
        }
        if (request instanceof TLMethod_messages_readMentions
                || request instanceof TLMethod_messages_readReactions
                || request instanceof TLMethod_messages_readPollVotes) {
            TLGen_messages_AffectedHistory result = new TLGen_messages_AffectedHistory();
            result.pts = -1;
            return result;
        }
        if (request instanceof TLMethod_stories_readStories) {
            return new Vector<>(Vector.Int::TLDeserialize);
        }
        if (request instanceof TLMethod_feed_readFeed) {
            return new TLGen_Updates_updates();
        }
        return new TLEnumObject<>(TLGen_Bool.boolTrue);
    }
}
