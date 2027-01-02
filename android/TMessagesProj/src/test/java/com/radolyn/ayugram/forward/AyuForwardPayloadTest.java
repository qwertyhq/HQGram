package com.radolyn.ayugram.forward;

import org.junit.Test;
import org.telegram.messenger.SendMessagesHelper;
import org.telegram.tgnet.TLRPC;
import org.telegram.tlgen.TLGen_TranscriptionTimestamp;
import java.io.File;
import java.nio.file.Files;
import static org.junit.Assert.*;

public class AyuForwardPayloadTest {
    @Test public void copiedDocumentHasNoOriginalFileReferenceOrServerIdentity() throws Exception {
        TLRPC.TL_document source = new TLRPC.TL_document();
        source.id = 42; source.access_hash = 99; source.dc_id = 4;
        source.file_reference = new byte[] {1, 2, 3};
        source.mime_type = "video/mp4";
        TLRPC.TL_documentAttributeFilename name = new TLRPC.TL_documentAttributeFilename();
        name.file_name = "clip.mp4";
        source.attributes.add(name);
        File file = Files.createTempFile("ayu", ".mp4").toFile();
        Files.write(file.toPath(), new byte[] {8, 7, 6});
        TLRPC.TL_document copy = AyuForwardPayload.document(source, file, 1000);
        assertEquals(0, copy.id);
        assertEquals(0, copy.access_hash);
        assertArrayEquals(new byte[0], copy.file_reference);
        assertEquals(Integer.MIN_VALUE, copy.dc_id);
        assertEquals(3, copy.size);
        assertEquals(1000, copy.date);
        copy.attributes.clear();
        assertEquals(1, source.attributes.size());
        assertEquals(42, source.id);
        assertArrayEquals(new byte[] {1, 2, 3}, source.file_reference);
        file.delete();
    }

    @Test public void timersOneTimeAndPaidContentAreRejectedBeforeDispatch() {
        TLRPC.TL_message message = new TLRPC.TL_message();
        message.media = new TLRPC.TL_messageMediaDocument();
        assertTrue(AyuForwardPayload.allowed(message, false, false));
        assertFalse(AyuForwardPayload.allowed(message, true, false));
        message.ttl_period = 1;
        assertFalse(AyuForwardPayload.allowed(message, false, false));
        message.ttl_period = 0;
        message.ttl = 1;
        assertFalse(AyuForwardPayload.allowed(message, false, false));
        message.ttl = 0;
        message.media.ttl_seconds = Integer.MAX_VALUE;
        assertFalse(AyuForwardPayload.allowed(message, false, false));
        message.media.ttl_seconds = 0;
        message.paid_message_stars = 1;
        assertFalse(AyuForwardPayload.allowed(message, false, false));
        message.paid_message_stars = 0;
        message.media = new TLRPC.TL_messageMediaPaidMedia();
        assertFalse(AyuForwardPayload.allowed(message, false, false));
        message.media = null;
        message.ephemeralReceiverBotId = 1;
        assertFalse(AyuForwardPayload.allowed(message, false, false));
        assertFalse(AyuForwardPayload.allowed(new TLRPC.TL_messageService(), false, false));
    }

    @Test public void secretMessagesAreNeverCopyableEvenWithoutATimer() {
        TLRPC.TL_message message = new TLRPC.TL_message();
        assertFalse(AyuForwardPayload.allowed(message, false, true));
        message.grouped_id = 42;
        message.media = new TLRPC.TL_messageMediaDocument();
        assertFalse(AyuForwardPayload.allowed(message, false, true));
        assertTrue(AyuForwardPayload.allowed(message, false, false));
        assertFalse(AyuForwardPayload.allowed(new TLRPC.TL_message_secret(), false, false));
        assertFalse(AyuForwardPayload.allowed(new TLRPC.TL_message_secret_layer72(), false, false));
    }

    @Test public void transcriptionKeepsWordTimesButNeverExposesSpoilers() {
        TLRPC.TL_message message = new TLRPC.TL_message();
        message.transcribed = true;
        message.message = "hello";
        message.transcription_timestamps = new java.util.ArrayList<>();
        TLGen_TranscriptionTimestamp word = new TLGen_TranscriptionTimestamp();
        word.time_ms = 250;
        message.transcription_timestamps.add(word);
        SendMessagesHelper.SendMessageParams params = new SendMessagesHelper.SendMessageParams();
        AyuForwardPayload.copyTranscription(message, params);
        assertTrue(params.transcribed);
        assertEquals(250, params.transcription_timestamps.get(0).time_ms);
        assertNotSame(message.transcription_timestamps, params.transcription_timestamps);
        message.entities.add(new TLRPC.TL_messageEntitySpoiler());
        assertFalse(AyuForwardPayload.allowed(message, false, false));
        message.transcribed = false;
        assertTrue(AyuForwardPayload.allowed(message, false, false));
    }

    @Test public void unsupportedPollsAndRichMessagesAreNotPartiallyCopied() {
        TLRPC.TL_message message = new TLRPC.TL_message();
        message.media = new TLRPC.TL_messageMediaPoll();
        assertFalse(AyuForwardPayload.supported(message));
        message.media = new TLRPC.TL_messageMediaWebPage();
        assertTrue(AyuForwardPayload.supported(message));
        message.media = new TLRPC.TL_messageMediaDocument();
        assertTrue(AyuForwardPayload.supported(message));
    }
}
