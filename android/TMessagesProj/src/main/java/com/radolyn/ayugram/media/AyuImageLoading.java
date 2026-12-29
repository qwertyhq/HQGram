/* Image loading fixes adapted for HQGram, GNU GPL version 3 or later.
 * Изменено для HQGram.
 */
package com.radolyn.ayugram.media;

import java.util.ArrayList;
import java.util.function.Consumer;

/** Shared synchronization for receiver queues and bounded retention of decode scratch buffers. */
public final class AyuImageLoading {
    private static final long MAX_RETAINED=50L*1024*1024;
    private AyuImageLoading() {}

    public static void add(ArrayList<Runnable> operations,Runnable task) {
        synchronized (operations) {
            operations.add(task);
        }
    }

    public static void cancel(ArrayList<Runnable> operations,Consumer<Runnable> cancel) {
        synchronized (operations) {
            for (Runnable operation:operations) if (operation!=null) cancel.accept(operation);
            operations.clear();
        }
    }

    /** Large images may use a temporary buffer, but it must not stay on a long-lived decode thread. */
    public static boolean retain(long length) {
        return length>=0 && length<MAX_RETAINED;
    }

    public static byte[] buffer(ThreadLocal<byte[]> local,int length) {
        if (length<0) throw new IllegalArgumentException("negative buffer length");
        byte[] bytes=local.get();
        if (bytes!=null && !retain(bytes.length)) {
            local.remove();
            bytes=null;
        }
        if (bytes==null || bytes.length<length) {
            bytes=new byte[length];
            if (retain(length)) local.set(bytes);
        }
        return bytes;
    }
}
