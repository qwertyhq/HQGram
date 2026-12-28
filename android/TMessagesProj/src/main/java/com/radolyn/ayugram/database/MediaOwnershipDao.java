/* AyuGram indexed archive ownership, GNU GPL version 3 or later. */
package com.radolyn.ayugram.database;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import java.util.List;

@Dao
public interface MediaOwnershipDao {
    class ArchiveTime {
        public String fileName;
        public long savedAt;
    }

    @Query("SELECT o.fileName, MAX(s.savedAt) AS savedAt FROM media_ownership AS o "
            + "JOIN message_snapshots AS s USING (userId, dialogId, messageId, kind, version) "
            + "WHERE o.userId = :userId GROUP BY o.fileName")
    List<ArchiveTime> archiveTimes(long userId);

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    void insert(MediaOwnership owner);

    @Query("SELECT EXISTS(SELECT 1 FROM media_ownership WHERE userId=:user AND fileName=:name)")
    boolean ownsExactly(long user, String name);

    // '*' represents a v1 snapshot whose media cannot be decoded safely.
    @Query("SELECT EXISTS(SELECT 1 FROM media_ownership WHERE userId = :userId AND fileName IN (:fileName, '*') LIMIT 1)")
    boolean hasOwner(long userId, String fileName);

    @Query("SELECT DISTINCT fileName FROM media_ownership WHERE userId = :userId AND dialogId = :dialogId AND messageId IN (:messageIds)")
    List<String> messageNames(long userId, long dialogId, List<Integer> messageIds);

    @Query("SELECT DISTINCT fileName FROM media_ownership WHERE userId = :userId AND dialogId = :dialogId")
    List<String> dialogNames(long userId, long dialogId);

    @Query("SELECT DISTINCT fileName FROM media_ownership WHERE userId = :userId")
    List<String> accountNames(long userId);
}
