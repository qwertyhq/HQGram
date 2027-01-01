package com.radolyn.ayugram.search;

import org.junit.Test;
import org.telegram.tgnet.TLRPC;
import org.telegram.tlgen.*;
import static org.junit.Assert.*;

public class ChatSearchLocalFilterTest {
    @Test public void mediaAndSenderBothMustMatch() {
        TLRPC.Message message=new TLRPC.TL_message();
        message.from_id=new TLGen_Peer_peerUser();message.from_id.user_id=7;
        message.media=new TLRPC.TL_messageMediaPhoto();
        assertTrue(ChatSearchLocalFilter.matches(message,7,new TLGen_MessagesFilter_inputMessagesFilterPhotos()));
        assertFalse(ChatSearchLocalFilter.matches(message,8,new TLGen_MessagesFilter_inputMessagesFilterPhotos()));
        assertFalse(ChatSearchLocalFilter.matches(message,7,new TLGen_MessagesFilter_inputMessagesFilterVideo()));
        message.from_id=new TLGen_Peer_peerChannel();message.from_id.channel_id=9;
        assertTrue(ChatSearchLocalFilter.matches(message,-9,new TLGen_MessagesFilter_inputMessagesFilterPhotos()));
    }
    @Test public void linksRecognizeTextAndWebPage() {
        TLRPC.Message message=new TLRPC.TL_message();
        assertFalse(ChatSearchLocalFilter.matchesType(message,new TLGen_MessagesFilter_inputMessagesFilterUrl()));
        message.entities.add(new TLRPC.TL_messageEntityTextUrl());
        assertTrue(ChatSearchLocalFilter.matchesType(message,new TLGen_MessagesFilter_inputMessagesFilterUrl()));
        message.entities.clear();message.media=new TLRPC.TL_messageMediaWebPage();
        assertTrue(ChatSearchLocalFilter.matchesType(message,new TLGen_MessagesFilter_inputMessagesFilterUrl()));
    }
    @Test public void requestCopyKeepsTopicAndSender() {
        TLMethod_messages_search request=new TLMethod_messages_search();
        request.q="x";request.flags=7;request.top_msg_id=42;request.offset_id=11;
        request.from_id=new TLGen_InputPeer_inputPeerUser();request.from_id.user_id=7;
        request.peer=new TLGen_InputPeer_inputPeerChannel();request.peer.channel_id=8;
        request.filter=new TLGen_MessagesFilter_inputMessagesFilterPhotos();request.limit=21;
        TLMethod_messages_search copy=ChatSearchLocalFilter.copy(request);
        assertEquals(42,copy.top_msg_id);assertEquals(11,copy.offset_id);
        assertSame(request.from_id,copy.from_id);assertSame(request.peer,copy.peer);
        assertSame(request.filter,copy.filter);assertEquals("x",copy.q);
        assertNotSame(request.saved_reaction,copy.saved_reaction);
    }
    @Test public void scanIsBoundedAndMustMakeProgress() {
        assertTrue(ChatSearchLocalFilter.shouldContinue(false,0,1,100,99));
        assertTrue(ChatSearchLocalFilter.shouldContinue(false,4,4,100,99));
        assertFalse(ChatSearchLocalFilter.shouldContinue(false,0,5,100,99));
        assertFalse(ChatSearchLocalFilter.shouldContinue(false,1,1,100,100));
        assertFalse(ChatSearchLocalFilter.shouldContinue(true,0,1,100,99));
    }
}
