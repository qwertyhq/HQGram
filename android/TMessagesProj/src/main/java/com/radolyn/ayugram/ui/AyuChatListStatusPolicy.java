package com.radolyn.ayugram.ui;

/** Chooses the single title status while retaining Telegram's normal priority. */
public final class AyuChatListStatusPolicy {
    public enum Status { GHOST, EMOJI, PREMIUM, NONE }

    private AyuChatListStatusPolicy() {}

    public static Status select(boolean ghostEnabled, boolean displayGhost,
                                boolean hasEmojiStatus, boolean premium) {
        if (ghostEnabled && displayGhost) return Status.GHOST;
        if (hasEmojiStatus) return Status.EMOJI;
        if (premium) return Status.PREMIUM;
        return Status.NONE;
    }
}
