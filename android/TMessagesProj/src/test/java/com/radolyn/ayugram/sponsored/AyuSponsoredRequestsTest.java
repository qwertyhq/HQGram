package com.radolyn.ayugram.sponsored;

import org.junit.Test;
import org.telegram.tgnet.TLObject;
import org.telegram.tlgen.*;
import static org.junit.Assert.*;

public class AyuSponsoredRequestsTest {
    @Test public void allFetchSurfacesHaveTypedEmptyResults() {
        for (TLObject request : new TLObject[] {new TLMethod_messages_getSponsoredMessages(), new TLMethod_feed_getSponsoredMessages()}) {
            TLObject response = AyuSponsoredRequests.localResponse(true, request);
            assertTrue(response instanceof TLGen_messages_SponsoredMessages_sponsoredMessagesEmpty);
            assertTrue(((TLGen_messages_SponsoredMessages) response).messages.isEmpty());
        }
        assertTrue(AyuSponsoredRequests.localResponse(true, new TLMethod_contacts_getSponsoredPeers()) instanceof TLGen_contacts_SponsoredPeers_sponsoredPeersEmpty);
    }

    @Test public void hiddenEntriesNeverSendViewOrClickMetrics() {
        assertTrue(TLGen_Bool.boolTrue.is(AyuSponsoredRequests.localResponse(true, new TLMethod_messages_viewSponsoredMessage())));
        assertTrue(TLGen_Bool.boolTrue.is(AyuSponsoredRequests.localResponse(true, new TLMethod_messages_clickSponsoredMessage())));
    }

    @Test public void offAllowsRequestsAndOrdinaryHistoryIsUnaffected() {
        assertNull(AyuSponsoredRequests.localResponse(false, new TLMethod_messages_getSponsoredMessages()));
        assertNull(AyuSponsoredRequests.localResponse(false, new TLMethod_feed_getSponsoredMessages()));
        assertNull(AyuSponsoredRequests.localResponse(false, new TLMethod_contacts_getSponsoredPeers()));
        assertNull(AyuSponsoredRequests.localResponse(false, new TLMethod_messages_viewSponsoredMessage()));
        assertNull(AyuSponsoredRequests.localResponse(true, new TLMethod_messages_getHistory()));
        assertNull(AyuSponsoredRequests.localResponse(true, new TLMethod_messages_reportSponsoredMessage()));
        assertNull(AyuSponsoredRequests.localResponse(true, null));
    }
}
