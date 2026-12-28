package com.radolyn.ayugram.ui;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class AyuChatListStatusPolicyTest {
    @Test
    public void ghostReplacesAllOtherStatusesWhenEnabledAndVisible() {
        for (boolean emoji : new boolean[]{false, true}) {
            for (boolean premium : new boolean[]{false, true}) {
                assertEquals(AyuChatListStatusPolicy.Status.GHOST,
                        AyuChatListStatusPolicy.select(true, true, emoji, premium));
            }
        }
    }

    @Test
    public void disablingGhostRestoresEmoji() {
        for (boolean display : new boolean[]{false, true}) {
            for (boolean premium : new boolean[]{false, true}) {
                assertEquals(AyuChatListStatusPolicy.Status.EMOJI,
                        AyuChatListStatusPolicy.select(false, display, true, premium));
            }
        }
    }

    @Test
    public void hidingGhostIndicatorKeepsEmojiVisible() {
        assertEquals(AyuChatListStatusPolicy.Status.EMOJI,
                AyuChatListStatusPolicy.select(true, false, true, true));
        assertEquals(AyuChatListStatusPolicy.Status.EMOJI,
                AyuChatListStatusPolicy.select(true, false, true, false));
    }

    @Test
    public void premiumAndEmptyStatusesRemainWhenGhostIsAbsent() {
        for (boolean[] ghost : new boolean[][]{{false, false}, {false, true}, {true, false}}) {
            assertEquals(AyuChatListStatusPolicy.Status.PREMIUM,
                    AyuChatListStatusPolicy.select(ghost[0], ghost[1], false, true));
            assertEquals(AyuChatListStatusPolicy.Status.NONE,
                    AyuChatListStatusPolicy.select(ghost[0], ghost[1], false, false));
        }
    }
}
