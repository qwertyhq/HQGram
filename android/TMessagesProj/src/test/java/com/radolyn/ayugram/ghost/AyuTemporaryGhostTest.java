package com.radolyn.ayugram.ghost;

import org.junit.Test;

import static org.junit.Assert.*;

public class AyuTemporaryGhostTest {
    @Test public void viewerLeaseEndsOnCloseWithoutChangingSavedMaster() {
        AyuTemporaryGhost.State process = new AyuTemporaryGhost.State();
        assertFalse(process.isActive(100));
        AyuTemporaryGhost.Lease viewer = process.acquire(100);
        assertTrue(process.isActive(100));
        viewer.close();
        assertFalse(process.isActive(100));
    }

    @Test public void nestedViewersKeepGhostUntilBothClose() {
        AyuTemporaryGhost.State process = new AyuTemporaryGhost.State();
        AyuTemporaryGhost.Lease first = process.acquire(100);
        AyuTemporaryGhost.Lease second = process.acquire(100);
        first.close();
        first.close();
        assertTrue(process.isActive(100));
        second.close();
        assertFalse(process.isActive(100));
    }

    @Test public void accountsAndReusedAccountSlotsStayIndependent() {
        AyuTemporaryGhost.State process = new AyuTemporaryGhost.State();
        AyuTemporaryGhost.Lease viewer = process.acquire(100);
        assertFalse(process.isActive(200));
        AyuTemporaryGhost.Lease other = process.acquire(200);
        viewer.close();
        assertTrue(process.isActive(200));
        other.close();
    }

    @Test public void processDeathDropsTemporaryStateWithoutRestoreRecord() {
        AyuTemporaryGhost.State oldProcess = new AyuTemporaryGhost.State();
        oldProcess.acquire(100);
        oldProcess.acquire(200);
        AyuTemporaryGhost.State restarted = new AyuTemporaryGhost.State();
        assertTrue(oldProcess.isActive(100));
        assertFalse(restarted.isActive(100));
        assertFalse(restarted.isActive(200));
    }

    @Test public void anonymousUserCannotAcquireGhostForAnotherAccount() {
        AyuTemporaryGhost.State process = new AyuTemporaryGhost.State();
        process.acquire(0);
        assertFalse(process.isActive(0));
        assertFalse(process.isActive(100));
    }
}
