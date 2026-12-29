package com.radolyn.ayugram.quick;

/** Pure boundaries for the optional hold-and-slide shortcut. */
public final class QuickGesture {
    private QuickGesture() {}
    public static boolean starts(long held,long threshold,float distance,float slop,boolean allowed) {
        return allowed && held>=threshold && distance>=slop;
    }
    public static boolean allowed(boolean enabled,boolean secret,boolean protectedChat,boolean noForwards,
                                  boolean editing,boolean recording,boolean writable) {
        return enabled && !secret && !protectedChat && !noForwards && !editing && !recording && writable;
    }
    public static int tile(float x,float y,int count,int size,int gap) {
        if(x<0 || y<0 || y>=size || count<=0 || size<=0 || gap<0) return -1;
        int column=(int)(x/(size+gap));
        return column<count && x-column*(size+gap)<size?column:-1;
    }
    public static int release(boolean cancelled,int hovered) { return cancelled?-1:hovered; }
}
