package com.radolyn.ayugram;

import org.junit.Test;
import static org.junit.Assert.*;

public class ExtraOptionsTest {
    @Test public void globalVpnAndAccountSpecificGestures() {
        assertEquals(ExtraOptions.key(1,"vpn"),ExtraOptions.key(16,"vpn"));
        assertNotEquals(ExtraOptions.key(1,"quick"),ExtraOptions.key(16,"quick"));
        assertNotEquals(ExtraOptions.key(1,"swipe"),ExtraOptions.key(1,"forward"));
    }
}
