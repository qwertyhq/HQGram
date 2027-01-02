package com.radolyn.ayugram.notifications;

import java.util.HashSet;
import org.junit.Test;
import static org.junit.Assert.*;

public class AyuNotificationIdsTest {
    @Test public void sameChatInEverySlot() {
        HashSet<Integer> ids = new HashSet<>();
        for (int i = 1; i <= 6; i++) ids.add(i);
        for (int i = 0; i < 16; i++) {
            assertTrue(ids.add(AyuNotificationIds.summary(i)));
            assertTrue(ids.add(AyuNotificationIds.stories(i)));
            assertTrue(ids.add(AyuNotificationIds.dialog(i, -1000123456789L)));
            for (int j=0;j<16;j++) {
                assertEquals(i==j,AyuNotificationIds.belongsTo(i,AyuNotificationIds.dialog(j,-1000123456789L)));
                assertEquals(i==j,AyuNotificationIds.belongsTo(i,AyuNotificationIds.stories(j)));
            }
            assertFalse(AyuNotificationIds.belongsTo(i,1));
        }
    }
}
