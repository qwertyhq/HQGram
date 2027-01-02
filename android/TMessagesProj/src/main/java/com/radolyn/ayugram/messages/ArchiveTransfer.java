package com.radolyn.ayugram.messages;

import android.net.Uri;
import com.radolyn.ayugram.database.*;
import java.util.*;
import java.io.*;
import java.util.concurrent.*;
import java.util.function.*;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.UserConfig;

/** Parse and authenticate before publishing. The Room marker and rows commit together. */
public final class ArchiveTransfer {
    private static final Executor io = Executors.newSingleThreadExecutor();
    private static final int MAX_ROWS = 1000000, MAX_FILES = 100000, MAX_BLOB = 1024 * 1024;
    private static final long MAX_BYTES = 64L << 30;
    private final int account;
    private final java.util.Set<Long> skipped = new java.util.HashSet<>();
    public int skippedChats() { return skipped.size(); }
    private int omitted;
    /** Unreadable rows and files that no row of the backup refers to. */
    public int omitted() { return omitted; }
    private final long user;
    private final File stage, rows;
    private final byte[] buffer = new byte[65536];
    private volatile boolean cancelled;
    private long total, last;
    private LongConsumer progress;

    public ArchiveTransfer(int slot) {
        account = slot;
        user = UserConfig.getInstance(slot).getClientUserId();
        stage = new File(ApplicationLoader.applicationContext.getFilesDir(), "hq-import-" + user);
        rows = new File(stage, ".rows");
    }
    public void cancel() { cancelled = true; }
    private void check() throws IOException {
        if (cancelled || user <= 0 || UserConfig.getInstance(account).getClientUserId() != user) throw new IOException();
        if (total - last >= 262144) { last = total; progress.accept(total); }
    }
    private void reserve(long size) throws IOException {
        check();
        if (size < 0 || size > MAX_BYTES - total || size + (32L << 20) > stage.getUsableSpace()) throw new IOException();
    }
    private void copy(InputStream in, OutputStream out, long bytes) throws IOException {
        if (bytes <= 0 || bytes > (4L << 30) || bytes > MAX_BYTES - total) throw new IOException();
        while (bytes > 0) {
            check();
            int n = in.read(buffer, 0, (int)Math.min(buffer.length, bytes));
            if (n <= 0) throw new EOFException();
            if (out != null) out.write(buffer, 0, n);
            total += n;
            bytes -= n;
        }
    }
    public static void recover(int account) {
        ArchiveTransfer t = new ArchiveTransfer(account);
        io.execute(() -> {
            try { t.finishStage(); } catch (Exception ignored) {}
        });
    }
    private void finishStage() throws IOException {
        if (!stage.isDirectory()) return;
        // Never publish the plaintext spool, even when recovering a committed import.
        if (rows.exists() && !rows.delete()) throw new IOException();
        AyuDatabase db = AyuDatabase.getInstance();
        boolean committed = db.messages().isImportPending(user);
        File dest = AyuMessagesController.attachments(user);
        if (committed) dest.mkdirs();
        File[] files = stage.listFiles();
        if (files == null) throw new IOException();
        for (File file : files) {
            synchronized (AyuMessagesController.class) {
                File target = new File(dest, file.getName());
                if (committed && !target.exists() && BackupStreams.safeName(file.getName())
                        && AyuArchiveBudget.safe(dest, target)
                        && db.mediaOwnership().ownsExactly(user, file.getName())) {
                    if (!file.renameTo(target)) throw new IOException();
                } else if (!file.delete()) throw new IOException();
            }
        }
        db.messages().finishImport(user);
        stage.delete();
        synchronized (AyuMessagesController.class) {
            if (committed) AyuMessagesController.imported(user);
        }
    }
    public void run(Uri uri, boolean importing, boolean media, char[] password, LongConsumer progress, Consumer<Boolean> done) {
        this.progress = progress;
        io.execute(() -> {
            boolean success = false;
            try {
                check();
                finishStage();
                android.content.ContentResolver resolver = ApplicationLoader.applicationContext.getContentResolver();
                if (importing) {
                    if (!stage.mkdirs()) throw new IOException();
                    try (InputStream raw = resolver.openInputStream(uri);
                         DataInputStream in = BackupStreams.input(raw, password);
                         DataOutputStream spool = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(rows)))) {
                        read(in, spool);
                    }
                    check();
                    if (rows.length() * 2 + (32L << 20) > stage.getUsableSpace()) throw new IOException();
                    try (DataInputStream spool = new DataInputStream(new BufferedInputStream(new FileInputStream(rows)))) {
                        // Unlink before opening Room. The descriptor lives only for the merge.
                        if (!rows.delete()) throw new IOException();
                        AyuDatabase db = AyuDatabase.getInstance();
                        db.runInTransaction(() -> { merge(db, spool); return true; });
                    }
                    finishStage();
                } else {
                    try (OutputStream raw = resolver.openOutputStream(uri, "wt");
                         DataOutputStream out = BackupStreams.output(raw, password)) {
                        write(AyuDatabase.getInstance(), out, media);
                        check();
                    }
                }
                success = true;
            } catch (Exception e) {
                if (!importing) {
                    try {
                        android.provider.DocumentsContract.deleteDocument(
                                ApplicationLoader.applicationContext.getContentResolver(), uri);
                    } catch (Exception ignored) {}
                }
                try { finishStage(); } catch (Exception ignored) {}
            } finally { Arrays.fill(password, (char)0); done.accept(success); }
        });
    }
    private void write(AyuDatabase db, DataOutputStream out, boolean media) throws Exception {
        out.writeLong(user);
        int count = 0;
        long after = Long.MIN_VALUE;
        // The archive changes meanwhile. Only files of rows that are in the backup may follow them.
        Set<String> owned = new HashSet<>();
        while (true) {
            List<MessageSnapshotDao.ExportRow> page = db.messages().exportRows(user, after, 32);
            if (page.isEmpty()) break;
            for (MessageSnapshotDao.ExportRow item : page) {
                check();
                after = item.position;
                MessageSnapshot row = item.snapshot;
                if (++count > MAX_ROWS || (total += row.data.length) > MAX_BYTES) throw new IOException();
                if (com.radolyn.ayugram.lock.ChatLocks.closed(account, row.dialogId)) {
                    skipped.add(row.dialogId);
                    continue;
                }
                row.attachmentPath = null; // is not written, so the import names the same files
                Set<String> names = row.data.length > MAX_BLOB ? null : names(row);
                if (names == null) {
                    omitted++;
                    continue;
                }
                if (media) owned.addAll(names);
                out.writeBoolean(true);
                writeRow(out, row);
            }
        }
        out.writeBoolean(false);
        int n = 0;
        for (String name : owned) {
            check();
            File f = new File(AyuMessagesController.attachments(user), name);
            if (!f.isFile() || f.length() == 0 || !AyuArchiveBudget.safe(f.getParentFile(), f)) continue;
            if (!BackupStreams.safeName(name)) {
                omitted++;
                continue;
            }
            if (++n > MAX_FILES) throw new IOException();
            out.writeUTF(name);
            long size = f.length();
            out.writeLong(size);
            try (InputStream in = new FileInputStream(f)) { copy(in, out, size); }
        }
        out.writeUTF("");
        out.writeInt(0x454e4421);
    }
    /** The files a row refers to, or null when the row cannot be read and so cannot be shown either. */
    private Set<String> names(MessageSnapshot row) {
        if (row.dialogId == 0 || row.messageId == 0 || !row.indexContent()) return null;
        Set<String> names = AyuMediaOwnership.names(row, stage);
        return names.contains(AyuMediaOwnership.UNKNOWN) ? null : names;
    }
    private void writeRow(DataOutputStream out, MessageSnapshot row) throws IOException {
        out.writeLong(row.dialogId);
        out.writeInt(row.messageId);
        out.writeInt(row.kind);
        out.writeUTF(row.version);
        out.writeLong(row.topicId);
        out.writeLong(row.threadId);
        out.writeInt(row.date);
        out.writeInt(row.editDate);
        out.writeLong(row.savedAt);
        out.writeInt(row.data.length);
        out.write(row.data);
    }
    private MessageSnapshot readRow(DataInputStream in, boolean external) throws IOException {
        MessageSnapshot row = new MessageSnapshot();
        row.userId = user;
        row.dialogId = in.readLong();
        row.messageId = in.readInt();
        row.kind = in.readInt();
        row.version = in.readUTF();
        row.topicId = in.readLong();
        row.threadId = in.readLong();
        row.date = in.readInt();
        row.editDate = in.readInt();
        row.savedAt = in.readLong();
        int size = in.readInt();
        if (row.dialogId == 0 || row.messageId == 0 || (row.kind != 0 && row.kind != 1)
                || row.version.length() > 96 || size < 4 || size > MAX_BLOB) throw new IOException();
        if (external) reserve(size * 3L);
        row.data = new byte[size];
        in.readFully(row.data);
        return row;
    }
    private void read(DataInputStream in, DataOutputStream spool) throws Exception {
        if (in.readLong() != user) throw new IOException();
        int count = 0;
        Set<String> allowed = new HashSet<>();
        while (in.readBoolean()) {
            if (++count > MAX_ROWS) throw new IOException();
            MessageSnapshot row = readRow(in, true);
            total += row.data.length;
            Set<String> names = names(row);
            if (names == null) {
                omitted++;
                continue;
            }
            // The cap bounds memory. Files of the rows above it are left out, the rows are not.
            if (allowed.size() < MAX_FILES * 4) allowed.addAll(names);
            spool.writeBoolean(true);
            writeRow(spool, row);
            spool.writeLong(row.senderId);
            byte[] text = row.searchText.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            spool.writeInt(text.length);
            spool.write(text);
            spool.writeInt(names.size());
            for (String name : names) spool.writeUTF(name);
        }
        spool.writeBoolean(false);
        int n = 0;
        for (String name; !(name = in.readUTF()).isEmpty();) {
            if (++n > MAX_FILES || name.equals(rows.getName()) || !BackupStreams.safeName(name)) throw new IOException();
            long size = in.readLong();
            if (!allowed.remove(name)) {
                // Older backups may carry a file of a message that was archived while they were written.
                omitted++;
                copy(in, null, size);
                continue;
            }
            reserve(size);
            File file = new File(stage, name);
            if (!file.createNewFile()) throw new IOException();
            try (OutputStream out = new FileOutputStream(file)) { copy(in, out, size); }
        }
        if (in.readInt() != 0x454e4421 || in.read() != -1) throw new IOException();
        check();
    }
    private void merge(AyuDatabase db, DataInputStream spool) throws IOException {
        while (spool.readBoolean()) {
            check();
            MessageSnapshot row = readRow(spool, false);
            row.senderId = spool.readLong();
            byte[] text = new byte[spool.readInt()];
            spool.readFully(text);
            row.searchText = new String(text, java.nio.charset.StandardCharsets.UTF_8);
            boolean added = db.messages().insert(row) != -1;
            for (int n = spool.readInt(); n > 0; n--) {
                String name = spool.readUTF();
                if (added) db.mediaOwnership().insert(MediaOwnership.forSnapshot(row, name));
            }
        }
        if (spool.read() != -1) throw new IOException();
        check();
        ArchiveImport marker = new ArchiveImport();
        marker.userId = user;
        db.messages().beginImport(marker);
    }
}
