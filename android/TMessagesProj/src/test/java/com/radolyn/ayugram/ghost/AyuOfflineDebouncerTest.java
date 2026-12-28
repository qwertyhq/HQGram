package com.radolyn.ayugram.ghost;

import org.junit.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.*;

public class AyuOfflineDebouncerTest {
    private static final class Runtime implements AyuOfflineDebouncer.Runtime {
        final Map<Integer, Long> users = new HashMap<>();
        final Map<Integer, Boolean> hidden = new HashMap<>();
        final ArrayList<Runnable> timers = new ArrayList<>();
        final ArrayList<Integer> sent = new ArrayList<>();

        Runtime() {
            users.put(0, 100L);
            users.put(1, 200L);
            hidden.put(0, true);
            hidden.put(1, true);
        }

        @Override public long userId(int account) { return users.getOrDefault(account, 0L); }
        @Override public boolean hideOnline(int account) { return hidden.getOrDefault(account, false); }
        @Override public void sendOffline(int account) { sent.add(account); }
        @Override public void post(Runnable action, long delay) {
            assertEquals(350L, delay);
            timers.add(action);
        }
        @Override public void cancel(Runnable action) { timers.remove(action); }

        void flush() {
            ArrayList<Runnable> current = new ArrayList<>(timers);
            timers.clear();
            for (Runnable action : current) action.run();
        }
    }

    @Test public void burstUsesOneBoundedTimerAndLaterSuccessCanSendAgain() {
        Runtime runtime = new Runtime();
        AyuOfflineDebouncer debounce = new AyuOfflineDebouncer(runtime);
        debounce.completed(0, 100, true);
        debounce.completed(0, 100, true);
        debounce.completed(0, 100, true);
        assertEquals(1, runtime.timers.size());
        runtime.flush();
        assertEquals(java.util.Arrays.asList(0), runtime.sent);
        debounce.completed(0, 100, true);
        runtime.flush();
        assertEquals(java.util.Arrays.asList(0, 0), runtime.sent);
    }

    @Test public void accountsHaveIndependentTimers() {
        Runtime runtime = new Runtime();
        AyuOfflineDebouncer debounce = new AyuOfflineDebouncer(runtime);
        debounce.completed(0, 100, true);
        debounce.completed(1, 200, true);
        assertEquals(2, runtime.timers.size());
        runtime.flush();
        assertEquals(java.util.Arrays.asList(0, 1), runtime.sent);
    }

    @Test public void failedRequestOrDisabledFlagDoesNotSchedule() {
        Runtime runtime = new Runtime();
        AyuOfflineDebouncer debounce = new AyuOfflineDebouncer(runtime);
        debounce.completed(0, 100, false);
        runtime.hidden.put(0, false);
        debounce.completed(0, 100, true);
        assertTrue(runtime.timers.isEmpty());
        runtime.flush();
        assertTrue(runtime.sent.isEmpty());
    }

    @Test public void logoutAndSlotReuseRejectOldSuccessAndOldTimer() {
        Runtime runtime = new Runtime();
        AyuOfflineDebouncer debounce = new AyuOfflineDebouncer(runtime);
        debounce.completed(0, 100, true);
        runtime.users.put(0, 300L);
        debounce.completed(0, 100, true);
        runtime.flush();
        assertTrue(runtime.sent.isEmpty());
        debounce.completed(0, 300, true);
        runtime.flush();
        assertEquals(java.util.Arrays.asList(0), runtime.sent);
        runtime.users.put(0, 0L);
        debounce.completed(0, 0, true);
        assertTrue(runtime.timers.isEmpty());
    }

    @Test public void turningOffBeforeTimerFiresSendsNothing() {
        Runtime runtime = new Runtime();
        AyuOfflineDebouncer debounce = new AyuOfflineDebouncer(runtime);
        debounce.completed(0, 100, true);
        runtime.hidden.put(0, false);
        runtime.flush();
        assertTrue(runtime.sent.isEmpty());
    }

    @Test public void configChangeCancelsTimerEvenIfSchedulerAlreadyDispatchedIt() {
        Runtime runtime = new Runtime();
        AyuOfflineDebouncer debounce = new AyuOfflineDebouncer(runtime);
        debounce.completed(0, 100, true);
        Runnable dispatched = runtime.timers.get(0);
        debounce.cancel(0);
        runtime.hidden.put(0, false);
        runtime.hidden.put(0, true);
        dispatched.run();
        assertTrue(runtime.sent.isEmpty());
    }
}
