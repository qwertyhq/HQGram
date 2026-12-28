package com.radolyn.ayugram.ghost;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertFalse;

import org.junit.Test;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.Vector;
import org.telegram.tgnet.tl.TL_account;
import org.telegram.tgnet.tl.TL_feed;
import org.telegram.tgnet.tl.TL_stories;

public class AyuGhostRequestsTest {
    @Test
    public void allMessageAndNewsReadSignalsUseReadSwitch() {
        TLObject[] reads = {
                new TLRPC.TL_messages_readHistory(), new TLRPC.TL_channels_readHistory(),
                new TLRPC.TL_messages_readEncryptedHistory(), new TLRPC.TL_messages_readDiscussion(),
                new TLRPC.TL_messages_readSavedHistory(), new TLRPC.TL_messages_readMessageContents(),
                new TLRPC.TL_channels_readMessageContents(), new TLRPC.TL_messages_readMentions(),
                new TLRPC.TL_messages_readReactions(), new TLRPC.TL_messages_readPollVotes(),
                new TLRPC.TL_messages_reportReadMetrics(), new TLRPC.TL_messages_reportFeedEvents(),
                new TL_feed.TL_feed_readFeed()
        };
        for (TLObject read : reads) {
            assertEquals(read.getClass().getSimpleName(), AyuGhostPolicy.Kind.READ, AyuGhostRequests.kind(read));
        }
    }

    @Test
    public void storyTypingAndOnlineHaveSeparateSwitches() {
        assertEquals(AyuGhostPolicy.Kind.STORY, AyuGhostRequests.kind(new TL_stories.TL_stories_readStories()));
        assertEquals(AyuGhostPolicy.Kind.STORY, AyuGhostRequests.kind(new TL_stories.TL_stories_incrementStoryViews()));
        assertEquals(AyuGhostPolicy.Kind.TYPING, AyuGhostRequests.kind(new TLRPC.TL_messages_setTyping()));
        assertEquals(AyuGhostPolicy.Kind.TYPING, AyuGhostRequests.kind(new TLRPC.TL_messages_setEncryptedTyping()));
        assertEquals(AyuGhostPolicy.Kind.ONLINE, AyuGhostRequests.kind(new TL_account.updateStatus()));
        assertEquals(AyuGhostPolicy.Kind.VIEWS, AyuGhostRequests.kind(new TLRPC.TL_messages_getMessagesViews()));
    }

    @Test
    public void markingUnreadAndDeliveryAcknowledgementsStayAllowed() {
        TLRPC.TL_messages_markDialogUnread request = new TLRPC.TL_messages_markDialogUnread();
        request.unread = true;
        assertEquals(AyuGhostPolicy.Kind.OTHER, AyuGhostRequests.kind(request));
        request.unread = false;
        assertEquals(AyuGhostPolicy.Kind.READ, AyuGhostRequests.kind(request));
        assertEquals(AyuGhostPolicy.Kind.OTHER, AyuGhostRequests.kind(new TLRPC.TL_messages_receivedQueue()));
        assertEquals(AyuGhostPolicy.Kind.OTHER, AyuGhostRequests.kind(new TLRPC.TL_reportMessagesDelivery()));
        assertEquals(AyuGhostPolicy.Kind.OTHER, AyuGhostRequests.kind(new TLRPC.TL_messages_getHistory()));
    }

    @Test
    public void localRepliesMatchApiResponseTypesWithoutAdvancingPts() {
        TLRPC.TL_messages_affectedMessages messages = (TLRPC.TL_messages_affectedMessages)
                AyuGhostRequests.localResponse(new TLRPC.TL_messages_readHistory());
        assertEquals(-1, messages.pts);
        assertEquals(0, messages.pts_count);
        TLRPC.TL_messages_affectedHistory history = (TLRPC.TL_messages_affectedHistory)
                AyuGhostRequests.localResponse(new TLRPC.TL_messages_readReactions());
        assertEquals(-1, history.pts);
        assertEquals(0, history.pts_count);
        assertTrue(AyuGhostRequests.localResponse(new TLRPC.TL_messages_readDiscussion()) instanceof TLRPC.Bool);
        assertTrue(AyuGhostRequests.localResponse(new TLRPC.TL_messages_readSavedHistory()) instanceof TLRPC.Bool);
        assertTrue(AyuGhostRequests.localResponse(new TL_stories.TL_stories_readStories()) instanceof Vector);
        assertTrue(AyuGhostRequests.localResponse(new TL_feed.TL_feed_readFeed()) instanceof TLRPC.Updates);
    }

    @Test
    public void delayedMediaRequestsKeepFutureSchedule() {
        TLRPC.TL_messages_sendMessage text = new TLRPC.TL_messages_sendMessage();
        TLRPC.TL_messages_sendMedia media = new TLRPC.TL_messages_sendMedia();
        TLRPC.TL_messages_sendMultiMedia album = new TLRPC.TL_messages_sendMultiMedia();
        TLRPC.TL_messages_forwardMessages forward = new TLRPC.TL_messages_forwardMessages();
        TLRPC.TL_messages_sendInlineBotResult inline = new TLRPC.TL_messages_sendInlineBotResult();
        for (TLObject request : new TLObject[] { text, media, album, forward, inline }) {
            AyuGhostRequests.refreshSchedule(request, 1012);
        }
        assertEquals(1012, text.schedule_date);
        assertEquals(1012, media.schedule_date);
        assertEquals(1012, album.schedule_date);
        assertEquals(1012, forward.schedule_date);
        assertEquals(1012, inline.schedule_date);
    }
    @Test
    public void successfulMessagingActionsNeedOfflineIncludingSecretChats() {
        TLObject[] actions = {
                new TLRPC.TL_messages_sendMessage(), new TLRPC.TL_messages_sendMedia(),
                new TLRPC.TL_messages_sendMultiMedia(), new TLRPC.TL_messages_forwardMessage(),
                new TLRPC.TL_messages_forwardMessages(), new TLRPC.TL_messages_sendInlineBotResult(),
                new TLRPC.TL_messages_editMessage(), new TLRPC.TL_messages_editInlineBotMessage(),
                new TLRPC.TL_messages_sendEncrypted(), new TLRPC.TL_messages_sendEncryptedFile(),
                new TLRPC.TL_messages_sendEncryptedMultiMedia(), new TLRPC.TL_messages_sendEncryptedService(),
                new TLRPC.TL_messages_sendReaction(), new TLRPC.TL_messages_sendPaidReaction(),
                new TLRPC.TL_messages_sendVote(), new TLRPC.TL_messages_sendScheduledMessages(),
                new TLRPC.TL_messages_sendQuickReplyMessages(), new TLRPC.TL_messages_getBotCallbackAnswer(),
                new TL_stories.TL_stories_sendStory(), new TL_stories.TL_stories_editStory(),
                new TL_stories.TL_stories_sendReaction(), new TL_feed.TL_feed_likePost()
        };
        for (TLObject action : actions) {
            assertTrue(action.getClass().getSimpleName(), AyuGhostRequests.isOnlineAction(action));
        }
    }

    @Test
    public void transmittedReadActionsCanAlsoNeedOffline() {
        TLObject[] actions = {
                new TLRPC.TL_messages_readHistory(), new TLRPC.TL_channels_readHistory(),
                new TLRPC.TL_messages_readEncryptedHistory(), new TLRPC.TL_messages_readMessageContents(),
                new TL_stories.TL_stories_readStories()
        };
        for (TLObject action : actions) {
            assertTrue(action.getClass().getSimpleName(), AyuGhostRequests.isOnlineAction(action));
        }
    }

    @Test
    public void statusAndBackgroundTransportCannotStartOfflineLoop() {
        TLObject[] ignored = {
                new TL_account.updateStatus(), new TLRPC.TL_messages_getHistory(),
                new TLRPC.TL_messages_receivedQueue(), new TLRPC.TL_reportMessagesDelivery(),
                new TLRPC.TL_upload_saveFilePart(), new TLRPC.TL_upload_saveBigFilePart(),
                new TLRPC.TL_messages_reportReadMetrics(), new TLRPC.TL_messages_reportFeedEvents()
        };
        for (TLObject request : ignored) {
            assertFalse(request.getClass().getSimpleName(), AyuGhostRequests.isOnlineAction(request));
        }
    }

}
