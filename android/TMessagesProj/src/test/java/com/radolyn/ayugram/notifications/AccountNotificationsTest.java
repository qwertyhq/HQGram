package com.radolyn.ayugram.notifications;

import org.junit.Test;
import static org.junit.Assert.*;

public class AccountNotificationsTest {
    @Test public void activeAccountIsAlwaysVisibleAndOthersRespectBothSwitches() {
        for (int i=0;i<16;i++) {
            assertEquals(i==7,AccountNotifications.visible(i,7,false,true));
            assertEquals(i==7,AccountNotifications.visible(i,7,true,false));
            assertTrue(AccountNotifications.visible(i,7,true,true));
        }
    }
}
