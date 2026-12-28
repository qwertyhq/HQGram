/* HQGram archive stress probe, GNU GPL version 3 or later. */
package com.radolyn.ayugram.database;

import android.content.Context;
import android.os.Build;
import android.os.SystemClock;
import android.system.Os;
import com.radolyn.ayugram.media.AyuMediaStore;
import com.radolyn.ayugram.messages.AyuMessagesController;
import org.telegram.messenger.MessagesStorage;
import org.telegram.tgnet.SerializedData;
import org.telegram.tgnet.TLRPC;

import java.io.*;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Same-signature emulator instrumentation. A negative fixture user cannot collide with Telegram IDs. */
public final class AyuMediaBurstTest {
    private static final int COUNT = 5000;
    private static final long USER = -91874300;
    private static final File FDS = new File("/proc/self/fd");

    private static MessageSnapshot document(int id) {
        TLRPC.TL_message message = new TLRPC.TL_message();
        message.id = id;
        message.date = 100;
        message.message = "burst";
        message.peer_id = new TLRPC.TL_peerUser();
        message.peer_id.user_id = 7;
        message.flags |= 512;
        TLRPC.TL_messageMediaDocument media = new TLRPC.TL_messageMediaDocument();
        media.flags = 1;
        TLRPC.TL_document doc = new TLRPC.TL_document();
        doc.id = id;
        doc.dc_id = 4;
        doc.mime_type = "video/mp4";
        doc.file_reference = new byte[0];
        doc.size = 4096;
        media.document = doc;
        message.media = media;
        MessageSnapshot row = new MessageSnapshot();
        row.userId = USER;
        row.dialogId = 7;
        row.messageId = id;
        SerializedData data = new SerializedData();
        message.serializeToStream(data);
        row.data = data.toByteArray();
        data.cleanup();
        return row;
    }

    private static byte[] bytes(int id) {
        byte[] bytes = new byte[4096];
        Arrays.fill(bytes, (byte) id);
        bytes[0] = (byte) (id >> 8);
        return bytes;
    }

    public static String run(Context context) throws Exception {
        if (!Build.HARDWARE.contains("ranchu") && !Build.HARDWARE.contains("goldfish")) throw new AssertionError("emulator only");
        File dir = new File(context.getFilesDir(), "ayu-attachments/" + USER);
        AyuDatabase db = AyuDatabase.getInstance();
        if (!db.messages().accountRows(USER, 0, 1).isEmpty() || !dir.mkdirs()) throw new AssertionError("fixture already exists");
        ExecutorService worker = Executors.newSingleThreadExecutor();
        AyuMediaStore store = new AyuMediaStore();
        Method commit = AyuMessagesController.class.getDeclaredMethod("commitMedia", File.class, File.class);
        commit.setAccessible(true);
        AtomicInteger active = new AtomicInteger(), peak = new AtomicInteger(), inline = new AtomicInteger();
        MessagesStorage storage = MessagesStorage.getInstance(0);
        File source = new File(dir, "cache");
        FutureTask<Void> job = new FutureTask<>(() -> {
            for (int id = 1; id <= COUNT; id++) {
                Files.write(source.toPath(), bytes(id));
                File destination = new File(dir, "4_" + id + ".mp4");
                if (!db.storeSnapshot(document(id))) throw new AssertionError("insert " + id);
                AyuMediaStore.Result result = store.capture(source, destination, file -> new FileInputStream(file) {
                    boolean closed;
                    { peak.accumulateAndGet(active.incrementAndGet(), Math::max); }
                    @Override public synchronized void close() throws IOException {
                        if (!closed) { closed = true; active.decrementAndGet(); }
                        super.close();
                    }
                }, (src, dst) -> Os.link(src.getPath(), dst.getPath()), worker,
                        (tmp, dst) -> (boolean) commit.invoke(null, tmp, dst));
                if (result == AyuMediaStore.Result.COPIED) inline.incrementAndGet();
                if (!source.delete()) throw new AssertionError("unlink " + id);
            }
            return null;
        });
        try {
            int baseline = FDS.list().length, high = baseline;
            long start = SystemClock.elapsedRealtime();
            storage.getStorageQueue().postRunnable(job);
            while (!job.isDone()) {
                high = Math.max(high, FDS.list().length);
                Thread.sleep(5);
            }
            job.get();
            worker.shutdown();
            if (!worker.awaitTermination(90, TimeUnit.SECONDS)) throw new AssertionError("worker timeout");
            long elapsed = SystemClock.elapsedRealtime() - start;
            if (peak.get() > 25 || active.get() != 0) throw new AssertionError("input descriptor bound");
            for (int id = 1; id <= COUNT; id++) {
                File file = new File(dir, "4_" + id + ".mp4");
                if (!Arrays.equals(bytes(id), Files.readAllBytes(file.toPath()))) throw new AssertionError("bytes " + id);
            }
            return COUNT + " files verified, ms=" + elapsed + ", input peak=" + peak + ", inline=" + inline
                    + ", sampled process FDs baseline=" + baseline + ", peak=" + high;
        } finally {
            worker.shutdownNow();
            db.messages().removeAccount(USER);
            for (File file : dir.listFiles()) file.delete();
            dir.delete();
        }
    }
}
