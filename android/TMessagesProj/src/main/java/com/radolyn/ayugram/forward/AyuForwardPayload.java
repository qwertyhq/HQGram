/* AyuGram forwarding metadata, adapted from AyuGram in NagramXF, GNU GPL version 3 or later. */
package com.radolyn.ayugram.forward;

import org.telegram.messenger.SendMessagesHelper;
import org.telegram.tgnet.TLRPC;
import java.io.File;
import java.util.ArrayList;

final class AyuForwardPayload {
    private AyuForwardPayload() {}

    static boolean allowed(TLRPC.Message source, boolean scheduled, boolean encrypted) {
        // A saved transcript is displayed without entity spans on the receiving device.
        if (source != null && source.transcribed && source.entities != null) {
            for (TLRPC.MessageEntity entity : source.entities) {
                if (entity instanceof TLRPC.TL_messageEntitySpoiler) return false;
            }
        }
        return source != null && !encrypted && !scheduled && !(source instanceof TLRPC.TL_messageService)
                && !(source instanceof TLRPC.TL_message_secret || source instanceof TLRPC.TL_message_secret_layer72)
                && source.ttl == 0 && source.ttl_period == 0 && source.paid_message_stars == 0
                && source.ephemeralReceiverBotId == 0
                && (source.media == null || source.media.ttl_seconds == 0)
                && !(source.media instanceof TLRPC.TL_messageMediaPaidMedia);
    }

    static void copyTranscription(TLRPC.Message source, SendMessagesHelper.SendMessageParams params) {
        params.transcribed = source.transcribed;
        params.transcription_timestamps = source.transcription_timestamps == null ? null : new ArrayList<>(source.transcription_timestamps);
    }

    static boolean supported(TLRPC.Message source) {
        if (source.rich_message != null) return false;
        TLRPC.MessageMedia media = source.media;
        return media == null || media instanceof TLRPC.TL_messageMediaEmpty
                || media instanceof TLRPC.TL_messageMediaWebPage || media instanceof TLRPC.TL_messageMediaDocument
                || media instanceof TLRPC.TL_messageMediaPhoto || media instanceof TLRPC.TL_messageMediaContact
                || media instanceof TLRPC.TL_messageMediaGeo || media instanceof TLRPC.TL_messageMediaVenue;
    }

    /** A zero document ID forces a new upload through Telegram's standard streaming uploader. */
    static TLRPC.TL_document document(TLRPC.Document source, File file, int date) {
        TLRPC.TL_document copy = new TLRPC.TL_document();
        copy.flags = source.flags;
        copy.file_reference = new byte[0];
        copy.dc_id = Integer.MIN_VALUE;
        copy.date = date;
        copy.size = file.length();
        copy.mime_type = source.mime_type;
        copy.file_name = source.file_name;
        copy.file_name_fixed = source.file_name_fixed;
        copy.attributes = new ArrayList<>(source.attributes);
        copy.thumbs = new ArrayList<>(source.thumbs);
        copy.video_thumbs = new ArrayList<>(source.video_thumbs);
        return copy;
    }
}
