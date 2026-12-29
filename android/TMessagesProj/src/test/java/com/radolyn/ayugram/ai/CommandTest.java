package com.radolyn.ayugram.ai;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class CommandTest {
    @Test public void boundsAndOrder() {
        List<Command> list=new ArrayList<>();
        for (int n=0;n<20;n++) list.add(new Command("command "+n,"x".repeat(1000),n%2==0));
        Collections.swap(list,0,19);
        List<Command> copy=Command.decode(Command.encode(list));
        assertEquals(20,copy.size());
        assertEquals("command 19",copy.get(0).title);
        assertFalse(copy.get(0).message);
        assertTrue(copy.get(19).message);
        list.add(new Command("a".repeat(30),"y",true));
        assertThrows(IllegalArgumentException.class,() -> Command.encode(list));
        assertThrows(IllegalArgumentException.class,() -> new Command("a".repeat(31),"y",true));
        assertThrows(IllegalArgumentException.class,() -> new Command("a","y".repeat(1001),true));
        assertTrue(Command.decode("[]").isEmpty());
        for (String raw:new String[]{"", "[", "null", "[]{}", "[[3,4,true]]", "[[\"a\",\" \",false]]",
            "[".repeat(40000),"["+"[\"a\",\"b\",true],".repeat(20)+"[\"a\",\"b\",true]]"}) assertNull(Command.decode(raw));
    }
}
