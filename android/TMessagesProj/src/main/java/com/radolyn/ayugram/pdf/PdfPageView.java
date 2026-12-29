/*
 * PDF viewer inspired by exteraGram for Android.
 * Copyright @exteraGram, 2022-2026.
 * Licensed under the GNU GPL v. 3 or later.
 * Изменено для HQGram.
 */
package com.radolyn.ayugram.pdf;

import android.content.Context;
import android.graphics.*;
import android.view.*;

/** One bounded page bitmap, with a viewport preserved across changes of the pane width. */
final class PdfPageView extends View {
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
    private final ScaleGestureDetector pinch;
    private final GestureDetector gestures;
    private Bitmap bitmap;
    private float zoom=1,panX,panY;
    private final RectF rect=new RectF();
    PdfPageView(Context context) {
        super(context);
        setFocusable(true);
        setContentDescription(org.telegram.messenger.LocaleController.getString(org.telegram.messenger.R.string.HqPdfPage));
        pinch=new ScaleGestureDetector(context,new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector detector) {
                zoom=Math.max(1,Math.min(5,zoom*detector.getScaleFactor()));
                clamp();invalidate();return true;
            }
        });
        gestures=new GestureDetector(context,new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onDoubleTap(MotionEvent e) {
                zoom=zoom>1?1:2.5f;
                if (zoom==1) panX=panY=0;
                clamp();invalidate();return true;
            }
            @Override public boolean onScroll(MotionEvent down,MotionEvent now,float dx,float dy) {
                if (pinch.isInProgress()) return true;
                panX-=dx/Math.max(1,getWidth());panY-=dy/Math.max(1,getHeight());
                clamp();invalidate();return true;
            }
        });
    }
    void bitmap(Bitmap value,boolean reset) {
        bitmap=value;
        if (reset) { zoom=1;panX=panY=0; }
        clamp();invalidate();
    }
    float[] position() { return new float[]{zoom,panX,panY}; }
    void position(float[] value) {
        if (value==null || value.length!=3) return;
        zoom=value[0];panX=value[1];panY=value[2];clamp();invalidate();
    }
    private void bounds() {
        if (bitmap==null || bitmap.isRecycled()) { rect.setEmpty();return; }
        float fit=Math.min((getWidth()-16f)/bitmap.getWidth(),(getHeight()-16f)/bitmap.getHeight());
        float w=bitmap.getWidth()*Math.max(0,fit)*zoom,h=bitmap.getHeight()*Math.max(0,fit)*zoom;
        float x=(getWidth()-w)/2+panX*getWidth(),y=(getHeight()-h)/2+panY*getHeight();
        rect.set(x,y,x+w,y+h);
    }
    private void clamp() {
        bounds();
        float maxX=Math.max(0,(rect.width()-getWidth())/2)/Math.max(1,getWidth());
        float maxY=Math.max(0,(rect.height()-getHeight())/2)/Math.max(1,getHeight());
        panX=Math.max(-maxX,Math.min(maxX,panX));panY=Math.max(-maxY,Math.min(maxY,panY));
    }
    @Override protected void onSizeChanged(int w,int h,int oldw,int oldh) { clamp(); }
    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (bitmap==null || bitmap.isRecycled()) return;
        bounds();canvas.drawBitmap(bitmap,null,rect,paint);
    }
    @Override public boolean onTouchEvent(MotionEvent event) {
        if (getParent()!=null) getParent().requestDisallowInterceptTouchEvent(event.getPointerCount()>1 || zoom>1);
        pinch.onTouchEvent(event);gestures.onTouchEvent(event);
        if (event.getActionMasked()==MotionEvent.ACTION_UP) performClick();
        return true;
    }
    @Override public boolean performClick() { super.performClick();return true; }
}
