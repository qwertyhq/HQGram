package com.radolyn.ayugram.ai;

/** Start requests belong to one visible composer and may survive only its permission dialog. */
final class VoiceGuard {
    private boolean pending;
    boolean request() { if (pending) return false; pending=true; return true; }
    boolean pending() { return pending; }
    boolean consume() { boolean value=pending; pending=false; return value; }
    void cancel() { pending=false; }
    void pause(boolean permissionDialog) { if (!permissionDialog) cancel(); }
    static boolean interrupted(boolean locked,boolean call,boolean recording,boolean screenOn,long started,long now) {
        return locked || call || recording || !screenOn || now-started>=600000;
    }
}
