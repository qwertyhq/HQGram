package com.radolyn.ayugram.media;

import org.junit.Test;
import java.io.*;
import java.nio.file.Files;
import java.util.ArrayList;
import static org.junit.Assert.*;

public class AyuMediaStoreTest {
    @Test public void captureDoesNotReadMediaBytesOnCallingThread() throws Exception {
        File dir = Files.createTempDirectory("ayu-deferred").toFile();
        File source = new File(dir, "original");
        File target = new File(dir, "archive/item");
        Files.write(source.toPath(), new byte[] {1});
        ArrayList<Runnable> jobs = new ArrayList<>();
        int[] reads = {0};
        AyuMediaStore store = new AyuMediaStore();
        store.capture(source, target, file -> new FileInputStream(file) {
            @Override public int read(byte[] b, int offset, int length) throws IOException {
                reads[0]++;
                return super.read(b, offset, length);
            }
        }, null, jobs::add, (temporary, destination) -> temporary.renameTo(destination));
        assertEquals(0, reads[0]);
        assertTrue(store.isPending(target));
        jobs.get(0).run();
        assertFalse(store.isPending(target));
        assertTrue(reads[0] > 0);
    }

    @Test public void capturesDescriptorBeforeReturningAndCopiesAfterUnlink() throws Exception {
        File dir = Files.createTempDirectory("ayu-media").toFile();
        File source = new File(dir, "original");
        File target = new File(dir, "archive/item");
        byte[] expected = new byte[4096]; expected[4000] = 9;
        Files.write(source.toPath(), expected);
        ArrayList<Runnable> jobs = new ArrayList<>();
        AyuMediaStore store = new AyuMediaStore();
        assertEquals(AyuMediaStore.Result.QUEUED, store.capture(source, target, FileInputStream::new, null,
                jobs::add, (temporary, destination) -> temporary.renameTo(destination)));
        assertEquals(1, jobs.size());
        assertFalse(target.exists());
        assertTrue(source.delete());
        jobs.get(0).run();
        assertArrayEquals(expected, Files.readAllBytes(target.toPath()));
    }

    @Test public void hardLinkRetainsBytesWithoutEnqueuingCopy() throws Exception {
        File dir = Files.createTempDirectory("ayu-link").toFile();
        File source = new File(dir, "original");
        File target = new File(dir, "archive/item");
        Files.write(source.toPath(), new byte[] {1, 2, 3});
        AyuMediaStore store = new AyuMediaStore();
        assertEquals(AyuMediaStore.Result.LINKED, store.capture(source, target,
                file -> { throw new AssertionError("must not open source"); },
                (from, to) -> Files.createLink(to.toPath(), from.toPath()),
                task -> { throw new AssertionError("must not enqueue copy"); },
                (temporary, destination) -> temporary.renameTo(destination)));
        assertTrue(source.delete());
        assertArrayEquals(new byte[] {1, 2, 3}, Files.readAllBytes(target.toPath()));
    }

    @Test public void purgeDuringQueuedCopyCannotRecreateAttachment() throws Exception {
        File dir = Files.createTempDirectory("ayu-cancel").toFile();
        File source = new File(dir, "original");
        File target = new File(dir, "archive/item");
        Files.write(source.toPath(), new byte[] {1, 2, 3});
        ArrayList<Runnable> jobs = new ArrayList<>();
        AyuMediaStore store = new AyuMediaStore();
        store.capture(source, target, FileInputStream::new, null, jobs::add,
                (temporary, destination) -> temporary.renameTo(destination));
        store.cancel(target);
        jobs.get(0).run();
        assertFalse(target.exists());
        assertEquals(0, target.getParentFile().list().length);
    }

    @Test public void sameNameCanBeCapturedAgainAfterPurgeWithoutOldTaskDeletingIt() throws Exception {
        File dir = Files.createTempDirectory("ayu-again").toFile();
        File source = new File(dir, "original");
        File target = new File(dir, "archive/item");
        Files.write(source.toPath(), new byte[] {1, 2, 3});
        ArrayList<Runnable> jobs = new ArrayList<>();
        AyuMediaStore store = new AyuMediaStore();
        store.capture(source, target, FileInputStream::new, null, jobs::add,
                (temporary, destination) -> temporary.renameTo(destination));
        store.cancel(target);
        assertEquals(AyuMediaStore.Result.QUEUED, store.capture(source, target, FileInputStream::new, null,
                jobs::add, (temporary, destination) -> temporary.renameTo(destination)));
        jobs.get(1).run();
        jobs.get(0).run();
        assertArrayEquals(new byte[] {1, 2, 3}, Files.readAllBytes(target.toPath()));
        assertEquals(1, target.getParentFile().list().length);
    }

    @Test public void pruneRemovesCrashLeftoversButKeepsActiveTransfer() throws Exception {
        File dir = Files.createTempDirectory("ayu-prune").toFile();
        File source = new File(dir, "original");
        File target = new File(dir, "archive/item");
        Files.write(source.toPath(), new byte[] {1});
        ArrayList<Runnable> jobs = new ArrayList<>();
        AyuMediaStore store = new AyuMediaStore();
        store.capture(source, target, FileInputStream::new, null, jobs::add,
                (temporary, destination) -> temporary.renameTo(destination));
        File old = new File(target.getParentFile(), "ayu-crash.tmp");
        Files.write(old.toPath(), new byte[] {9});
        store.pruneTemporaryFiles(target.getParentFile());
        assertFalse(old.exists());
        assertEquals(1, target.getParentFile().list().length);
        jobs.get(0).run();
        assertArrayEquals(new byte[] {1}, Files.readAllBytes(target.toPath()));
    }

    @Test public void rejectedCommitDoesNotLeavePartialOrFinalFile() throws Exception {
        File dir = Files.createTempDirectory("ayu-reject").toFile();
        File source = new File(dir, "original");
        File target = new File(dir, "archive/item");
        Files.write(source.toPath(), new byte[] {1});
        ArrayList<Runnable> jobs = new ArrayList<>();
        AyuMediaStore store = new AyuMediaStore();
        store.capture(source, target, FileInputStream::new, null, jobs::add, (temporary, destination) -> false);
        jobs.get(0).run();
        assertFalse(target.exists());
        assertEquals(0, target.getParentFile().list().length);
    }

    @Test public void rejectedExecutorReleasesDescriptorAndTemporaryFile() throws Exception {
        File dir = Files.createTempDirectory("ayu-busy").toFile();
        File source = new File(dir, "original");
        File target = new File(dir, "archive/item");
        Files.write(source.toPath(), new byte[] {1});
        FileInputStream stream = new FileInputStream(source);
        try {
            new AyuMediaStore().capture(source, target, ignored -> stream, null,
                    task -> { throw new java.util.concurrent.RejectedExecutionException(); }, File::renameTo);
            fail("expected rejection");
        } catch (java.util.concurrent.RejectedExecutionException expected) {
            assertFalse(stream.getChannel().isOpen());
            assertEquals(0, target.getParentFile().list().length);
        }
    }

    @Test public void burstPinsAtMost24QueuedSourcesAndRetainsEveryFileAfterUnlink() throws Exception {
        File dir = Files.createTempDirectory("ayu-burst").toFile();
        File source = new File(dir, "cache");
        ArrayList<Runnable> jobs = new ArrayList<>();
        AyuMediaStore store = new AyuMediaStore();
        for (int i = 0; i < 128; i++) {
            Files.write(source.toPath(), new byte[] {(byte)i});
            store.capture(source, new File(dir, "media-" + i), FileInputStream::new, null, jobs::add, File::renameTo);
            assertTrue(source.delete());
        }
        try {
            assertTrue(jobs.size() <= 24);
        } finally {
            for (Runnable job : jobs) job.run();
        }
        for (int i = 0; i < 128; i++) {
            File target = new File(dir, "media-" + i);
            assertArrayEquals(new byte[] {(byte)i}, Files.readAllBytes(target.toPath()));
            assertTrue(target.delete());
        }
        assertTrue(dir.delete());
    }
}
