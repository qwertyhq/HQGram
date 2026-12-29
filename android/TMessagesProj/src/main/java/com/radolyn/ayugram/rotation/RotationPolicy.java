package com.radolyn.ayugram.rotation;

final class RotationPolicy {
    static final int RECEIVER_TIMEOUT_MS = 7500;
    static boolean valid(boolean active, boolean sameState, long owner, long currentOwner) {
        return active && sameState && owner != 0 && owner == currentOwner;
    }

    static final int[] intervals = {1800,3600,10800,21600,86400};
    static int interval(int index) { return intervals[Math.max(0,Math.min(index,intervals.length-1))]; }
    static long backoff(long interval,long wait) { return Math.max(wait,Math.min(2147483647L,2*interval)); }
    static long resume(long now,long due,long interval) { return due > now ? due : now+interval; }
    static int next(int last,int count,boolean shuffle,int random) {
        if (!shuffle || count <= 1) return (last+1)%count;
        if (last < 0 || last >= count) return random%count;
        int n = random%(count-1);
        return n >= last ? n+1 : n;
    }
    static boolean manual(String last,String value,String pending) {
        String now = plain(value);
        return !now.equals(plain(last)) && !now.equals(plain(pending));
    }
    /** Telegram trims the text, and that is not a change made by hand. */
    private static String plain(String value) { return value == null ? null : value.replaceAll("\\s+"," ").trim(); }
    /** The server or the network failed, the profile itself was not refused. */
    static boolean temporary(int code) { return code < 0 || code >= 500; }
}