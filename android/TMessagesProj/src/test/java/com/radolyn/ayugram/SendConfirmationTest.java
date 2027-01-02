package com.radolyn.ayugram;

import org.junit.Test;
import java.util.HashMap;
import static org.junit.Assert.*;

public class SendConfirmationTest {
    @Test public void classifyRecording() {
        assertEquals(-1, SendConfirmation.recording(false, false, false));
        assertEquals(-1, SendConfirmation.recording(false, true, true));
        assertEquals(SendConfirmation.VOICE, SendConfirmation.recording(false, true, false));
        assertEquals(SendConfirmation.ROUND, SendConfirmation.recording(true, false, false));
    }

    @Test public void onlyFilesOfAnAlbumAreGrouped() {
        HashMap<String, String> params = new HashMap<>();
        assertFalse(SendConfirmation.grouped(null));
        assertFalse(SendConfirmation.grouped(params));
        params.put("groupId", "0");
        assertFalse(SendConfirmation.grouped(params));
        params.put("groupId", "-42");
        assertTrue(SendConfirmation.grouped(params));
    }
}
