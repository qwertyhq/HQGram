/*
 * PDF viewer inspired by exteraGram for Android.
 * Copyright @exteraGram, 2022-2026.
 * Licensed under the GNU GPL v. 3 or later.
 * Изменено для HQGram.
 */
package com.radolyn.ayugram.pdf;

import android.app.Service;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.pdf.PdfRenderer;
import android.os.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;

/** Runs with an isolated UID. Receives only a read-only document descriptor and output pipes. */
public final class PdfService extends Service {
    static final String DESCRIPTOR="com.radolyn.ayugram.pdf.Renderer";
    static final int OPEN=IBinder.FIRST_CALL_TRANSACTION,RENDER=OPEN+1,TEXT=OPEN+2;
    private final java.util.Map<String,Engine> engines=new java.util.HashMap<>();

    /** ApplicationLoader calls this before initializing accounts or native libraries on API 26–27. */
    public static boolean isPdfProcess() {
        if (Build.VERSION.SDK_INT>=28 && android.os.Process.isIsolated()) return true;
        try (InputStream in=new FileInputStream("/proc/self/cmdline")) {
            byte[] data=new byte[256];
            int n=in.read(data),end=0;
            while (end<Math.max(0,n) && data[end]!=0) end++;
            return new String(data,0,end,StandardCharsets.UTF_8).endsWith(":hq_pdf");
        } catch (IOException ignored) { return false; }
    }

    @Override public IBinder onBind(Intent intent) {
        String id=intent.getAction();
        Engine engine=new Engine();
        engines.put(id,engine);
        return engine;
    }
    @Override public boolean onUnbind(Intent intent) {
        Engine engine=engines.remove(intent.getAction());
        // Terminate a parser stuck in native code as soon as its last client goes away.
        if (engines.isEmpty()) android.os.Process.killProcess(android.os.Process.myPid());
        else if (engine!=null) engine.requestClose();
        return false;
    }
    @Override public void onDestroy() {
        for (Engine engine:engines.values()) engine.requestClose();
        engines.clear();
        super.onDestroy();
    }

    private static final class Engine extends Binder {
        private final ExecutorService queue=Executors.newSingleThreadExecutor();
        private PdfRenderer renderer;
        private volatile boolean closed;
        Engine() { attachInterface(null,DESCRIPTOR); }
        @Override protected boolean onTransact(int code,Parcel input,Parcel reply,int flags) throws RemoteException {
            if (code==INTERFACE_TRANSACTION) { reply.writeString(DESCRIPTOR);return true; }
            input.enforceInterface(DESCRIPTOR);
            if (code==OPEN) {
                ParcelFileDescriptor fd=input.readParcelable(ParcelFileDescriptor.class.getClassLoader());
                int count=-1;
                synchronized (this) {
                    try {
                        if (closed || renderer!=null || fd==null || !PdfPolicy.file(fd.getStatSize())) throw new IOException();
                        renderer=new PdfRenderer(fd);
                        fd=null;
                        count=renderer.getPageCount();
                        if (!PdfPolicy.count(count)) throw new IOException();
                    } catch (IOException|RuntimeException|OutOfMemoryError malformed) {
                        closeDocument();
                        count=-1;
                    } finally { closeFd(fd); }
                }
                reply.writeNoException();reply.writeInt(count);
                return true;
            }
            if (code==RENDER || code==TEXT) {
                int page=input.readInt();
                int width=input.readInt();
                ParcelFileDescriptor output=input.readParcelable(ParcelFileDescriptor.class.getClassLoader());
                if (output==null || page<0 || width<=0 || width>PdfPolicy.MAX_SIDE) { closeFd(output);throw new SecurityException(); }
                try { queue.execute(()->work(code,page,width,output)); }
                catch (RejectedExecutionException closed) { closeFd(output); }
                reply.writeNoException();
                return true;
            }
            return super.onTransact(code,input,reply,flags);
        }
        private void work(int code,int index,int target,ParcelFileDescriptor output) {
            try (OutputStream out=new ParcelFileDescriptor.AutoCloseOutputStream(output)) {
                synchronized (this) {
                    if (closed || renderer==null || index>=renderer.getPageCount()) return;
                    try (PdfRenderer.Page page=renderer.openPage(index)) {
                        if (code==TEXT) {
                            if (Build.VERSION.SDK_INT<35) return;
                            out.write(TextApi35.read(page).getBytes(StandardCharsets.UTF_8));
                            return;
                        }
                        int[] size=PdfPolicy.size(page.getWidth(),page.getHeight(),target);
                        Bitmap bitmap=Bitmap.createBitmap(size[0],size[1],Bitmap.Config.ARGB_8888);
                        try {
                            bitmap.eraseColor(Color.WHITE);
                            Matrix matrix=new Matrix();
                            matrix.setScale(size[0]/(float)page.getWidth(),size[1]/(float)page.getHeight());
                            page.render(bitmap,null,matrix,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                            int bytes=Math.multiplyExact(Math.multiplyExact(size[0],size[1]),4);
                            if (bitmap.getByteCount()!=bytes) throw new IOException();
                            java.nio.ByteBuffer pixels=java.nio.ByteBuffer.allocate(bytes);
                            bitmap.copyPixelsToBuffer(pixels);
                            DataOutputStream data=new DataOutputStream(out);
                            data.writeInt(size[0]);data.writeInt(size[1]);
                            data.write(pixels.array());
                        } finally { bitmap.recycle(); }
                    }
                }
            } catch (IOException|RuntimeException|OutOfMemoryError malformed) { /* A closed pipe reports failure to the client. */ }
        }
        void requestClose() {
            closed=true;
            try { queue.execute(()->{ synchronized (this) { closeDocument(); } }); }
            catch (RejectedExecutionException ignored) {}
            queue.shutdown();
        }
        private void closeDocument() {
            if (renderer!=null) try { renderer.close(); } catch (RuntimeException ignored) {}
            renderer=null;
        }
    }
    @android.annotation.TargetApi(35)
    private static final class TextApi35 {
        static String read(PdfRenderer.Page page) {
            StringBuilder value=new StringBuilder();
            for (android.graphics.pdf.content.PdfPageTextContent part:page.getTextContents()) {
                if (value.length()>PdfPolicy.MAX_TEXT) break;
                value.append(part.getText()).append('\n');
            }
            return PdfPolicy.text(value.toString());
        }
    }
    private static void closeFd(ParcelFileDescriptor fd) { if (fd!=null) try { fd.close(); } catch (IOException ignored) {} }
}
