package com.radolyn.ayugram.database;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import org.junit.Test;
import org.telegram.tgnet.TLRPC;
import org.telegram.tlgen.*;
import static org.junit.Assert.*;

public class AyuMediaOwnershipTest {
    private static TLRPC.Photo photo(TLRPC.PhotoSize size) {
        TLRPC.Photo photo = new TLRPC.TL_photo();
        photo.sizes.add(size);
        return photo;
    }

    private static TLRPC.Document document(TLRPC.PhotoSize thumb) {
        TLRPC.Document document = new TLRPC.TL_document();
        document.thumbs.add(thumb);
        return document;
    }

    private static TLGen_MessageExtendedMedia_messageExtendedMedia bought(TLRPC.MessageMedia media) {
        TLGen_MessageExtendedMedia_messageExtendedMedia item = new TLGen_MessageExtendedMedia_messageExtendedMedia();
        item.media = media;
        return item;
    }

    @Test public void everyBoughtPhotoAndVideoIsListed() {
        TLRPC.PhotoSize first = new TLRPC.TL_photoSize(), second = new TLRPC.TL_photoSize(), thumb = new TLRPC.TL_photoSize();
        TLRPC.Document video = document(thumb);
        TLRPC.MessageMedia one = new TLRPC.TL_messageMediaPhoto(), two = new TLRPC.TL_messageMediaPhoto(), three = new TLRPC.TL_messageMediaDocument();
        one.photo = photo(first);
        two.photo = photo(second);
        three.document = video;
        TLRPC.Message message = new TLRPC.TL_message();
        message.media = new TLRPC.TL_messageMediaPaidMedia();
        message.media.extended_media.add(bought(one));
        message.media.extended_media.add(new TLGen_MessageExtendedMedia_messageExtendedMediaPreview());
        message.media.extended_media.add(bought(two));
        message.media.extended_media.add(bought(three));
        assertEquals(new HashSet<>(Arrays.asList(first, second, video, thumb)), new HashSet<>(AyuMediaOwnership.files(message)));
    }

    @Test public void everyPhotoAndDocumentOfARichMessageIsListed() {
        TLRPC.PhotoSize first = new TLRPC.TL_photoSize(), second = new TLRPC.TL_photoSize(), thumb = new TLRPC.TL_photoSize();
        TLRPC.Document audio = document(thumb);
        TLRPC.Message message = new TLRPC.TL_message();
        message.rich_message = new TLGen_RichMessage();
        message.rich_message.photos = new ArrayList<>(Arrays.asList(photo(first), photo(second)));
        message.rich_message.documents = new ArrayList<>(Arrays.asList(audio));
        assertEquals(new HashSet<>(Arrays.asList(first, second, audio, thumb)), new HashSet<>(AyuMediaOwnership.files(message)));
    }

    @Test public void textHasNoFiles() {
        assertTrue(AyuMediaOwnership.files(new TLRPC.TL_message()).isEmpty());
    }
}
