/* AyuGram local sponsored-message suppression, GNU GPL version 3 or later. */
package com.radolyn.ayugram.sponsored;

import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_feed;

final class AyuSponsoredRequests {
    private AyuSponsoredRequests() {}

    static TLObject localResponse(boolean hidden, TLObject request) {
        if (!hidden) return null;
        if (request instanceof TLRPC.TL_messages_getSponsoredMessages
                || request instanceof TL_feed.TL_feed_getSponsoredMessages) {
            return new TLRPC.TL_messages_sponsoredMessagesEmpty();
        }
        if (request instanceof TLRPC.TL_contacts_getSponsoredPeers) {
            return new TLRPC.TL_contacts_sponsoredPeersEmpty();
        }
        if (request instanceof TLRPC.TL_messages_viewSponsoredMessage
                || request instanceof TLRPC.TL_messages_clickSponsoredMessage) {
            return new TLRPC.TL_boolTrue();
        }
        return null;
    }
}
