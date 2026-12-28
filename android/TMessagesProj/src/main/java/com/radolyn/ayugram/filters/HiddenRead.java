package com.radolyn.ayugram.filters;

import java.util.List;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

public final class HiddenRead {
    private HiddenRead() {}

    // Telegram stores newest first. The visible bound already includes the whole visible album.
    public static <T> int extend(List<T> rows, int visible, boolean bottom, boolean reveal,
                                 ToIntFunction<T> id, Predicate<T> unread,
                                 Predicate<T> hiddenPeer, Predicate<T> filtered) {
        boolean onlyHidden = visible == Integer.MIN_VALUE;
        if (onlyHidden && !bottom) return visible;
        int result = visible;
        for (T row : rows) {
            int value = id.applyAsInt(row);
            if (value <= 0) continue;
            if (value <= visible || onlyHidden && !unread.test(row)) break;
            if ((!reveal && hiddenPeer.test(row)) || filtered.test(row)) {
                result = Math.max(result, value);
            } else {
                if (onlyHidden) return visible;
                result = visible;
            }
        }
        return result;
    }
}
