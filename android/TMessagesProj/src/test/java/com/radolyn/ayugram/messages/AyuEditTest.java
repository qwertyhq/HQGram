package com.radolyn.ayugram.messages;

import org.junit.Test;
import org.telegram.tgnet.TLRPC;
import org.telegram.tlgen.*;
import static org.junit.Assert.*;

public class AyuEditTest {
    private static TLRPC.Message message(String text, int edited, TLRPC.MessageMedia media) {
        TLRPC.Message message = new TLRPC.TL_message();
        message.message = text;
        message.edit_date = edited;
        message.media = media;
        return message;
    }

    private static TLRPC.Photo photo(long id) {
        TLRPC.Photo photo = new TLRPC.TL_photo();
        photo.id = id;
        return photo;
    }

    private static TLRPC.MessageMedia link(long photo) {
        TLRPC.MessageMedia media = new TLRPC.TL_messageMediaWebPage();
        media.webpage = new TLGen_WebPage_webPage();
        media.webpage.photo = photo(photo);
        return media;
    }

    private static TLRPC.MessageMedia picture(long photo) {
        TLRPC.MessageMedia media = new TLRPC.TL_messageMediaPhoto();
        media.photo = photo(photo);
        return media;
    }

    @Test public void loadedLinkPreviewIsNotAnEdit() {
        assertFalse(AyuMessagesController.shouldSaveEdit(message("a", 0, link(1)), message("a", 0, link(2))));
        assertFalse(AyuMessagesController.shouldSaveEdit(message("a", 9, link(1)), message("a", 9, link(2))));
    }

    @Test public void everythingElseIsKeptEvenWithinTheSameSecond() {
        assertTrue(AyuMessagesController.shouldSaveEdit(message("a", 9, link(1)), message("b", 9, link(1))));
        assertTrue(AyuMessagesController.shouldSaveEdit(message("a", 9, link(1)), message("a", 9, null)));
        assertTrue(AyuMessagesController.shouldSaveEdit(message("a", 9, picture(1)), message("a", 9, picture(2))));
        assertTrue(AyuMessagesController.shouldSaveEdit(message("a", 0, picture(1)), message("b", 0, picture(1))));
    }

    @Test public void editOfTheLinkIsKept() {
        assertTrue(AyuMessagesController.shouldSaveEdit(message("a", 0, link(1)), message("a", 9, link(2))));
        assertFalse(AyuMessagesController.shouldSaveEdit(message("a", 0, link(1)), message("a", 9, link(1))));
    }
}
