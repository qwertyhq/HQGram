/* HQGram archive media preservation, GNU GPL version 3 or later. */
package com.radolyn.ayugram.media;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.concurrent.Executor;

/** Pins an inode or an open descriptor before the caller may delete the source pathname. */
public final class AyuMediaStore {
    public enum Result { EXISTING, LINKED, QUEUED, COPIED }

    // One additional input and output can be active on the caller during overflow.
    private static final int MAX_QUEUED = 24;
    private static final ThreadLocal<byte[]> buffers = new ThreadLocal<byte[]>() {
        @Override protected byte[] initialValue() { return new byte[128 * 1024]; }
    };
    public interface Opener { FileInputStream open(File source) throws Exception; }
    public interface Linker { void link(File source, File target) throws Exception; }
    public interface Committer { boolean commit(File temporary, File destination) throws Exception; }

    private static final class Pending {
        final FileInputStream input;
        final File temporary;
        volatile boolean cancelled;
        Pending(FileInputStream input, File temporary) { this.input = input; this.temporary = temporary; }
    }

    private final HashMap<File, Pending> pending = new HashMap<>();

    /** When the queue is full, drain the new file before Telegram unlinks it.
     * Waiting for the worker here would deadlock when publication needs the snapshot lock. */
    public Result capture(File source, File destination, Opener opener, Linker linker,
                          Executor executor, Committer committer) throws Exception {
        synchronized (this) {
            if (destination.isFile() || pending.containsKey(destination)) return Result.EXISTING;
            File parent = destination.getParentFile();
            if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("Cannot create archive directory");
            if (linker != null) {
                try {
                    linker.link(source, destination);
                    return Result.LINKED;
                } catch (Exception unavailable) {
                    if (destination.isFile()) return Result.EXISTING;
                }
            }
            // Encrypted openers also read the encryption key now, before Telegram removes it.
            FileInputStream input = opener.open(source);
            try {
                Pending task = new Pending(input, File.createTempFile("ayu-", ".tmp", parent));
                boolean full = pending.size() >= MAX_QUEUED;
                pending.put(destination, task);
                if (full) {
                    transfer(destination, task, committer);
                    return Result.COPIED;
                }
                executor.execute(() -> {
                    try {
                        transfer(destination, task, committer);
                    } catch (Exception failure) {
                        // The snapshot is still usable if the disk fills during transfer.
                    }
                });
            } catch (IOException | RuntimeException failure) {
                Pending task = pending.remove(destination);
                if (task != null) task.temporary.delete();
                input.close();
                throw failure;
            }
            return Result.QUEUED;
        }
    }

    private void transfer(File destination, Pending task, Committer committer) throws Exception {
        try (FileInputStream input = task.input) {
            if (task.cancelled) return;
            try (FileOutputStream output = new FileOutputStream(task.temporary)) {
                byte[] buffer = buffers.get();
                int count;
                while (!task.cancelled && (count = input.read(buffer, 0, buffer.length)) != -1) {
                    if (count > 0) output.write(buffer, 0, count);
                }
                if (task.cancelled) return;
                output.getFD().sync();
            }
            if (!task.cancelled) committer.commit(task.temporary, destination);
        } finally {
            if (task.temporary.exists()) task.temporary.delete();
            synchronized (this) { if (pending.get(destination) == task) pending.remove(destination); }
        }
    }

    public synchronized boolean isPending(File destination) {
        return pending.containsKey(destination);
    }

    public static boolean isTemporary(File file) {
        return file.getName().startsWith("ayu-") && file.getName().endsWith(".tmp");
    }

    /** Cleans leftovers from an interrupted process without touching an active transfer. */
    public synchronized void pruneTemporaryFiles(File directory) {
        File[] files = directory.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (!isTemporary(file)) continue;
            boolean active = false;
            for (Pending task : pending.values()) if (file.equals(task.temporary)) { active = true; break; }
            if (!active) file.delete();
        }
    }

    /** Cancels pending work before removing the archive pathname. A later capture can retry the same name. */
    public synchronized void cancel(File destination) {
        Pending task = pending.remove(destination);
        if (task != null) {
            task.cancelled = true;
            try { task.input.close(); } catch (IOException ignored) {}
            if (task.temporary.exists()) task.temporary.delete();
        }
    }
}
