package com.radolyn.ayugram;

import org.junit.Test;
import java.util.HashMap;
import static org.junit.Assert.*;

public class AyuGhostSettingsTest {
    private static class Memory implements AyuGhostSettings.Store {
        final HashMap<String, Boolean> values = new HashMap<>();
        public boolean get(String key, boolean fallback) { return values.getOrDefault(key, fallback); }
        public void put(String key, boolean value) { values.put(key, value); }
    }
    @Test public void migrationPreservesEveryLegacyCombination() {
        for (int mask = 0; mask < 32; mask++) {
            Memory store = new Memory();
            boolean master = (mask & 1) != 0;
            store.put("MASTER", master);
            for (int bit = 0; bit < 4; bit++) store.put(AyuGhostSettings.KEYS[bit], (mask & (2 << bit)) != 0);
            AyuGhostSettings.migrate(store);
            for (int bit = 0; bit < 4; bit++) assertEquals(master && (mask & (2 << bit)) != 0, AyuGhostSettings.hidden(store, bit));
            assertEquals(master, store.get("MASTER", false));
        }
    }
    @Test public void newAccountStartsWithGhostOff() {
        Memory store = new Memory();
        AyuGhostSettings.migrate(store);
        for (int bit = 0; bit < 4; bit++) assertFalse(AyuGhostSettings.hidden(store, bit));
        assertFalse(store.get("MASTER", false));
    }
    @Test public void masterLeavesBothKindsOfLockedValueAlone() {
        Memory store = new Memory();
        AyuGhostSettings.migrate(store);
        AyuGhostSettings.setHidden(store, 0, true);
        AyuGhostSettings.setLocked(store, 0, true);
        AyuGhostSettings.setLocked(store, 1, true);
        AyuGhostSettings.setMaster(store, true);
        assertTrue(AyuGhostSettings.hidden(store, 0));
        assertFalse(AyuGhostSettings.hidden(store, 1));
        assertTrue(AyuGhostSettings.hidden(store, 2));
        AyuGhostSettings.setMaster(store, false);
        assertTrue(AyuGhostSettings.hidden(store, 0));
        assertFalse(AyuGhostSettings.hidden(store, 1));
        assertFalse(AyuGhostSettings.hidden(store, 2));
    }
    @Test public void migrationIsIdempotentAndDoesNotTouchOtherPreferences() {
        Memory store = new Memory();
        store.put("DELETED", false);
        store.put("FORWARD", true);
        AyuGhostSettings.migrate(store);
        AyuGhostSettings.setHidden(store, 1, true);
        AyuGhostSettings.migrate(store);
        assertTrue(AyuGhostSettings.hidden(store, 1));
        assertFalse(store.get("DELETED", true));
        assertTrue(store.get("FORWARD", false));
    }
    @Test public void customProfileSurvivesMigrationAndMasterOffOn() {
        Memory store = new Memory();
        store.put("TYPING", false);
        AyuGhostSettings.migrate(store);
        AyuGhostSettings.setMaster(store, true);
        assertFalse(AyuGhostSettings.hidden(store, 3));
        assertTrue(AyuGhostSettings.hidden(store, 0));
        AyuGhostSettings.setMaster(store, false);
        AyuGhostSettings.setMaster(store, true);
        assertFalse(AyuGhostSettings.hidden(store, 3));
        assertTrue(AyuGhostSettings.hidden(store, 0));
    }
    @Test public void temporaryMasterRespectsLocksWithoutChangingPreferences() {
        Memory store = new Memory();
        AyuGhostSettings.migrate(store);
        AyuGhostSettings.setLocked(store, 0, true);
        assertFalse(AyuGhostSettings.hidden(store, 0, true));
        assertTrue(AyuGhostSettings.hidden(store, 2, true));
        assertFalse(AyuGhostSettings.hidden(store, 2));
    }
}
