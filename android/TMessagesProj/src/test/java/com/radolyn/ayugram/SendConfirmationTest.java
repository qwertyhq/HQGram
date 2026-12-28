package com.radolyn.ayugram;

import org.junit.Test;
import static org.junit.Assert.*;

public class SendConfirmationTest {
    @Test public void classifyRecording() {
        assertEquals(-1, SendConfirmation.recording(false, false, false));
        assertEquals(-1, SendConfirmation.recording(false, true, true));
        assertEquals(SendConfirmation.VOICE, SendConfirmation.recording(false, true, false));
        assertEquals(SendConfirmation.ROUND, SendConfirmation.recording(true, false, false));
    }
}
