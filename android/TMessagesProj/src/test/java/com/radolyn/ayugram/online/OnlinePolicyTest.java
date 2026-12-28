package com.radolyn.ayugram.online;

import static org.junit.Assert.*;
import org.junit.Test;

public class OnlinePolicyTest {
    @Test public void onlyExactUnexpiredStatuses() {
        assertTrue(OnlinePolicy.visible(2,1,true,101,100,false));
        assertFalse(OnlinePolicy.visible(2,1,false,102,100,false));
        assertFalse(OnlinePolicy.visible(2,1,true,100,100,false));
        assertFalse(OnlinePolicy.visible(2,1,true,-100,100,false));
        assertFalse(OnlinePolicy.visible(1,1,true,101,100,false));
        assertFalse(OnlinePolicy.visible(2,1,true,101,100,true));
    }
}