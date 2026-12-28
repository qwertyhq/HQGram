package com.radolyn.ayugram.ui;

/** Limits the manual history-read menu to contexts with a supported request boundary. */
public final class AyuChatMenuPolicy {
    private AyuChatMenuPolicy() {}

    public static boolean canReadUntil(boolean regularChat, boolean thread, boolean topic, boolean eligibleMessage) {
        return regularChat && !thread && !topic && eligibleMessage;
    }
}
