/*
 * PDF viewer inspired by exteraGram for Android.
 * Copyright @exteraGram, 2022-2026.
 * Licensed under the GNU GPL v. 3 or later.
 * Изменено для HQGram.
 */
package com.radolyn.ayugram.pdf;

/** Limits are applied before allocation and again at the process boundary. */
public final class PdfPolicy {
    static final int MAX_SIDE=3072,MAX_PIXELS=4*1024*1024,MAX_PAGES=10000,MAX_TEXT=60000;
    static final int MAX_IMAGE=20*1024*1024;
    static final long MAX_FILE=256L*1024*1024;
    private PdfPolicy() {}
    static boolean file(long bytes) { return bytes>0 && bytes<=MAX_FILE; }
    static boolean count(int pages) { return pages>0 && pages<=MAX_PAGES; }
    static boolean bitmap(int width,int height) {
        return width>0 && height>0 && width<=MAX_SIDE && height<=MAX_SIDE && (long)width*height<=MAX_PIXELS;
    }
    static boolean frame(int width,int height,int bytes) {
        return bitmap(width,height) && bytes==(long)width*height*4+8;
    }
    static int[] size(int width,int height,int target) {
        if (width<=0 || height<=0 || width>50000 || height>50000 || target<=0) throw new IllegalArgumentException();
        double scale=Math.min(Math.min(target/(double)width,MAX_SIDE/(double)Math.max(width,height)),Math.sqrt(MAX_PIXELS/((double)width*height)));
        int w=Math.max(1,(int)Math.floor(width*scale)),h=Math.max(1,(int)Math.floor(height*scale));
        if (!bitmap(w,h)) throw new IllegalArgumentException();
        return new int[]{w,h};
    }
    static int page(String text,int count) {
        if (!text.matches("[1-9][0-9]{0,4}")) throw new IllegalArgumentException();
        int page=Integer.parseInt(text);
        if (!count(count) || page>count) throw new IllegalArgumentException();
        return page-1;
    }
    static boolean copy(boolean supported,boolean secret,boolean locked,boolean noforwards,boolean gone) {
        return supported && !secret && !locked && !noforwards && !gone;
    }
    static String text(String text) { return text.length()>MAX_TEXT?text.substring(0,MAX_TEXT):text; }
}
