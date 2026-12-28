package com.radolyn.ayugram;

/** Pure preference policy. Legacy option keys keep the user's chosen master profile. */
final class AyuGhostSettings {
    static final String[] KEYS = {"READ", "STORIES", "ONLINE", "TYPING"};
    private static final String MIGRATED = "GHOST_CONTROLS_V1";

    interface Store {
        boolean get(String key, boolean fallback);
        void put(String key, boolean value);
    }

    static void migrate(Store store) {
        if (store.get(MIGRATED, false)) return;
        boolean master = store.get("MASTER", false);
        for (int i = 0; i < KEYS.length; i++) {
            store.put(activeKey(i), master && store.get(KEYS[i], true));
        }
        store.put(MIGRATED, true);
    }

    static boolean hidden(Store store, int index) {
        return store.get(activeKey(index), false);
    }

    static boolean hidden(Store store, int index, boolean temporaryMaster) {
        return temporaryMaster && !locked(store, index) ? store.get(KEYS[index], true) : hidden(store, index);
    }

    static void setHidden(Store store, int index, boolean hidden) {
        store.put(activeKey(index), hidden);
        store.put(KEYS[index], hidden);
    }

    static boolean locked(Store store, int index) {
        return store.get("LOCK_" + KEYS[index], false);
    }

    static void setLocked(Store store, int index, boolean locked) {
        store.put("LOCK_" + KEYS[index], locked);
    }

    static void setMaster(Store store, boolean enabled) {
        store.put("MASTER", enabled);
        for (int i = 0; i < KEYS.length; i++) {
            if (!locked(store, i)) store.put(activeKey(i), enabled && store.get(KEYS[i], true));
        }
    }

    private static String activeKey(int index) {
        return "HIDDEN_" + KEYS[index];
    }
}
