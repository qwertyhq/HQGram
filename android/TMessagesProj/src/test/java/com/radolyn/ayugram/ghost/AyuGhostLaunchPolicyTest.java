package com.radolyn.ayugram.ghost;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class AyuGhostLaunchPolicyTest {
    @Test public void recentChatsOnlyUseSlotsAfterGhostAndCompose() {
        assertEquals(0, AyuGhostLaunchPolicy.recentLimit(1));
        assertEquals(0, AyuGhostLaunchPolicy.recentLimit(2));
        assertEquals(2, AyuGhostLaunchPolicy.recentLimit(4));
        assertEquals(3, AyuGhostLaunchPolicy.recentLimit(5));
    }

    @Test
    public void loadsSelectedAccountBeforePersistingGhost() {
        List<String> events = new ArrayList<>();
        int account = AyuGhostLaunchPolicy.prepare(AyuGhostLaunchPolicy.ACTION, new AyuGhostLaunchPolicy.Runtime() {
            @Override public int loadSelectedAccount() { events.add("load selected"); return 2; }
            @Override public void enableGhost(int selected) { events.add("persist " + selected); }
        });
        assertEquals(2, account);
        assertEquals(Arrays.asList("load selected", "persist 2"), events);
    }

    @Test
    public void ordinaryLaunchDoesNotLoadOrChangePreferences() {
        AyuGhostLaunchPolicy.Runtime runtime = new AyuGhostLaunchPolicy.Runtime() {
            @Override public int loadSelectedAccount() { fail("ordinary launch loaded account"); return 0; }
            @Override public void enableGhost(int account) { fail("ordinary launch changed ghost"); }
        };
        assertEquals(-1, AyuGhostLaunchPolicy.prepare(null, runtime));
        assertEquals(-1, AyuGhostLaunchPolicy.prepare("android.intent.action.MAIN", runtime));
        assertEquals(-1, AyuGhostLaunchPolicy.prepare("new_dialog", runtime));
    }

    @Test
    public void repeatedShortcutKeepsEnablingInsteadOfToggling() {
        boolean[] enabled = { false };
        AyuGhostLaunchPolicy.Runtime runtime = new AyuGhostLaunchPolicy.Runtime() {
            @Override public int loadSelectedAccount() { return 0; }
            @Override public void enableGhost(int account) { enabled[0] = true; }
        };
        AyuGhostLaunchPolicy.prepare(AyuGhostLaunchPolicy.ACTION, runtime);
        AyuGhostLaunchPolicy.prepare(AyuGhostLaunchPolicy.ACTION, runtime);
        assertTrue(enabled[0]);
    }
}
