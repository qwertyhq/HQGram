package com.radolyn.ayugram.ghost;

/** Enables the selected account before the caller starts the client. */
public final class AyuGhostLaunchPolicy {
    public static final String ACTION = "com.hqgram.messenger.ENTER_GHOST";
    public static final String SHORTCUT_ID = "ayu_enter_ghost";

    public interface Runtime {
        int loadSelectedAccount();
        void enableGhost(int account);
    }

    private AyuGhostLaunchPolicy() {}

    public static int recentLimit(int maximum) {
        return Math.max(0, maximum - 2);
    }

    public static int prepare(String action, Runtime runtime) {
        if (!ACTION.equals(action)) return -1;
        int account = runtime.loadSelectedAccount();
        runtime.enableGhost(account);
        return account;
    }
}
