/*
 * AyuGram history merge, adapted from NagramXF's AyuHistoryHook.
 * Licensed under GNU GPL version 3 or later.
 */
package com.radolyn.ayugram.messages;

import java.util.ArrayList;
import java.util.function.ToIntFunction;

public final class AyuHistoryMerge {
    private AyuHistoryMerge() {}

    /** Keeps pending local messages in display order while inserting archived server messages. */
    public static <T> void mergeInjected(ArrayList<T> messages, ArrayList<T> injected, boolean encrypted,
            ToIntFunction<T> id, ToIntFunction<T> date) {
        if (encrypted) {
            messages.addAll(injected);
            messages.sort((a, b) -> Integer.compare(id.applyAsInt(a), id.applyAsInt(b)));
            return;
        }
        if (injected.isEmpty()) return;
        injected.sort((a, b) -> Integer.compare(id.applyAsInt(b), id.applyAsInt(a)));
        ArrayList<T> loaded = new ArrayList<>(messages);
        int[] remainingMaxId = new int[loaded.size() + 1];
        for (int i = loaded.size() - 1; i >= 0; i--) {
            remainingMaxId[i] = Math.max(id.applyAsInt(loaded.get(i)), remainingMaxId[i + 1]);
        }
        messages.clear();
        int next = 0;
        for (int i = 0; i < loaded.size(); i++) {
            T message = loaded.get(i);
            while (next < injected.size() && (id.applyAsInt(message) > 0
                    ? id.applyAsInt(injected.get(next)) > id.applyAsInt(message)
                    : date.applyAsInt(injected.get(next)) > date.applyAsInt(message))) {
                T candidate = injected.get(next);
                if (id.applyAsInt(message) <= 0 && id.applyAsInt(candidate) > 0 && id.applyAsInt(candidate) <= remainingMaxId[i]) break;
                messages.add(injected.get(next++));
            }
            messages.add(message);
        }
        while (next < injected.size()) messages.add(injected.get(next++));
    }
}
