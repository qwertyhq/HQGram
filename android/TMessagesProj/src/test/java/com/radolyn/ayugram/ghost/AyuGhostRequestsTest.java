package com.radolyn.ayugram.ghost;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertFalse;

import org.junit.Test;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.Vector;
import org.telegram.tlgen.*;

public class AyuGhostRequestsTest {
    @Test
    public void allMessageAndNewsReadSignalsUseReadSwitch() {
        TLObject[] reads = {
                new TLMethod_messages_readHistory(), new TLMethod_channels_readHistory(),
                new TLMethod_messages_readEncryptedHistory(), new TLMethod_messages_readDiscussion(),
                new TLMethod_messages_readSavedHistory(), new TLMethod_messages_readMessageContents(),
                new TLMethod_channels_readMessageContents(), new TLMethod_messages_readMentions(),
                new TLMethod_messages_readReactions(), new TLMethod_messages_readPollVotes(),
                new TLMethod_messages_reportReadMetrics(), new TLMethod_messages_reportFeedEvents(),
                new TLMethod_feed_readFeed(), new TLMethod_messages_reportMusicListen()
        };
        for (TLObject read : reads) {
            assertEquals(read.getClass().getSimpleName(), AyuGhostPolicy.Kind.READ, AyuGhostRequests.kind(read));
        }
    }

    @Test
    public void storyTypingAndOnlineHaveSeparateSwitches() {
        assertEquals(AyuGhostPolicy.Kind.STORY, AyuGhostRequests.kind(new TLMethod_stories_readStories()));
        assertEquals(AyuGhostPolicy.Kind.STORY, AyuGhostRequests.kind(new TLMethod_stories_incrementStoryViews()));
        assertEquals(AyuGhostPolicy.Kind.TYPING, AyuGhostRequests.kind(new TLMethod_messages_setTyping()));
        assertEquals(AyuGhostPolicy.Kind.TYPING, AyuGhostRequests.kind(new TLMethod_messages_setEncryptedTyping()));
        assertEquals(AyuGhostPolicy.Kind.ONLINE, AyuGhostRequests.kind(new TLMethod_account_updateStatus()));
        assertEquals(AyuGhostPolicy.Kind.VIEWS, AyuGhostRequests.kind(new TLMethod_messages_getMessagesViews()));
    }

    @Test
    public void markingUnreadAndDeliveryAcknowledgementsStayAllowed() {
        TLMethod_messages_markDialogUnread request = new TLMethod_messages_markDialogUnread();
        request.unread = true;
        assertEquals(AyuGhostPolicy.Kind.OTHER, AyuGhostRequests.kind(request));
        request.unread = false;
        assertEquals(AyuGhostPolicy.Kind.READ, AyuGhostRequests.kind(request));
        assertEquals(AyuGhostPolicy.Kind.OTHER, AyuGhostRequests.kind(new TLMethod_messages_receivedQueue()));
        assertEquals(AyuGhostPolicy.Kind.OTHER, AyuGhostRequests.kind(new TLMethod_messages_reportMessagesDelivery()));
        assertEquals(AyuGhostPolicy.Kind.OTHER, AyuGhostRequests.kind(new TLMethod_messages_getHistory()));
    }

    @Test
    public void localRepliesMatchApiResponseTypesWithoutAdvancingPts() {
        TLGen_messages_AffectedMessages messages = (TLGen_messages_AffectedMessages)
                AyuGhostRequests.localResponse(new TLMethod_messages_readHistory());
        assertEquals(-1, messages.pts);
        assertEquals(0, messages.pts_count);
        TLGen_messages_AffectedHistory history = (TLGen_messages_AffectedHistory)
                AyuGhostRequests.localResponse(new TLMethod_messages_readReactions());
        assertEquals(-1, history.pts);
        assertEquals(0, history.pts_count);
        TLGen_messages_MessageViews views = (TLGen_messages_MessageViews)
                AyuGhostRequests.localResponse(new TLMethod_messages_getMessagesViews());
        assertTrue(views.views.isEmpty());
        assertTrue(TLGen_Bool.boolTrue.is(AyuGhostRequests.localResponse(new TLMethod_messages_readDiscussion())));
        assertTrue(TLGen_Bool.boolTrue.is(AyuGhostRequests.localResponse(new TLMethod_messages_readSavedHistory())));
        assertTrue(AyuGhostRequests.localResponse(new TLMethod_stories_readStories()) instanceof Vector);
        assertTrue(AyuGhostRequests.localResponse(new TLMethod_feed_readFeed()) instanceof TLGen_Updates);
        assertTrue(TLGen_Bool.boolTrue.is(AyuGhostRequests.localResponse(new TLMethod_messages_reportMusicListen())));
    }

    @Test
    public void listeningReportFollowsOnlyTheCommonSwitch() {
        TLMethod_messages_reportMusicListen report = new TLMethod_messages_reportMusicListen();
        assertTrue(AyuGhostRequests.blockRead(report, dialog -> dialog == 0));
        assertFalse(AyuGhostRequests.blockRead(report, dialog -> false));
    }

    @Test
    public void delayedMediaRequestsKeepFutureSchedule() {
        TLRPC.TL_messages_sendMessage text = new TLRPC.TL_messages_sendMessage();
        TLRPC.TL_messages_sendMedia media = new TLRPC.TL_messages_sendMedia();
        TLMethod_messages_sendMultiMedia album = new TLMethod_messages_sendMultiMedia();
        TLMethod_messages_forwardMessages forward = new TLMethod_messages_forwardMessages();
        TLMethod_messages_sendInlineBotResult inline = new TLMethod_messages_sendInlineBotResult();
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
                new TLMethod_messages_sendMultiMedia(), new TLMethod_messages_sendWebViewData(),
                new TLMethod_messages_forwardMessages(), new TLMethod_messages_sendInlineBotResult(),
                new TLMethod_messages_editMessage(), new TLMethod_messages_editInlineBotMessage(),
                new TLMethod_messages_sendEncrypted(), new TLMethod_messages_sendEncryptedFile(),
                new TLRPC.TL_messages_sendEncryptedMultiMedia(), new TLMethod_messages_sendEncryptedService(),
                new TLMethod_messages_sendReaction(), new TLMethod_messages_sendPaidReaction(),
                new TLMethod_messages_sendVote(), new TLMethod_messages_sendScheduledMessages(),
                new TLMethod_messages_sendQuickReplyMessages(), new TLMethod_messages_getBotCallbackAnswer(),
                new TLMethod_stories_sendStory(), new TLMethod_stories_editStory(),
                new TLMethod_stories_sendReaction(), new TLMethod_feed_likePost()
        };
        for (TLObject action : actions) {
            assertTrue(action.getClass().getSimpleName(), AyuGhostRequests.isOnlineAction(action));
        }
    }

    @Test
    public void transmittedReadActionsCanAlsoNeedOffline() {
        TLObject[] actions = {
                new TLMethod_messages_readHistory(), new TLMethod_channels_readHistory(),
                new TLMethod_messages_readEncryptedHistory(), new TLMethod_messages_readMessageContents(),
                new TLMethod_stories_readStories()
        };
        for (TLObject action : actions) {
            assertTrue(action.getClass().getSimpleName(), AyuGhostRequests.isOnlineAction(action));
        }
    }

    @Test
    public void statusAndBackgroundTransportCannotStartOfflineLoop() {
        TLObject[] ignored = {
                new TLMethod_account_updateStatus(), new TLMethod_messages_getHistory(),
                new TLMethod_messages_receivedQueue(), new TLMethod_messages_reportMessagesDelivery(),
                new TLMethod_upload_saveFilePart(), new TLMethod_upload_saveBigFilePart(),
                new TLMethod_messages_reportReadMetrics(), new TLMethod_messages_reportFeedEvents(),
                new TLMethod_messages_reportMusicListen()
        };
        for (TLObject request : ignored) {
            assertFalse(request.getClass().getSimpleName(), AyuGhostRequests.isOnlineAction(request));
        }
    }

}
