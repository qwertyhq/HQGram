package org.telegram.messenger;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class LockedChannelTest {
    @Test public void customChannelsBelongToOneAccountAndDialog() {
        assertEquals(123, NotificationsController.ChannelId.dialog(1, "1channel_123_-54"));
        assertEquals(-4000000000L, NotificationsController.ChannelId.dialog(15, "15channel_-4000000000_54"));
        assertEquals(0, NotificationsController.ChannelId.dialog(1, "15channel_-4000000000_54"));
    }

    @Test public void ignoreSharedAndUnrelatedChannels() {
        assertEquals(0, NotificationsController.ChannelId.dialog(0, "0channel_private_abcdef_54"));
        assertEquals(0, NotificationsController.ChannelId.dialog(0, "0channel_silent_abcde_54"));
        assertEquals(0, NotificationsController.ChannelId.dialog(0, "0channel_123"));
        assertEquals(0, NotificationsController.ChannelId.dialog(0, "wallet_tonconnect_0"));
    }
}
