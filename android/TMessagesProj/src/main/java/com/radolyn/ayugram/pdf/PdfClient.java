/*
 * PDF viewer inspired by exteraGram for Android.
 * Copyright @exteraGram, 2022-2026.
 * Licensed under the GNU GPL v. 3 or later.
 * Изменено для HQGram.
 */
package com.radolyn.ayugram.pdf;

import android.content.*;
import android.graphics.Bitmap;
import android.os.*;
import java.io.*;
import java.nio.charset.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** The parser's process sees no path, account, file provider URI or app context. */
final class PdfClient implements AutoCloseable,ServiceConnection {
    interface Listener { void opened(int count); void failed(); }
    private final Context context;
    private final File file;
    private final Listener listener;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final ExecutorService queue=Executors.newSingleThreadExecutor();
    private volatile IBinder binder;
    private volatile boolean closed;
    private volatile ParcelFileDescriptor active;
    private boolean bound;
    private final Runnable timeout=this::failure;

    PdfClient(Context context,File file,Listener listener) {
        this.context=context.getApplicationContext();this.file=file;this.listener=listener;
    }
    void start() {
        ui.postDelayed(timeout,20000);
        try {
            bound=context.bindService(new Intent(context,PdfService.class).setAction(java.util.UUID.randomUUID().toString()),this,Context.BIND_AUTO_CREATE);
            if (!bound) failure();
        } catch (RuntimeException unavailable) { failure(); }
    }
    @Override public void onServiceConnected(ComponentName name,IBinder service) {
        if (closed) return;
        binder=service;
        try { service.linkToDeath(()->ui.post(this::failure),0); }
        catch (RemoteException dead) { failure();return; }
        queue.execute(()->{
            int pages=-1;
            try (ParcelFileDescriptor fd=ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY)) {
                if (!PdfPolicy.file(fd.getStatSize())) throw new IOException();
                Parcel input=Parcel.obtain(),reply=Parcel.obtain();
                try {
                    input.writeInterfaceToken(PdfService.DESCRIPTOR);input.writeParcelable(fd,0);
                    if (!service.transact(PdfService.OPEN,input,reply,0)) throw new IOException();
                    reply.readException();pages=reply.readInt();
                } finally { input.recycle();reply.recycle(); }
            } catch (IOException|RemoteException|RuntimeException ignored) {}
            int count=pages;
            ui.post(()->{ if (closed) return;ui.removeCallbacks(timeout);if (PdfPolicy.count(count)) listener.opened(count);else failure(); });
        });
    }
    @Override public void onServiceDisconnected(ComponentName name) { failure(); }
    @Override public void onBindingDied(ComponentName name) { failure(); }
    @Override public void onNullBinding(ComponentName name) { failure(); }

    void render(int page,int width,Consumer<Bitmap> done) {
        request(PdfService.RENDER,page,Math.max(1,Math.min(PdfPolicy.MAX_SIDE,width)),bytes->{
            Bitmap image=null;
            if (bytes!=null) try {
                if (bytes.length<8) throw new IllegalArgumentException();
                java.nio.ByteBuffer pixels=java.nio.ByteBuffer.wrap(bytes);
                int w=pixels.getInt(),h=pixels.getInt();
                if (!PdfPolicy.frame(w,h,bytes.length)) throw new IllegalArgumentException();
                image=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
                try { image.copyPixelsFromBuffer(pixels); }
                catch (RuntimeException invalid) { image.recycle();image=null; }
            } catch (RuntimeException|OutOfMemoryError malformed) { if (image!=null) image.recycle();image=null; }
            Bitmap result=image;
            ui.post(()->{ if (closed) { if (result!=null) result.recycle();return; } done.accept(result); });
        });
    }
    void text(int page,Consumer<String> done) {
        request(PdfService.TEXT,page,1,bytes->{
            String result=bytes==null?null:new String(bytes,StandardCharsets.UTF_8);
            ui.post(()->{if (!closed) done.accept(result==null?null:PdfPolicy.text(result));});
        });
    }
    private void request(int code,int page,int width,Consumer<byte[]> done) {
        if (closed || binder==null) return;
        ui.postDelayed(timeout,20000);
        queue.execute(()->{
            byte[] bytes=null;
            try {
                ParcelFileDescriptor[] pipe=ParcelFileDescriptor.createPipe();
                active=pipe[0];
                try (ParcelFileDescriptor read=pipe[0];ParcelFileDescriptor write=pipe[1]) {
                    Parcel input=Parcel.obtain(),reply=Parcel.obtain();
                    try {
                        input.writeInterfaceToken(PdfService.DESCRIPTOR);input.writeInt(page);input.writeInt(width);input.writeParcelable(write,0);
                        IBinder service=binder;
                        if (service==null || !service.transact(code,input,reply,0)) throw new IOException();
                        reply.readException();
                    } finally { input.recycle();reply.recycle(); }
                    write.close();
                    try (InputStream in=new ParcelFileDescriptor.AutoCloseInputStream(read);ByteArrayOutputStream out=new ByteArrayOutputStream()) {
                        int limit=code==PdfService.TEXT?PdfPolicy.MAX_TEXT*4:PdfPolicy.MAX_IMAGE;
                        byte[] buffer=new byte[16384];
                        for (int n;(n=in.read(buffer))!=-1;) {
                            if (closed || out.size()>limit-n) throw new IOException();
                            out.write(buffer,0,n);
                        }
                        bytes=out.toByteArray();
                    }
                } finally { active=null; }
            } catch (IOException|RemoteException|RuntimeException|OutOfMemoryError ignored) {}
            ui.removeCallbacks(timeout);
            if (!closed) done.accept(bytes);
        });
    }
    private void failure() {
        if (Looper.myLooper()!=Looper.getMainLooper()) { ui.post(this::failure);return; }
        if (closed) return;
        close();listener.failed();
    }
    @Override public void close() {
        if (closed) return;
        closed=true;
        ui.removeCallbacks(timeout);
        binder=null;
        ParcelFileDescriptor pipe=active;
        if (pipe!=null) try { pipe.close(); } catch (IOException ignored) {}
        queue.shutdownNow();
        if (bound) {
            bound=false;
            try { context.unbindService(this); } catch (RuntimeException ignored) {}
        }
    }
}
