package com.radolyn.ayugram.ai;

import org.junit.Test;
import static org.junit.Assert.*;
import static com.radolyn.ayugram.ai.Mascot.Pose.*;

public class MascotTest {
    @Test public void onlyKnownIdsAreRestored() {
        for (Mascot m:Mascot.values()) assertEquals(m,Mascot.from(m.id));
        assertEquals(Mascot.PLANET,Mascot.from(null));
        assertEquals(Mascot.PLANET,Mascot.from(""));
        assertEquals(Mascot.PLANET,Mascot.from("other"));
    }

    @Test public void workAndPermission() {
        assertEquals(THINK,Mascot.pose(true,false,false,false,0,100));
        assertEquals(HELLO,Mascot.pose(true,true,false,false,0,100));
        assertEquals(HELLO,Mascot.pose(false,false,false,true,0,100));
    }

    @Test public void oldConversationAndFailure() {
        assertEquals(HELLO,Mascot.pose(false,false,false,false,0,100));
        assertEquals(SORRY,Mascot.pose(false,false,true,false,0,100000));
        assertEquals(THINK,Mascot.pose(true,false,true,false,0,100001));
    }

    @Test public void successExpiresAndNewRequestTakesPrecedence() {
        long until=100+Mascot.HAPPY_MS;
        assertEquals(HAPPY,Mascot.pose(false,false,false,false,until,100));
        assertEquals(HAPPY,Mascot.pose(false,false,false,false,until,2599));
        assertEquals(HELLO,Mascot.pose(false,false,false,false,until,2600));
        assertEquals(THINK,Mascot.pose(true,false,false,false,until,101));
        assertEquals(HELLO,Mascot.pose(true,true,false,false,until,102));
        assertEquals(HELLO,Mascot.pose(false,false,false,true,until,103));
    }
}
