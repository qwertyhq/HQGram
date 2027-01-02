package com.radolyn.ayugram.lock;

import org.junit.Test;
import static org.junit.Assert.*;

public class LockPolicyTest {
    @Test public void independentAccountsAndMigration() {
        LockPolicy first = new LockPolicy(), second = new LockPolicy();
        first.lock(-1);
        assertFalse(second.closed(-1,0));
        first.open(-1);
        assertTrue(first.migrate(-1,-2));
        assertTrue(first.closed(-2,0));
        assertFalse(first.migrate(-1,-2));
        first.background();
        assertTrue(first.closed(-1,1));
        first.open(-2);
        first.passcodeChanged(true);
        assertTrue(first.closed(-2,3));
        first.passcodeChanged(false);
        assertFalse(first.closed(-2,2));
    }

    @Test public void unlockingASupergroupForgetsItsOldGroup() {
        LockPolicy p = new LockPolicy();
        p.lock(-1);
        p.lock(-5);
        assertTrue(p.migrate(-1,-2));
        p.remove(-2,java.util.Arrays.asList(-1L));
        assertFalse(p.closed(-1,0));
        assertFalse(p.closed(-2,0));
        assertFalse(p.migrate(-1,-2));
        assertFalse(p.closed(-2,0));
        assertTrue(p.closed(-5,0));
    }

    @Test public void immediateAndDelayed() {
        LockPolicy p = new LockPolicy();
        p.lock(1);
        assertTrue(p.closed(1,0));
        p.open(1);
        p.leave(1,10);
        assertTrue(p.closed(1,10));
        p.mode = LockPolicy.FIVE_MINUTES;
        p.open(1);
        p.leave(1,20);
        p.leave(1,25);
        assertFalse(p.closed(1,300019));
        assertTrue(p.closed(1,300020));
        p.open(1);
        p.background();
        assertTrue(p.closed(1,300021));
    }

    @Test public void appLockOverridesEveryGrantAndDamagedStateFailsClosed() {
        LockPolicy p = new LockPolicy();
        p.mode = LockPolicy.BACKGROUND;
        p.lock(7);
        p.open(7);
        p.leave(7,0);
        assertFalse(p.closed(7,999999));
        p.background();
        assertTrue(p.closed(7,999999));
        p.unreadable = true;
        p.open(7);
        assertFalse(p.closed(7,1));
        assertTrue(p.closed(8,1));
        p.background();
        assertTrue(p.closed(7,1));
        p.recover();
        assertFalse(p.closed(8,1));
        p.lock(8);
        p.recover();
        assertTrue(p.closed(8,1));
    }

    @Test public void minimisingKeepsOnlyTheFiveMinutes() {
        LockPolicy p = new LockPolicy();
        p.lock(1);
        p.lock(2);
        for (int mode : new int[]{LockPolicy.EXIT, LockPolicy.BACKGROUND}) {
            p.mode = mode;
            p.open(1);
            p.minimise(10);
            assertTrue(p.closed(1,10));
        }
        p.mode = LockPolicy.FIVE_MINUTES;
        p.open(1);
        p.open(2);
        p.leave(2,5);
        p.minimise(10);
        assertFalse(p.closed(1,300009));
        assertTrue(p.closed(1,300010));
        assertTrue(p.closed(2,300005));
        p.open(1);
        p.minimise(400000);
        p.background();
        assertTrue(p.closed(1,400001));
    }
}
