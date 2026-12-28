/* HQGram archive quota, GNU GPL version 3 or later. */
package com.radolyn.ayugram.messages;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** One account's published files. Callers serialize mutations with snapshot publication. */
final class AyuArchiveLimit {
    private final Map<String, Long> sizes = new HashMap<>();
    private long bytes;

    static boolean accepts(long length, long limit) {
        return limit == 0 || length <= limit;
    }

    long bytes() { return bytes; }

    void publish(String name, long size) {
        remove(name);
        sizes.put(name, size);
        bytes += size;
    }

    void remove(String name) {
        Long previous = sizes.remove(name);
        if (previous != null) bytes -= previous;
    }

    long freed(List<String> names) {
        long sum = 0;
        for (String name : names) sum += sizes.get(name);
        return sum;
    }

    List<String> plan(long database, long limit, Map<String, Long> newest, Predicate<String> pending) {
        ArrayList<String> candidates = new ArrayList<>();
        long total = bytes + database;
        if (limit <= 0 || total <= limit) return candidates;
        for (String name : sizes.keySet()) {
            if (!pending.test(name)) candidates.add(name);
            // A post-transfer check will remove this file. Do not evict other files on its behalf.
            else if (sizes.get(name) > limit) total -= sizes.get(name);
        }
        if (total <= limit) return java.util.Collections.emptyList();
        candidates.sort(Comparator.comparingInt((String name) -> sizes.get(name) > limit ? 0 : 1)
                .thenComparingLong(name -> newest.getOrDefault(name, Long.MIN_VALUE))
                .thenComparing(Comparator.naturalOrder()));
        int count = 0;
        while (count < candidates.size() && total > limit * 95 / 100) {
            total -= sizes.get(candidates.get(count++));
        }
        return candidates.subList(0, count);
    }
}
