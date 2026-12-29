package com.radolyn.ayugram.ai;

import org.junit.Test;
import static org.junit.Assert.*;

public class AssistantVoiceTest {
    @Test public void stopsImmediatelyForEachInterruption() {
        assertFalse(VoiceGuard.interrupted(false,false,false,true,0,599999));
        assertTrue(VoiceGuard.interrupted(true,false,false,true,0,10));
        assertTrue(VoiceGuard.interrupted(false,true,false,true,0,10));
        assertTrue(VoiceGuard.interrupted(false,false,true,true,0,10));
        assertTrue(VoiceGuard.interrupted(false,false,false,false,0,10));
        assertTrue(VoiceGuard.interrupted(false,false,false,true,0,600000));
    }
    @Test public void pendingPermissionCanResumeOnlyOnce() {
        VoiceGuard guard=new VoiceGuard();
        assertTrue(guard.request());
        assertFalse(guard.request());
        guard.pause(true);
        assertTrue(guard.pending());
        assertTrue(guard.consume());
        assertFalse(guard.consume());
    }
    @Test public void leavingScreenCancelsPendingStart() {
        VoiceGuard guard=new VoiceGuard();guard.request();guard.pause(false);
        assertFalse(guard.consume());
        assertTrue(guard.request());guard.cancel();assertFalse(guard.pending());
    }
}
