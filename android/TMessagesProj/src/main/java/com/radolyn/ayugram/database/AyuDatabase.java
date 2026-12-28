/* Copyright @Radolyn, 2023. Licensed under GNU GPL version 3 or later. */
package com.radolyn.ayugram.database;

import android.database.Cursor;
import androidx.annotation.NonNull;
import androidx.room.Database;
import androidx.room.Room;
import androidx.room.RoomDatabase;
import androidx.room.migration.Migration;
import androidx.sqlite.db.SupportSQLiteDatabase;
import org.telegram.messenger.ApplicationLoader;
import java.io.File;
import java.util.Set;

@Database(entities = {MessageSnapshot.class, MediaOwnership.class, ArchiveImport.class}, version = 3, exportSchema = true)
public abstract class AyuDatabase extends RoomDatabase {
    private static volatile AyuDatabase instance;

    public static final Migration MIGRATION_1_2 = new Migration(1, 2) {
        @Override public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("CREATE TABLE IF NOT EXISTS media_ownership (userId INTEGER NOT NULL, fileName TEXT NOT NULL, dialogId INTEGER NOT NULL, messageId INTEGER NOT NULL, kind INTEGER NOT NULL, version TEXT NOT NULL, PRIMARY KEY(userId, fileName, dialogId, messageId, kind, version), FOREIGN KEY(userId, dialogId, messageId, kind, version) REFERENCES message_snapshots(userId, dialogId, messageId, kind, version) ON UPDATE NO ACTION ON DELETE CASCADE)");
            database.execSQL("CREATE INDEX IF NOT EXISTS index_media_ownership_userId_dialogId_messageId_kind_version ON media_ownership (userId, dialogId, messageId, kind, version)");
            // The migration transaction leaves v1 intact if any SQL operation fails.
            // Keyset paging bounds decoded blobs without progressively expensive OFFSET scans.
            long lastRow = 0;
            boolean first = true;
            while (true) {
                int rows = 0;
                String select = "SELECT rowid, userId, dialogId, messageId, kind, version, data, attachmentPath FROM message_snapshots";
                try (Cursor cursor = first ? database.query(select + " ORDER BY rowid LIMIT 32")
                        : database.query(select + " WHERE rowid > ? ORDER BY rowid LIMIT 32", new Object[]{lastRow})) {
                    while (cursor.moveToNext()) {
                        lastRow = cursor.getLong(0);
                        MessageSnapshot snapshot = new MessageSnapshot();
                        snapshot.userId = cursor.getLong(1); snapshot.dialogId = cursor.getLong(2);
                        snapshot.messageId = cursor.getInt(3); snapshot.kind = cursor.getInt(4);
                        snapshot.version = cursor.getString(5); snapshot.data = cursor.getBlob(6);
                        snapshot.attachmentPath = cursor.isNull(7) ? null : cursor.getString(7);
                        for (String name : AyuMediaOwnership.names(snapshot, archiveRoot())) {
                            database.execSQL("INSERT OR IGNORE INTO media_ownership (userId, fileName, dialogId, messageId, kind, version) VALUES (?,?,?,?,?,?)", new Object[]{snapshot.userId, name, snapshot.dialogId, snapshot.messageId, snapshot.kind, snapshot.version});
                        }
                        rows++;
                    }
                }
                if (rows < 32) break;
                first = false;
            }
        }
    };

    public static final Migration MIGRATION_2_3 = new Migration(2, 3) {
        @Override public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS archive_import (userId INTEGER NOT NULL PRIMARY KEY)");
            db.execSQL("ALTER TABLE message_snapshots ADD COLUMN searchText TEXT NOT NULL DEFAULT ''");
            db.execSQL("ALTER TABLE message_snapshots ADD COLUMN senderId INTEGER NOT NULL DEFAULT 0");
            long last = Long.MIN_VALUE;
            while (true) {
                try (Cursor c = db.query("SELECT rowid, userId, dialogId, data FROM message_snapshots WHERE rowid > ? ORDER BY rowid LIMIT 32", new Object[]{last})) {
                    if (!c.moveToFirst()) break;
                    do {
                        last = c.getLong(0);
                        MessageSnapshot row = new MessageSnapshot();
                        row.userId = c.getLong(1);
                        row.dialogId = c.getLong(2);
                        row.data = c.getBlob(3);
                        row.indexContent();
                        db.execSQL("UPDATE message_snapshots SET searchText=?, senderId=? WHERE rowid=?",
                                new Object[]{row.searchText, row.senderId, last});
                    } while (c.moveToNext());
                }
            }
        }
    };

    private static File archiveRoot() {
        return new File(ApplicationLoader.applicationContext.getFilesDir(), "ayu-attachments");
    }

    public static AyuDatabase getInstance() {
        if (instance == null) {
            synchronized (AyuDatabase.class) {
                if (instance == null) {
                    // This database has its own lifecycle. Never use destructive migrations.
                    instance = Room.databaseBuilder(ApplicationLoader.applicationContext,
                            AyuDatabase.class, "hqgram-history.db").addMigrations(MIGRATION_1_2, MIGRATION_2_3).build();
                }
            }
        }
        return instance;
    }

    /** The snapshot and all its media ownership rows become visible atomically. */
    public boolean storeSnapshot(MessageSnapshot snapshot, Set<String> names) {
        snapshot.indexContent();
        return runInTransaction(() -> {
            if (messages().insert(snapshot) == -1) return false;
            for (String name : names) mediaOwnership().insert(MediaOwnership.forSnapshot(snapshot, name));
            return true;
        });
    }

    public boolean storeSnapshot(MessageSnapshot snapshot) {
        return storeSnapshot(snapshot, AyuMediaOwnership.names(snapshot, archiveRoot()));
    }

    public abstract MessageSnapshotDao messages();
    public abstract MediaOwnershipDao mediaOwnership();
}
