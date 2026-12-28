/* AyuGram Room migration verification, GNU GPL version 3 or later. */
package com.radolyn.ayugram.database;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import androidx.room.Room;
import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.tgnet.SerializedData;
import org.telegram.tgnet.TLRPC;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Collections;

/** Runs inside a same-signature instrumentation APK without a login or network requests. */
public final class AyuOwnershipMigrationTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    public static String run(Context context, InputStream exportedV1Json) throws Exception {
        String name = "ayu-ownership-migration-test.db";
        context.deleteDatabase(name);
        ByteArrayOutputStream input = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int count;
        while ((count = exportedV1Json.read(chunk)) != -1) input.write(chunk, 0, count);
        JSONObject schema = new JSONObject(input.toString("UTF-8")).getJSONObject("database");
        check(schema.getInt("version") == 1, "fixture must be exported v1");
        byte[] shared = document(10);
        byte[] other = document(20);
        byte[] unreadable = {0, 1, 2, 3};
        try (SQLiteDatabase old = SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name), null)) {
            JSONArray entities = schema.getJSONArray("entities");
            for (int i = 0; i < entities.length(); i++) {
                JSONObject entity = entities.getJSONObject(i);
                old.execSQL(entity.getString("createSql").replace("${TABLE_NAME}", entity.getString("tableName")));
                JSONArray indices = entity.getJSONArray("indices");
                for (int j = 0; j < indices.length(); j++) old.execSQL(indices.getJSONObject(j).getString("createSql").replace("${TABLE_NAME}", entity.getString("tableName")));
            }
            JSONArray setup = schema.getJSONArray("setupQueries");
            for (int i = 0; i < setup.length(); i++) old.execSQL(setup.getString(i));
            old.setVersion(1);
            insertV1(old, 101, 1, 0, "", shared);
            insertV1(old, 101, 1, 1, "revision", shared);
            insertV1(old, 101, 2, 0, "", shared);
            insertV1(old, 202, 1, 0, "", other);
            insertV1(old, 303, 1, 0, "", unreadable);
            for (int id = 1; id <= 97; id++) insertV1(old, 404, id, 0, "", shared);
        }
        AyuDatabase migrated = Room.databaseBuilder(context, AyuDatabase.class, name)
                .addMigrations(AyuDatabase.MIGRATION_1_2, AyuDatabase.MIGRATION_2_3).build();
        try {
            MessageSnapshotDao dao = migrated.messages();
            MediaOwnershipDao owners = migrated.mediaOwnership();
            check(dao.accountRows(101, 0, 10).size() == 3, "all snapshots retained");
            check(dao.accountRows(404, 0, 200).size() == 97, "migration spans every page");
            check(owners.messageNames(404, 7, Collections.singletonList(97)).contains("4_10.mp4"), "last page backfilled");
            check(dao.search(101, 7, 0, 0, Long.MAX_VALUE, "ёжик", 10, 0).size() == 3, "Cyrillic text backfilled for edits and deletions");
            check(Arrays.equals(shared, dao.accountRows(101, 0, 10).get(0).data), "original bytes retained");
            check(Arrays.equals(unreadable, dao.accountRows(303, 0, 10).get(0).data), "unreadable bytes retained");
            check(owners.hasOwner(101, "4_10.mp4"), "document name backfilled");
            check(!owners.hasOwner(202, "4_10.mp4"), "accounts isolated");
            check(owners.hasOwner(303, "anything"), "unreadable row preserves uncertain media");
            String plan;
            try (Cursor cursor = migrated.getOpenHelper().getReadableDatabase().query("EXPLAIN QUERY PLAN SELECT 1 FROM media_ownership WHERE userId = 101 AND fileName = '4_10.mp4' LIMIT 1")) {
                check(cursor.moveToFirst(), "query plan available");
                plan = cursor.getString(3);
            }
            check(plan.contains("SEARCH") && plan.contains("INDEX"), "ownership lookup uses an index: " + plan);
            migrated.runInTransaction(() -> dao.removeMessages(101, 7, Collections.singletonList(1)));
            check(owners.hasOwner(101, "4_10.mp4"), "shared media retained after message and revision deletion");
            migrated.runInTransaction(() -> dao.removeMessages(101, 7, Collections.singletonList(2)));
            check(!owners.hasOwner(101, "4_10.mp4"), "last owner cascaded");
            dao.removeAccount(303);
            check(!owners.hasOwner(303, "anything"), "unknown owner removed with its snapshot");
            MessageSnapshot rollback = new MessageSnapshot();
            rollback.userId = 101; rollback.dialogId = 7; rollback.messageId = 9; rollback.data = shared;
            try {
                migrated.runInTransaction(() -> {
                    dao.insert(rollback);
                    owners.insert(MediaOwnership.forSnapshot(rollback, "rollback.mp4"));
                    throw new IllegalStateException("rollback");
                });
                throw new AssertionError("transaction must fail");
            } catch (IllegalStateException expected) { check(expected.getMessage().equals("rollback"), "expected failure"); }
            check(!owners.hasOwner(101, "rollback.mp4"), "ownership rolls back with snapshot");
            check(dao.accountRows(101, 0, 10).isEmpty(), "snapshot rolls back");
            check(owners.hasOwner(202, "4_20.mp4"), "other account survived all removals");
            MessageSnapshot inserted = new MessageSnapshot();
            inserted.userId = 505; inserted.dialogId = 7; inserted.messageId = 2; inserted.data = shared;
            check(migrated.storeSnapshot(inserted), "production snapshot insertion succeeded");
            check(owners.hasOwner(505, "4_10.mp4"), "production insertion includes ownership");
            inserted.data = other;
            check(!migrated.storeSnapshot(inserted), "duplicate snapshot remains the original");
            check(!owners.hasOwner(505, "4_20.mp4"), "ignored snapshot creates no unrelated ownership");
            check(Arrays.equals(shared, dao.accountRows(505, 0, 10).get(0).data), "duplicate cannot overwrite original blob");
            return "v1->v2->v3 Room validation, blob preservation, backfill, index, sharing, isolation, cascade and rollback passed";
        } finally {
            migrated.close();
            context.deleteDatabase(name);
        }
    }

    private static void insertV1(SQLiteDatabase db, long user, int id, int kind, String version, byte[] data) {
        db.execSQL("INSERT INTO message_snapshots (userId, dialogId, messageId, kind, version, topicId, threadId, date, editDate, savedAt, data, attachmentPath) VALUES (?,7,?,?,?,0,0,100,0,1000,?,NULL)", new Object[]{user, id, kind, version, data});
    }

    public static byte[] document(long id) {
        TLRPC.TL_message message = new TLRPC.TL_message();
        message.id = 1; message.date = 100; message.message = "migration fixture";
        message.peer_id = new TLRPC.TL_peerUser(); message.peer_id.user_id = 7;
        message.flags |= 512;
        TLRPC.TL_messageMediaDocument media = new TLRPC.TL_messageMediaDocument();
        media.flags = 1;
        TLRPC.TL_document doc = new TLRPC.TL_document();
        doc.id = id; doc.dc_id = 4; doc.mime_type = "video/mp4"; doc.file_reference = new byte[0]; doc.size = 123;
        media.document = doc; message.media = media;
        SerializedData data = new SerializedData();
        message.message = "ЁЖИК";
        message.serializeToStream(data);
        byte[] result = data.toByteArray(); data.cleanup();
        return result;
    }
}
