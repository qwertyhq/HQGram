package com.radolyn.ayugram.typing;

import java.util.HashMap;

final class TypingClock {
    private final HashMap<String,Long> next = new HashMap<>();

    synchronized boolean allow(long user,long dialog,long now) {
        next.values().removeIf(t -> t <= now);
        return next.putIfAbsent(user+"/"+dialog,now+5000) == null;
    }

    static boolean capacity(int count,boolean replacing) { return count < 3 || replacing; }
    static long end(long now,int index) { return index == 2 ? Long.MAX_VALUE : now+(index == 0 ? 900000 : 3600000); }
}