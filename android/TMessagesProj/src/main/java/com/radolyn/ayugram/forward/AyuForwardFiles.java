/* AyuGram forwarding file transfer, GNU GPL version 3 or later. */
package com.radolyn.ayugram.forward;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;

public final class AyuForwardFiles {
    private AyuForwardFiles() {}

    /** Owns the input and removes incomplete output on failure or cancellation. */
    public static long copy(InputStream input, File target, BooleanSupplier cancelled,
                            LongConsumer progress) throws IOException {
        boolean complete = false;
        long copied = 0;
        try {
            try (InputStream source = input; FileOutputStream output = new FileOutputStream(target)) {
                byte[] buffer = new byte[128 * 1024];
                while (true) {
                    if (cancelled.getAsBoolean()) throw new InterruptedIOException("Forward cancelled");
                    int count = source.read(buffer);
                    if (count == -1) break;
                    output.write(buffer, 0, count);
                    copied += count;
                    progress.accept(copied);
                }
                if (cancelled.getAsBoolean()) throw new InterruptedIOException("Forward cancelled");
            }
            complete = true;
            return copied;
        } finally {
            if (!complete) target.delete();
        }
    }
}
