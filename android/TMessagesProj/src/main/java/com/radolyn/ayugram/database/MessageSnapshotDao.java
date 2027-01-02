/* Copyright @Radolyn, 2023. Licensed under GNU GPL version 3 or later. */
package com.radolyn.ayugram.database;

import androidx.room.Dao;
import androidx.room.Embedded;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import java.util.List;

@Dao
public interface MessageSnapshotDao {
    @Query("SELECT * FROM message_snapshots WHERE userId=:user AND (:dialog=0 OR dialogId=:dialog) " +
            "AND (:sender=0 OR senderId=:sender) AND date>=:start AND date<:end AND instr(searchText,:text)>0 " +
            "ORDER BY date DESC, rowid DESC LIMIT :limit OFFSET :offset")
    List<MessageSnapshot> search(long user, long dialog, long sender, long start, long end, String text, int limit, int offset);

    class Sender {
        public long senderId;
        public int count;
    }

    @Query("SELECT senderId, COUNT(*) AS count FROM message_snapshots WHERE userId=:user " +
            "AND (:dialog=0 OR dialogId=:dialog) AND senderId<>0 GROUP BY senderId ORDER BY count DESC, senderId")
    List<Sender> senders(long user, long dialog);

    @Query("SELECT senderId, COUNT(*) AS count FROM message_snapshots WHERE userId=:user " +
            "AND (:dialog=0 OR dialogId=:dialog) AND dialogId NOT IN (:closed) AND senderId<>0 GROUP BY senderId ORDER BY count DESC, senderId")
    List<Sender> unlockedSenders(long user, long dialog, List<Long> closed);

    @Insert void beginImport(ArchiveImport marker);
    @Query("DELETE FROM archive_import WHERE userId=:user") void finishImport(long user);
    @Query("SELECT EXISTS(SELECT 1 FROM archive_import WHERE userId=:user)") boolean isImportPending(long user);

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    long insert(MessageSnapshot snapshot);

    @Query("SELECT * FROM message_snapshots WHERE userId = :userId ORDER BY dialogId, messageId, kind, version LIMIT :limit OFFSET :offset")
    List<MessageSnapshot> accountRows(long userId, int offset, int limit);

    class ExportRow {
        public long position;
        @Embedded public MessageSnapshot snapshot;
    }

    // Rows added or removed meanwhile cannot shift a page. Without the unary plus SQLite sorts the whole account for each one.
    @Query("SELECT rowid AS position, * FROM message_snapshots WHERE +userId = :userId AND rowid > :after ORDER BY rowid LIMIT :limit")
    List<ExportRow> exportRows(long userId, long after, int limit);

    @Query("DELETE FROM message_snapshots WHERE userId = :userId AND dialogId = :dialogId AND messageId IN (:messageIds)")
    int removeMessages(long userId, long dialogId, List<Integer> messageIds);

    @Query("DELETE FROM message_snapshots WHERE userId = :userId AND dialogId = :dialogId")
    int removeDialog(long userId, long dialogId);

    @Query("DELETE FROM message_snapshots WHERE userId = :userId")
    int removeAccount(long userId);

    @Query("SELECT COALESCE(SUM(LENGTH(data) + LENGTH(COALESCE(attachmentPath, '')) + 96), 0) FROM message_snapshots WHERE userId = :userId")
    long accountBytes(long userId);

    @Query("SELECT COALESCE(SUM(LENGTH(data) + LENGTH(COALESCE(attachmentPath, '')) + 96), 0) FROM message_snapshots")
    long totalBytes();

    @Query("SELECT * FROM message_snapshots WHERE userId = :userId AND dialogId = :dialogId AND messageId = :messageId AND kind = 1 ORDER BY savedAt, editDate")
    List<MessageSnapshot> revisions(long userId, long dialogId, int messageId);

    @Query("SELECT * FROM message_snapshots WHERE userId = :userId AND dialogId = :dialogId AND kind = 0 AND (:topicId = 0 OR topicId = :topicId) ORDER BY date DESC, messageId DESC LIMIT :limit OFFSET :offset")
    List<MessageSnapshot> deleted(long userId, long dialogId, long topicId, int offset, int limit);

    @Query("SELECT * FROM message_snapshots WHERE userId = :userId AND dialogId = :dialogId AND kind = 0 AND (:topicId = 0 OR topicId = :topicId) AND (:threadId = 0 OR threadId = :threadId OR messageId = :threadId) AND messageId BETWEEN :minId AND :maxId ORDER BY messageId DESC LIMIT :limit")
    List<MessageSnapshot> deletedDescending(long userId, long dialogId, long topicId, long threadId, int minId, int maxId, int limit);

    @Query("SELECT * FROM message_snapshots WHERE userId = :userId AND dialogId = :dialogId AND kind = 0 AND (:topicId = 0 OR topicId = :topicId) AND (:threadId = 0 OR threadId = :threadId OR messageId = :threadId) AND messageId BETWEEN :minId AND :maxId ORDER BY messageId ASC LIMIT :limit")
    List<MessageSnapshot> deletedAscending(long userId, long dialogId, long topicId, long threadId, int minId, int maxId, int limit);

    @Query("SELECT DISTINCT messageId FROM message_snapshots WHERE userId = :userId AND dialogId = :dialogId AND kind = :kind AND messageId IN (:messageIds)")
    List<Integer> ids(long userId, long dialogId, int kind, List<Integer> messageIds);
}
