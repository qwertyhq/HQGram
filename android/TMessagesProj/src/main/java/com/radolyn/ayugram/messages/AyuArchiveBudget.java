/* HQGram archive accounting, GNU GPL version 3 or later. */
package com.radolyn.ayugram.messages;

import android.content.Context;
import android.content.SharedPreferences;

import com.radolyn.ayugram.media.AyuMediaStore;
import com.radolyn.ayugram.database.AyuDatabase;
import com.radolyn.ayugram.database.MessageSnapshot;
import org.telegram.messenger.ApplicationLoader;

import java.io.File;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

/** Counters are guarded by AyuMessagesController.class. Cold reads run only on AyuHistory. */
final class AyuArchiveBudget {
    private static final Map<Long, AyuArchiveLimit> files = new HashMap<>();
    private static final Map<Long, Long> weights = new HashMap<>();
    private static long totalWeight = -1;

    private AyuArchiveBudget() {}

    static SharedPreferences prefs(long user) {
        return ApplicationLoader.applicationContext.getSharedPreferences("ayu_archive_" + user, Context.MODE_PRIVATE);
    }

    static long limit(long user) {
        return prefs(user).getLong("limit", 0);
    }

    static boolean skipped(long user, String name) {
        return name != null && !name.isEmpty() && prefs(user).contains("skip:" + name);
    }

    static void allow(long user, String name) {
        if (skipped(user, name)) prefs(user).edit().remove("skip:" + name).apply();
    }

    static boolean safe(File folder, File target) {
        return !AyuMediaStore.isTemporary(target) && AyuArchivePath.safe(
                ApplicationLoader.applicationContext.getFilesDir(), folder, target);
    }

    static AyuArchiveLimit ledger(long user, File folder, Collection<File> index) {
        return files.computeIfAbsent(user, ignored -> {
            AyuArchiveLimit ledger = new AyuArchiveLimit();
            for (File file : index) {
                if (file.isFile() && safe(folder, file)) ledger.publish(file.getName(), file.length());
            }
            return ledger;
        });
    }

    static void published(long user, File file) {
        AyuArchiveLimit ledger = files.get(user);
        if (ledger != null) ledger.publish(file.getName(), file.length());
    }

    static void removed(long user, String name) {
        AyuArchiveLimit ledger = files.get(user);
        if (ledger != null) ledger.remove(name);
    }

    static void imported(long user) {
        files.remove(user);
        purged();
    }

    static void purged() {
        totalWeight = -1;
        weights.clear();
    }

    // Mirror MessageSnapshotDao.accountBytes. SQLite LENGTH(text) counts Unicode code points.
    static void inserted(MessageSnapshot row) {
        if (totalWeight < 0) return;
        String path = row.attachmentPath;
        long cost = row.data.length + 96L + (path == null ? 0 : path.codePointCount(0, path.length()));
        totalWeight += cost;
        weights.computeIfPresent(row.userId, (ignored, previous) -> previous + cost);
    }

    static long databaseBytes(long user) {
        if (totalWeight < 0) totalWeight = AyuDatabase.getInstance().messages().totalBytes();
        long own = weights.computeIfAbsent(user, id -> AyuDatabase.getInstance().messages().accountBytes(id));
        if (own == 0 || totalWeight == 0) return 0;
        File db = ApplicationLoader.applicationContext.getDatabasePath("hqgram-history.db");
        long physical = db.length() + new File(db.getPath() + "-wal").length() + new File(db.getPath() + "-shm").length();
        return (long) Math.ceil((double) physical * own / totalWeight);
    }
}
