package com.radolyn.ayugram.filters;

import org.junit.Test;
import static org.junit.Assert.*;

public class HiddenPeersTest {
    @Test public void groupScope() {
        assertTrue(HiddenPeers.applies(-42, 3, 5, false, false));
        assertTrue(HiddenPeers.applies(-42, -3, 5, false, false));
        assertFalse(HiddenPeers.applies(-42, 5, 5, false, false));
        assertFalse(HiddenPeers.applies(42, 3, 5, false, false));
        assertFalse(HiddenPeers.applies(-42, -42, 5, false, false));
        assertFalse(HiddenPeers.applies(-42, 3, 5, false, true));
    }
}
