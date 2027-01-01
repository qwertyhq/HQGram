/* AyuGram local sponsored-message suppression, GNU GPL version 3 or later. */
package com.radolyn.ayugram.sponsored;

import org.telegram.tgnet.TLEnumObject;
import org.telegram.tgnet.TLObject;
import org.telegram.tlgen.*;

final class AyuSponsoredRequests {
    private AyuSponsoredRequests() {}

    static TLObject localResponse(boolean hidden, TLObject request) {
        if (!hidden) return null;
        if (request instanceof TLMethod_messages_getSponsoredMessages
                || request instanceof TLMethod_feed_getSponsoredMessages) {
            return new TLGen_messages_SponsoredMessages_sponsoredMessagesEmpty();
        }
        if (request instanceof TLMethod_contacts_getSponsoredPeers) {
            return new TLGen_contacts_SponsoredPeers_sponsoredPeersEmpty();
        }
        if (request instanceof TLMethod_messages_viewSponsoredMessage
                || request instanceof TLMethod_messages_clickSponsoredMessage) {
            return new TLEnumObject<>(TLGen_Bool.boolTrue);
        }
        return null;
    }
}
