package com.radolyn.ayugram.updates;

import java.io.File;

public enum UpdateState {
    NONE, AVAILABLE, DOWNLOADING, VERIFYING, READY, FAILED;

    public boolean busy() { return this == DOWNLOADING || this == VERIFYING; }

    interface Verifier { boolean accepts(File file) throws Exception; }

    static UpdateState restore(File dir, File expected, long bytes, Verifier verifier) {
        File[] files = dir.listFiles();
        if (files != null) for (File file : files) {
            if (!file.equals(expected) && (file.getName().endsWith(".part") || file.getName().endsWith(".apk"))) file.delete();
        }
        if (expected == null) return NONE;
        if (expected.isFile()) {
            try {
                if (expected.length() == bytes && verifier.accepts(expected)) return READY;
            } catch (Exception unreadable) {
                // Invalid cached packages must never enable installation.
            }
            expected.delete();
        }
        return AVAILABLE;
    }
}
