package com.radolyn.ayugram.ui;

import org.junit.Test;
import static org.junit.Assert.*;

public class AyuChatMenuPolicyTest {
    @Test public void readUntilRequiresAnEligibleMessageInAnOrdinaryChat() {
        assertTrue(AyuChatMenuPolicy.canReadUntil(true, false, false, true));
        assertFalse(AyuChatMenuPolicy.canReadUntil(false, false, false, true));
        assertFalse(AyuChatMenuPolicy.canReadUntil(true, false, false, false));
    }

    @Test public void threadsAndTopicsDoNotOfferAHistoryReadRequest() {
        assertFalse(AyuChatMenuPolicy.canReadUntil(true, true, false, true));
        assertFalse(AyuChatMenuPolicy.canReadUntil(true, false, true, true));
        assertFalse(AyuChatMenuPolicy.canReadUntil(true, true, true, true));
    }
}
