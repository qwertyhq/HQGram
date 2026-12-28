package com.radolyn.ayugram.extras;

import org.junit.Test;
import static org.junit.Assert.*;

public class AyuExtrasPolicyTest {
    @Test public void metadataIsOffWithoutExplicitSettings() {
        assertEquals("12:03", AyuExtrasPolicy.withMessageId("12:03", 123, false));
        assertEquals("12:03 · #123", AyuExtrasPolicy.withMessageId("12:03", 123, true));
        assertEquals("", AyuExtrasPolicy.withMessageId("", 123, true));
    }

    @Test public void localNegativeIdsRemainIdentifiable() {
        assertEquals("12:03 · #-7", AyuExtrasPolicy.withMessageId("12:03", -7, true));
    }

    @Test public void customMarksAreBoundedSingleLineAndCanBeEmpty() {
        assertEquals("gone now", AyuExtrasPolicy.cleanMark("gone\nnow"));
        assertEquals("", AyuExtrasPolicy.cleanMark(""));
        assertEquals(32, AyuExtrasPolicy.cleanMark("x".repeat(80)).length());
        assertEquals("edited", AyuExtrasPolicy.cleanMark("\u202eedited\u202c"));
    }

    @Test public void emptyCustomMarkDoesNotAddWhitespace() {
        assertEquals("12:03", AyuExtrasPolicy.prefixMark("", "12:03"));
        assertEquals("changed 12:03", AyuExtrasPolicy.prefixMark("changed", "12:03"));
    }

    @Test public void estimateNeverExtrapolatesUnknownAccounts() {
        assertNull(AyuRegistrationEstimate.range(999999));
        assertNull(AyuRegistrationEstimate.range(Long.MAX_VALUE));
        assertNull(AyuRegistrationEstimate.range(-1));
        long[] range = AyuRegistrationEstimate.range(1000000);
        assertArrayEquals(new long[] {1380326400L,1380326400L}, range);
    }

    @Test public void estimateIsAnOrderedLocalBracket() {
        long[] range=AyuRegistrationEstimate.range(2000000);
        assertNotNull(range);
        assertTrue(range[0] <= range[1]);
        assertTrue(range[0] >= 1375315200L);
        assertTrue(range[1] <= 1740999600L);
    }
}
