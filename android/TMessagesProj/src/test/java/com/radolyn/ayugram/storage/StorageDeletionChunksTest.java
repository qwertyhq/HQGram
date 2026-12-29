package com.radolyn.ayugram.storage;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class StorageDeletionChunksTest {
    @Test public void deletesAllBatchesAndStopsAtEmpty() throws Exception {
        List<Integer> deleted=new ArrayList<>();
        int[] left={4001};
        StorageDeletionChunks.drain(()->{
            int count=Math.min(2000,left[0]);
            left[0]-=count;
            deleted.add(count);
            return count;
        });
        assertEquals(List.of(2000,2000,1,0),deleted);
        assertEquals(0,left[0]);
    }

    @Test public void stopsAfterFailureWithoutRepeatingDeletion() {
        int[] calls={0};
        IOException expected=new IOException("database unavailable");
        assertSame(expected,assertThrows(IOException.class,()->StorageDeletionChunks.drain(()->{
            if (++calls[0]==2) throw expected;
            return 2000;
        })));
        assertEquals(2,calls[0]);
    }

    @Test public void scopesEveryChunkToOneDialogWithoutChangingArchiveOrSecureDelete() {
        for (String table:List.of("messages_v2","messages_topics","media_v4","media_topics")) {
            String sql=StorageDeletionChunks.sql(table);
            assertEquals("DELETE FROM "+table+" WHERE rowid IN (SELECT rowid FROM "+table+" WHERE uid = ? LIMIT 2000)",sql);
            assertFalse(sql.contains("ayu_"));
            assertFalse(sql.contains("PRAGMA"));
        }
        assertThrows(IllegalArgumentException.class,()->StorageDeletionChunks.sql("messages_v2 WHERE 1=1;"));
        assertThrows(IllegalArgumentException.class,()->StorageDeletionChunks.sql("ayu_deleted_messages"));
    }

    @Test public void rejectsImpossibleRowCounts() {
        for (int count:List.of(-1,2001))
            assertThrows(IllegalStateException.class,()->StorageDeletionChunks.drain(()->count));
    }
}
