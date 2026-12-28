package com.radolyn.ayugram;

import org.junit.Test;
import static org.junit.Assert.*;

public class ProfileIdTest {
    @Test public void stableLongIds() {
        assertEquals("5000000000", ProfileId.format(5000000000L, 0, 0));
        assertEquals("-1001234567890", ProfileId.format(0, 1234567890, 0));
        assertEquals("1234567890", ProfileId.format(0, 1234567890, 1));
        assertNull(ProfileId.format(0, 0, 0));
        assertNull(ProfileId.format(123, 0, 2));
    }
}
