/* Изменено для HQGram. GNU GPL version 3 or later. */
package com.radolyn.ayugram.storage;

/** Bounded deletion of Telegram's cache tables. The caller runs archive hooks before entering. */
public final class StorageDeletionChunks {
    public static final int LIMIT=2000;
    private StorageDeletionChunks() {}

    public interface Batch { int delete() throws Exception; }

    public static String sql(String table) {
        switch (table) {
            case "messages_v2": case "messages_topics": case "media_v4": case "media_topics":
                return "DELETE FROM "+table+" WHERE rowid IN (SELECT rowid FROM "+table+" WHERE uid = ? LIMIT "+LIMIT+")";
            default: throw new IllegalArgumentException("Unsupported history table");
        }
    }

    public static void drain(Batch batch) throws Exception {
        while (true) {
            int changed=batch.delete();
            if (changed<0 || changed>LIMIT) throw new IllegalStateException("Invalid history batch size");
            if (changed==0) return;
        }
    }
}
