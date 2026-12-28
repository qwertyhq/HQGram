package com.radolyn.ayugram.forward;

import org.junit.Test;
import java.io.*;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.Assert.*;

public class AyuForwardFilesTest {
    @Test public void copiesLargeInputWithBoundedReadsAndRetainsIdenticalBytes() throws Exception {
        final int length = 8 * 1024 * 1024 + 19;
        File output = Files.createTempFile("ayu-forward", ".bin").toFile();
        int[] count = {0};
        InputStream input = new InputStream() {
            public int read() { return count[0] == length ? -1 : count[0]++ & 255; }
            public int read(byte[] b, int offset, int requested) {
                assertTrue(requested <= 128 * 1024);
                if (count[0] == length) return -1;
                int size = Math.min(requested, length - count[0]);
                for (int i = 0; i < size; i++) b[offset + i] = (byte) count[0]++;
                return size;
            }
        };
        assertEquals(length, AyuForwardFiles.copy(input, output, () -> false, copied -> {}));
        assertEquals(length, output.length());
        try (InputStream copied = new BufferedInputStream(new FileInputStream(output))) {
            for (int i = 0; i < length; i++) assertEquals(i & 255, copied.read());
        }
        output.delete();
    }

    @Test public void cancellationDeletesPartialFileAndClosesInput() throws Exception {
        File output = Files.createTempFile("ayu-cancel", ".bin").toFile();
        AtomicBoolean cancelled = new AtomicBoolean();
        boolean[] closed = {false};
        InputStream input = new ByteArrayInputStream(new byte[1024 * 1024]) {
            public void close() { closed[0] = true; }
        };
        try {
            AyuForwardFiles.copy(input, output, cancelled::get, bytes -> cancelled.set(true));
            fail();
        } catch (InterruptedIOException expected) {
            assertFalse(output.exists());
            assertTrue(closed[0]);
        }
    }

    @Test public void failedReadRemovesPartialFile() throws Exception {
        File output = Files.createTempFile("ayu-error", ".bin").toFile();
        try {
            AyuForwardFiles.copy(new InputStream() {
                public int read() throws IOException { throw new IOException("failed"); }
            }, output, () -> false, bytes -> {});
            fail();
        } catch (IOException expected) {
            assertFalse(output.exists());
        }
    }
}
