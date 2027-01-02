/* AyuGram archive media indexing, GNU GPL version 3 or later. */
package com.radolyn.ayugram.database;

import org.telegram.messenger.FileLoader;
import org.telegram.messenger.MessageObject;
import org.telegram.tgnet.SerializedData;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.tlgen.*;
import java.io.File;
import java.util.ArrayList;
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
            for (TLObject file : files(message)) add(names, FileLoader.getAttachFileName(file));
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

    /** Everything a message keeps in files. Capture uses the same list, a saved file must have an owner. */
    public static ArrayList<TLObject> files(TLRPC.Message message) {
        ArrayList<TLObject> files = new ArrayList<>();
        add(files, MessageObject.getPhoto(message), MessageObject.getDocument(message));
        if (message.rich_message != null) {
            for (TLRPC.Photo photo : message.rich_message.photos) add(files, photo, null);
            for (TLRPC.Document document : message.rich_message.documents) add(files, null, document);
        }
        TLRPC.MessageMedia media = MessageObject.getMedia(message);
        if (media != null) for (TLGen_MessageExtendedMedia item : media.extended_media) {
            // A preview of media that was not bought has no file.
            if (!(item instanceof TLGen_MessageExtendedMedia_messageExtendedMedia)) continue;
            TLRPC.MessageMedia paid = ((TLGen_MessageExtendedMedia_messageExtendedMedia) item).media;
            if (paid != null) add(files, paid.photo, paid.document);
        }
        return files;
    }

    private static void add(ArrayList<TLObject> files, TLRPC.Photo photo, TLRPC.Document document) {
        if (photo != null && photo.sizes != null) files.addAll(photo.sizes);
        if (document == null) return;
        files.add(document);
        if (document.thumbs != null) files.addAll(document.thumbs);
    }

    private static void add(Set<String> names, String name) {
        if (name != null && !name.isEmpty() && !name.equals(".") && !name.equals("..") && name.indexOf('/') < 0 && !name.equals(UNKNOWN)) names.add(name);
    }
}
