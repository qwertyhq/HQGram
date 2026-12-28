/* AyuGram archive media indexing, GNU GPL version 3 or later. */
package com.radolyn.ayugram.database;

import org.telegram.messenger.FileLoader;
import org.telegram.messenger.MessageObject;
import org.telegram.tgnet.SerializedData;
import org.telegram.tgnet.TLRPC;
import java.io.File;
import java.util.HashSet;
import java.util.Set;

/** Decodes once at insertion or migration. Ordinary ownership lookups read only indexed names. */
public final class AyuMediaOwnership {
    public static final String UNKNOWN = "*";
    private AyuMediaOwnership() {}

    public static Set<String> names(MessageSnapshot snapshot, File archiveRoot) {
        HashSet<String> names = new HashSet<>();
        SerializedData data = new SerializedData(snapshot.data);
        try {
            TLRPC.Message message = TLRPC.Message.TLdeserialize(data, data.readInt32(true), true);
            if (message == null) throw new IllegalArgumentException("Unreadable archived message");
            TLRPC.Photo photo = MessageObject.getPhoto(message);
            if (photo != null && photo.sizes != null) {
                for (TLRPC.PhotoSize size : photo.sizes) add(names, FileLoader.getAttachFileName(size));
            }
            TLRPC.Document document = MessageObject.getDocument(message);
            if (document != null) {
                add(names, FileLoader.getAttachFileName(document));
                if (document.thumbs != null) for (TLRPC.PhotoSize size : document.thumbs) add(names, FileLoader.getAttachFileName(size));
            }
            add(names, MessageObject.getFileName(message));
            if (snapshot.attachmentPath != null) {
                File attachment = new File(snapshot.attachmentPath);
                if (attachment.getCanonicalPath().startsWith(archiveRoot.getCanonicalPath() + File.separator)) add(names, attachment.getName());
            }
        } catch (Exception unreadable) {
            // Preserve uncertain media and the original row. Deleting that row removes this marker.
            names.add(UNKNOWN);
        } finally { data.cleanup(); }
        return names;
    }

    private static void add(Set<String> names, String name) {
        if (name != null && !name.isEmpty() && !name.equals(".") && !name.equals("..") && name.indexOf('/') < 0 && !name.equals(UNKNOWN)) names.add(name);
    }
}
