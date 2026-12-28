package com.radolyn.ayugram.rotation;

import org.junit.Test;
import static org.junit.Assert.*;

public class RotationPolicyTest {
    @Test public void floodAndRestart() {
        assertEquals(10800,RotationPolicy.interval(2));
        assertEquals(1800,RotationPolicy.interval(-1));
        assertEquals(3600,RotationPolicy.backoff(1800,5));
        assertEquals(15000,RotationPolicy.backoff(1800,15000));
        assertEquals(1900,RotationPolicy.resume(100,50,1800));
        assertEquals(3000,RotationPolicy.resume(100,3000,1800));
    }
    @Test public void orderAndManualOverrides() {
        assertEquals(0,RotationPolicy.next(1,2,false,0));
        assertEquals(1,RotationPolicy.next(0,2,true,0));
        assertEquals(0,RotationPolicy.next(1,2,true,0));
        assertTrue(RotationPolicy.manual("a","b",null));
        assertFalse(RotationPolicy.manual("a","b","b"));
        assertFalse(RotationPolicy.manual("one  two ","one two",null));
        assertTrue(RotationPolicy.manual("one two","onetwo",null));
    }
    @Test public void brokenServerIsNotARefusal() {
        assertTrue(RotationPolicy.temporary(500));
        assertTrue(RotationPolicy.temporary(-1000));
        assertFalse(RotationPolicy.temporary(400));
        assertFalse(RotationPolicy.temporary(420));
    }
}