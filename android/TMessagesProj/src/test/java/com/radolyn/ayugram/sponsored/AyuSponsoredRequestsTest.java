package com.radolyn.ayugram.sponsored;

import org.junit.Test;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_feed;
import static org.junit.Assert.*;

public class AyuSponsoredRequestsTest {
    @Test public void allFetchSurfacesHaveTypedEmptyResults() {
        for (TLObject request : new TLObject[] {new TLRPC.TL_messages_getSponsoredMessages(), new TL_feed.TL_feed_getSponsoredMessages()}) {
            TLObject response = AyuSponsoredRequests.localResponse(true, request);
            assertTrue(response instanceof TLRPC.TL_messages_sponsoredMessagesEmpty);
            assertTrue(((TLRPC.messages_SponsoredMessages) response).messages.isEmpty());
        }
        assertTrue(AyuSponsoredRequests.localResponse(true, new TLRPC.TL_contacts_getSponsoredPeers()) instanceof TLRPC.TL_contacts_sponsoredPeersEmpty);
    }

    @Test public void hiddenEntriesNeverSendViewOrClickMetrics() {
        assertTrue(AyuSponsoredRequests.localResponse(true, new TLRPC.TL_messages_viewSponsoredMessage()) instanceof TLRPC.TL_boolTrue);
        assertTrue(AyuSponsoredRequests.localResponse(true, new TLRPC.TL_messages_clickSponsoredMessage()) instanceof TLRPC.TL_boolTrue);
    }

    @Test public void offAllowsRequestsAndOrdinaryHistoryIsUnaffected() {
        assertNull(AyuSponsoredRequests.localResponse(false, new TLRPC.TL_messages_getSponsoredMessages()));
        assertNull(AyuSponsoredRequests.localResponse(false, new TL_feed.TL_feed_getSponsoredMessages()));
        assertNull(AyuSponsoredRequests.localResponse(false, new TLRPC.TL_contacts_getSponsoredPeers()));
        assertNull(AyuSponsoredRequests.localResponse(false, new TLRPC.TL_messages_viewSponsoredMessage()));
        assertNull(AyuSponsoredRequests.localResponse(true, new TLRPC.TL_messages_getHistory()));
        assertNull(AyuSponsoredRequests.localResponse(true, new TLRPC.TL_messages_reportSponsoredMessage()));
        assertNull(AyuSponsoredRequests.localResponse(true, null));
    }
}
