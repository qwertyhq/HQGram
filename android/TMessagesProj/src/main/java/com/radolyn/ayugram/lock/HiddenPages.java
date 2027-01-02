package com.radolyn.ayugram.lock;

import org.telegram.tgnet.TLRPC;
import java.util.List;

/**
 * Paging of a server search whose answers lose the messages of closed chats. The next page starts after the last
 * message of the answer, shown or not. A page with nothing to show is followed by the next one at once, but only
 * a few times in a row: then the search waits until the list is scrolled again.
 */
public final class HiddenPages {
    static final int LIMIT = 5;
    private TLRPC.Message last;
    private int empty;
    private boolean stopped;

    public void reset() {
        last = null;
        empty = 0;
        stopped = false;
    }

    /** Where the next page starts, null for the first one. */
    public TLRPC.Message last() { return last; }

    /** The limit was reached, and the server still has more. */
    public boolean stopped() { return stopped; }

    /**
     * @param shown how many messages of the answer were added to the list
     * @param hidden how many were left out because their chat is closed
     * @return whether to ask for the next page right away
     */
    public boolean next(List<? extends TLRPC.Message> answer, int shown, int hidden, boolean hasMore) {
        if (!answer.isEmpty()) last = answer.get(answer.size() - 1);
        stopped = false;
        if (shown > 0 || hidden == 0 || !hasMore) {
            empty = 0;
            return false;
        }
        if (++empty < LIMIT) return true;
        empty = 0;
        stopped = true;
        return false;
    }
}
