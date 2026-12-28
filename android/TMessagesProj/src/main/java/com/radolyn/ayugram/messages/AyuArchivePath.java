/* HQGram archive path validation, GNU GPL version 3 or later. */
package com.radolyn.ayugram.messages;

import java.io.File;
import java.io.IOException;

final class AyuArchivePath {
    private AyuArchivePath() {}

    static boolean safeDirectory(File appFiles, File account) {
        try {
            // Android may alias /data/user/0 to /data/data. Only trust the prefix supplied by Context.
            File expected = new File(new File(appFiles.getCanonicalFile(), "ayu-attachments"), account.getName());
            return expected.equals(account.getCanonicalFile());
        } catch (IOException ignored) {
            return false;
        }
    }

    static boolean safe(File appFiles, File account, File target) {
        try {
            return account.equals(target.getParentFile()) && safeDirectory(appFiles, account)
                    && new File(account.getCanonicalFile(), target.getName()).equals(target.getCanonicalFile());
        } catch (IOException ignored) {
            return false;
        }
    }
}
