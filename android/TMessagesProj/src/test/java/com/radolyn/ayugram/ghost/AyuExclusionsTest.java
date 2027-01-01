package com.radolyn.ayugram.ghost;

import org.junit.Test;
import org.telegram.tlgen.*;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.*;

public class AyuExclusionsTest {
    @Test public void combinedStatePreservesExistingRules() {
        for (int i = 0; i < 3; i++) {
            assertEquals(i, AyuExclusions.stateOf(i, i, i));
            assertEquals(3, AyuExclusions.stateOf(i, (i + 1) % 3, i));
        }
        assertEquals(3, AyuExclusions.stateOf(1, 1, 0));
    }

    @Test public void everyReadAndTypingPairWithAndWithoutGhost() {
        for (boolean hidden : new boolean[]{true, false}) {
            boolean[] expected = {!hidden, false, true};
            for (int read = 0; read < 3; read++) {
                for (int typing = 0; typing < 3; typing++) {
                    assertEquals(expected[read], AyuExclusions.allowed(read, !hidden));
                    assertEquals(expected[typing], AyuExclusions.allowed(typing, !hidden));
                }
            }
        }
    }

    @Test public void archiveDefaultsRemainIndependentForEditsAndDeletions() {
        for (boolean edits : new boolean[]{true, false}) {
            for (boolean deletes : new boolean[]{true, false}) {
                assertEquals(edits, AyuExclusions.allowed(0, edits));
                assertEquals(deletes, AyuExclusions.allowed(0, deletes));
                assertFalse(AyuExclusions.allowed(1, edits));
                assertTrue(AyuExclusions.allowed(2, deletes));
            }
        }
    }

    @Test public void mixedContentsRetainOnlyAllowedIdsInOrder() {
        TLMethod_messages_readMessageContents batch = new TLMethod_messages_readMessageContents();
        batch.id.addAll(Arrays.asList(10, 11, 12, 13));
        AyuGhostRequests.bindContents(batch, 10, 42);
        AyuGhostRequests.bindContents(batch, 11, -7);
        AyuGhostRequests.bindContents(batch, 13, 42);
        assertFalse(AyuGhostRequests.blockRead(batch, dialog -> dialog != 42));
        assertEquals(Arrays.asList(10, 13), batch.id);
    }

    @Test public void unresolvedPeerUsesFallbackAndEmptyBatchIsBlocked() {
        for (boolean hidden : new boolean[]{true, false}) {
            TLMethod_messages_readMessageContents batch = new TLMethod_messages_readMessageContents();
            batch.id.add(55);
            assertEquals(hidden, AyuGhostRequests.blockRead(batch, dialog -> {
                assertEquals(0, dialog);
                return hidden;
            }));
            assertEquals(hidden ? Collections.emptyList() : Collections.singletonList(55), batch.id);
        }
    }

    @Test public void mixedFeedReportsUseEachEventPeer() {
        TLMethod_messages_reportFeedEvents batch = new TLMethod_messages_reportFeedEvents();
        for (long id : new long[]{1, 2, 3}) {
            TLGen_InputFeedEvent event = new TLGen_InputFeedEvent();
            event.peer = new TLGen_InputPeer_inputPeerChannel();
            event.peer.channel_id = id;
            batch.events.add(event);
        }
        assertFalse(AyuGhostRequests.blockRead(batch, dialog -> dialog != -2));
        assertEquals(1, batch.events.size());
        assertEquals(2, batch.events.get(0).peer.channel_id);
    }

    @Test public void typingAndReadUseSameSignedDialogId() {
        TLMethod_messages_setTyping typing = new TLMethod_messages_setTyping();
        typing.peer = new TLGen_InputPeer_inputPeerChat();
        typing.peer.chat_id = 7;
        assertEquals(-7, AyuGhostRequests.dialog(typing));
        assertEquals(-7, AyuGhostRequests.dialog(AyuGhostRequests.history(typing.peer, 22)));
    }

    @Test public void unreadStateUsesParentDialogForMonoforumTopics() {
        TLMethod_messages_markDialogUnread read = new TLMethod_messages_markDialogUnread();
        TLGen_InputDialogPeer_inputDialogPeer topic = new TLGen_InputDialogPeer_inputDialogPeer();
        topic.peer = new TLGen_InputPeer_inputPeerUser();
        topic.peer.user_id = 12;
        read.peer = topic;
        assertEquals(12, AyuGhostRequests.dialog(read));
        read.parent_peer = new TLGen_InputPeer_inputPeerChannel();
        read.parent_peer.channel_id = 42;
        assertEquals(-42, AyuGhostRequests.dialog(read));
    }

    @Test public void channelReadDoesNotAdvanceToTheNewestVisibleId() {
        TLGen_InputPeer peer = new TLGen_InputPeer_inputPeerChannelFromMessage();
        peer.channel_id = 11;
        peer.msg_id = 100;
        peer.peer = new TLGen_InputPeer_inputPeerUser();
        TLMethod_channels_readHistory read = (TLMethod_channels_readHistory) AyuGhostRequests.history(peer, 89);
        assertEquals(89, read.max_id);
        assertEquals(11, read.channel.channel_id);
        assertSame(peer.peer, ((TLGen_InputChannel_inputChannelFromMessage) read.channel).peer);
    }

    @Test public void selectedMessageIsInclusiveBoundary() {
        TLGen_InputPeer peer = new TLGen_InputPeer_inputPeerUser();
        peer.user_id = 12;
        TLMethod_messages_readHistory read = (TLMethod_messages_readHistory) AyuGhostRequests.history(peer, 89);
        assertSame(peer, read.peer);
        assertEquals(89, read.max_id);
    }
}
