package com.radolyn.ayugram.ai;

import android.graphics.*;
import com.google.gson.*;
import org.telegram.messenger.*;
import org.telegram.tgnet.TLRPC;
import java.io.*;
import java.util.Base64;
import java.util.function.Consumer;

final class PhotoInput implements NotificationCenter.NotificationCenterDelegate {
    private final ChatHistory history;
    private final FileLoader loader;
    private final NotificationCenter events;
    private TLRPC.PhotoSize size;
    private String name;
    private boolean owned;
    private Consumer<File> done;

    PhotoInput(ChatHistory history) {
        this.history=history;
        loader=history.host.getFileLoader();
        events=history.host.getNotificationCenter();
    }

    void load(Consumer<File> callback) {
        done=callback;
        size=FileLoader.getClosestPhotoSizeWithSize(history.photo.sizes,1600,false,null,true);
        if (size==null) { callback.accept(null); return; }
        File file=loader.getPathToAttach(size);
        if (!file.isFile()) file=loader.getPathToAttach(size,true);
        if (file.isFile()) { callback.accept(file); return; }
        name=FileLoader.getAttachFileName(size);
        owned=!loader.isLoadingFile(name);
        events.addObserver(this,NotificationCenter.fileLoaded);
        events.addObserver(this,NotificationCenter.fileLoadFailed);
        loader.loadFile(ImageLocation.getForPhoto(size,history.photo),history.selected,null,FileLoader.PRIORITY_NORMAL,0);
    }

    void cancel() {
        events.removeObserver(this,NotificationCenter.fileLoaded);
        events.removeObserver(this,NotificationCenter.fileLoadFailed);
        done=null;
        if (owned) loader.cancelLoadFile(size);
        owned=false;
    }

    @Override public void didReceivedNotification(int id,int account,Object... args) {
        if (done==null || account!=history.account || !name.equals(args[0])) return;
        Consumer<File> callback=done;
        owned=false;
        cancel();
        callback.accept(id==NotificationCenter.fileLoaded && args.length>1 && args[1] instanceof File f?f:null);
    }

    static byte[] jpeg(File file) throws IOException {
        BitmapFactory.Options options=new BitmapFactory.Options();
        options.inJustDecodeBounds=true;
        BitmapFactory.decodeFile(file.getPath(),options);
        int edge=Math.max(options.outWidth,options.outHeight);
        if (edge<=0) throw new IOException();
        options.inJustDecodeBounds=false;
        options.inSampleSize=1;
        while (edge/options.inSampleSize>=3200) options.inSampleSize*=2;
        return jpeg(BitmapFactory.decodeFile(file.getPath(),options));
    }

    /** Selected photos are decoded and re-encoded in memory, without keeping EXIF. */
    static byte[] jpeg(byte[] source) throws IOException {
        BitmapFactory.Options options=new BitmapFactory.Options();
        options.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(source,0,source.length,options);
        int edge=Math.max(options.outWidth,options.outHeight);
        if (edge<=0) throw new IOException();
        options.inJustDecodeBounds=false;
        options.inSampleSize=1;
        while (edge/options.inSampleSize>=3200) options.inSampleSize*=2;
        return jpeg(BitmapFactory.decodeByteArray(source,0,source.length,options));
    }

    private static byte[] jpeg(Bitmap bitmap) throws IOException {
        if (bitmap==null) throw new IOException();
        try {
            float ratio=1600f/Math.max(bitmap.getWidth(),bitmap.getHeight());
            if (ratio<1) {
                Bitmap scaled=Bitmap.createScaledBitmap(bitmap,Math.max(1,Math.round(bitmap.getWidth()*ratio)),
                    Math.max(1,Math.round(bitmap.getHeight()*ratio)),true);
                if (scaled!=bitmap) bitmap.recycle();
                bitmap=scaled;
            }
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            for (int quality=90;quality>=30;quality-=10) {
                bytes.reset();
                if (bitmap.compress(Bitmap.CompressFormat.JPEG,quality,bytes) && bytes.size()<=2*1024*1024)
                    return bytes.toByteArray();
            }
            throw new IOException();
        } finally { bitmap.recycle(); }
    }

    static void attach(JsonArray input, File file) throws IOException {
        JsonObject user=input.get(0).getAsJsonObject();
        JsonArray content=new JsonArray();
        JsonObject text=new JsonObject(), image=new JsonObject();
        text.addProperty("type","input_text");
        text.add("text",user.get("content"));
        image.addProperty("type","input_image");
        image.addProperty("image_url","data:image/jpeg;base64,"+Base64.getEncoder().encodeToString(jpeg(file)));
        content.add(text);
        content.add(image);
        user.add("content",content);
    }
}
