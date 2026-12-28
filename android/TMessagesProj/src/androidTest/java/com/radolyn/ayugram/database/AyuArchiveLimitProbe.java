/* HQGram archive upgrade probe, GNU GPL version 3 or later. */
package com.radolyn.ayugram.database;

import android.content.Context;
import android.os.Build;
import android.system.Os;
import com.radolyn.ayugram.messages.AyuMessagesController;
import org.telegram.messenger.FileLoader;
import org.telegram.tgnet.SerializedData;
import org.telegram.tgnet.TLRPC;

import java.io.File;
import java.io.RandomAccessFile;
import java.lang.reflect.Method;
import java.util.Collections;

/** Run seed on 74400, inspect after upgrade and cancel, then verify after applying 300 MiB. */
public final class AyuArchiveLimitProbe {
    public static final long USER = -91874500;
    private static final long MB = 1024L * 1024;
    private final File folder, sibling, source;
    private final AyuDatabase db;

    public AyuArchiveLimitProbe(Context context) {
        if (!Build.HARDWARE.contains("ranchu") && !Build.HARDWARE.contains("goldfish")) throw new AssertionError("emulator only");
        folder = new File(context.getFilesDir(), "ayu-attachments/" + USER);
        sibling = new File(folder.getParentFile(), Long.toString(USER - 1));
        source = new File(context.getCacheDir(), "ayu-limit-test-source");
        db = AyuDatabase.getInstance();
    }

    private static TLRPC.TL_document doc(int id) {
        TLRPC.TL_document document = new TLRPC.TL_document();
        document.id = id;
        document.dc_id = 4;
        document.mime_type = "video/mp4";
        document.file_reference = new byte[0];
        return document;
    }

    private File file(int id) { return new File(folder, FileLoader.getAttachFileName(doc(id))); }

    private void snapshot(int id, int media, long savedAt, int kind) {
        TLRPC.TL_message message = new TLRPC.TL_message();
        message.id = id;
        message.date = 100 - id;
        message.message = "caption " + id;
        message.peer_id = new TLRPC.TL_peerUser();
        message.peer_id.user_id = 7;
        message.flags |= 512;
        TLRPC.TL_messageMediaDocument attachment = new TLRPC.TL_messageMediaDocument();
        attachment.flags = 1;
        attachment.document = doc(media);
        message.media = attachment;
        MessageSnapshot row = new MessageSnapshot();
        row.userId = USER;
        row.dialogId = 7;
        row.messageId = id;
        row.date = message.date;
        row.kind = kind;
        row.savedAt = savedAt;
        SerializedData data = new SerializedData();
        message.serializeToStream(data);
        row.data = data.toByteArray();
        data.cleanup();
        check(db.storeSnapshot(row, Collections.singleton(file(media).getName())), "insert");
    }

    private static void allocate(File file, int mb) throws Exception {
        check(file.createNewFile(), "existing fixture");
        try (RandomAccessFile writer = new RandomAccessFile(file, "rw")) { writer.setLength(mb * MB); }
    }

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }

    public void seed() throws Exception {
        check(folder.mkdirs() && sibling.mkdirs(), "existing directory");
        snapshot(1, 1, 20, 0);
        snapshot(2, 2, 10, 0);
        snapshot(3, 3, 30, 0);
        snapshot(4, 2, 40, 1);
        allocate(source, 80);
        try { Os.link(source.getPath(), file(1).getPath()); }
        catch (android.system.ErrnoException denied) { allocate(file(1), 80); }
        allocate(file(2), 120);
        check(file(2).setLastModified(10000), "old mtime");
        allocate(file(3), 110);
        allocate(file(4), 20);
        allocate(new File(sibling, file(1).getName()), 50);
        verify(false);
    }

    public void verify(boolean trimmed) throws Exception {
        check(db.messages().accountRows(USER, 0, 10).size() == 4, "row count");
        check(db.messages().revisions(USER, 7, 4).size() == 1, "revision");
        check(db.mediaOwnership().accountNames(USER).size() == 3, "ownership");
        check(file(1).exists() != trimmed && file(4).exists() != trimmed, "old + orphan");
        check(file(2).length() == 120 * MB && file(3).length() == 110 * MB, "shared + recent");
        check(source.length() == 80 * MB && new File(sibling, file(1).getName()).length() == 50 * MB, "isolation");
        if (!trimmed) return;
        Method restore = AyuMessagesController.class.getDeclaredMethod("restore", MessageSnapshot.class);
        restore.setAccessible(true);
        MessageSnapshot row = db.messages().accountRows(USER, 0, 1).get(0);
        TLRPC.Message message = (TLRPC.Message) restore.invoke(null, row);
        check("caption 1".equals(message.message) && !message.unread && !message.media_unread
                && message.media instanceof TLRPC.TL_messageMediaEmpty && message.attachPath.isEmpty(), "restore");
        Method copy = AyuMessagesController.class.getDeclaredMethod("copy", File.class, File.class);
        copy.setAccessible(true);
        synchronized (AyuMessagesController.class) { copy.invoke(null, source, file(1)); }
        check(!file(1).exists(), "no recapture");
    }

    /** Run after a fresh process start with the committed limit and previous fixture. */
    public void exercise() throws Exception {
        allocate(file(4), 90);
        AyuMessagesController.checkArchiveLimit(USER);
        awaitMaintenance();
        verify(true);
        Method copy = AyuMessagesController.class.getDeclaredMethod("copy", File.class, File.class);
        copy.setAccessible(true);
        File large = new File(source.getParentFile(), "ayu-limit-oversize");
        try {
            allocate(large, 301);
            synchronized (AyuMessagesController.class) { copy.invoke(null, large, file(5)); }
            check(!file(5).exists(), "oversized file admitted");
            verify(true);
        } finally { large.delete(); }

        snapshot(6, 6, 50, 0);
        Method commit = AyuMessagesController.class.getDeclaredMethod("commitMedia", File.class, File.class);
        commit.setAccessible(true);
        File temporary = new File(folder, "ayu-probe.tmp");
        allocate(temporary, 90);
        check((boolean) commit.invoke(null, temporary, file(6)), "commit");
        awaitMaintenance();
        check(!file(3).exists() && file(2).exists() && file(6).exists(), "commit trim");
        check(db.messages().accountRows(USER, 0, 10).size() == 5, "post-commit rows");
    }

    private void awaitMaintenance() throws Exception {
        java.lang.reflect.Field field = AyuMessagesController.class.getDeclaredField("queue");
        field.setAccessible(true);
        ((java.util.concurrent.ExecutorService) field.get(null)).submit(() -> {}).get(10, java.util.concurrent.TimeUnit.SECONDS);
    }

    public void cleanup(Context context) {
        db.messages().removeAccount(USER);
        for (int id = 1; id <= 6; id++) file(id).delete();
        new File(sibling, file(1).getName()).delete();
        sibling.delete();
        folder.delete();
        source.delete();
        context.getSharedPreferences("ayu_archive_" + USER, Context.MODE_PRIVATE).edit().clear().commit();
    }
}
