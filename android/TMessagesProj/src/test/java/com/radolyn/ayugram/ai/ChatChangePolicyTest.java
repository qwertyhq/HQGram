package com.radolyn.ayugram.ai;
import java.util.*;
import org.junit.Test;
import org.telegram.tlgen.*;
import static org.junit.Assert.*;

public class ChatChangePolicyTest {
    @Test public void folderIconUsesTelegramFlagWithoutChangingOtherFlags() {
        var filter=new TLGen_DialogFilter_dialogFilter();
        filter.flags=3;
        ChatChanges.icon(filter,"📁");
        assertEquals(3|(1<<25),filter.flags);
        assertEquals("📁",filter.emoticon);
    }
    @Test public void hundredChatsDoNotExpireWhenTwentyGetNewMessages() {
        for (String kind:List.of("add_to_folder","remove_from_folder","leave","mark_read","mark_unread")) {
            for (int i=0;i<100;i++)
                assertEquals(ChatChangePolicy.stamp(kind,true,false,5),ChatChangePolicy.stamp(kind,true,false,i<20?6:5));
        }
        assertNotEquals(ChatChangePolicy.stamp("mark_read",true,false,5),ChatChangePolicy.stamp("mark_read",true,true,5));
        for (String kind:List.of("clear_history","delete_chat")) {
            assertNotEquals(ChatChangePolicy.stamp(kind,true,false,5),ChatChangePolicy.stamp(kind,true,false,6));
            assertEquals(ChatChangePolicy.stamp(kind,false,false,5),ChatChangePolicy.stamp(kind,false,false,6));
        }
    }

    @Test public void onlyOwnerSelectedCandidatesCanRun() {
        Set<Long> candidates=Set.of(1L,2L,3L);
        assertFalse(ChatChangePolicy.selection(candidates,Set.of(),true,30));
        assertTrue(ChatChangePolicy.selection(candidates,Set.of(2L),true,30));
        assertFalse(ChatChangePolicy.selection(candidates,Set.of(9L),true,30));
        assertFalse(ChatChangePolicy.selection(new HashSet<>(Collections.nCopies(31,1L)),Set.of(1L),true,0));
        Set<Long> many=new HashSet<>();for(long n=1;n<=31;n++)many.add(n);
        assertFalse(ChatChangePolicy.selection(many,Set.of(1L),true,30));
    }
    @Test public void creatorCannotLeaveOrDeleteOwnCommunity() {
        for (String action:List.of("leave","delete_chat")) {
            assertEquals("owner",ChatChangePolicy.removal(action,false,false,true,true,true));
            assertNull(ChatChangePolicy.removal(action,false,false,true,false,true));
        }
        assertNull(ChatChangePolicy.removal("clear_history",false,false,true,true,true));
        assertEquals("unavailable",ChatChangePolicy.removal("clear_history",true,false,false,false,true));
        assertEquals("unavailable",ChatChangePolicy.removal("block",false,true,false,false,true));
        assertEquals("cannot leave",ChatChangePolicy.removal("leave",false,false,false,false,true));
        assertEquals("cannot block",ChatChangePolicy.removal("block",false,false,true,false,true));
    }
    @Test public void bothSidesOnlyWhenTelegramAllowsWholeHistory() {
        assertTrue(ChatChangePolicy.revoke(true,true,false,false,true,Integer.MAX_VALUE,false));
        assertFalse(ChatChangePolicy.revoke(true,true,false,false,true,86400,false));
        assertFalse(ChatChangePolicy.revoke(true,true,true,false,true,Integer.MAX_VALUE,false));
        assertFalse(ChatChangePolicy.revoke(false,true,false,false,true,Integer.MAX_VALUE,false));
        assertTrue(ChatChangePolicy.revoke(true,false,false,true,false,0,true));
        assertFalse(ChatChangePolicy.revoke(true,false,false,true,false,0,false));
    }
    @Test public void pinLimitIncludesExistingAndNewPins() {
        assertTrue(ChatChangePolicy.pins(4,1,5));
        assertFalse(ChatChangePolicy.pins(4,2,5));
        assertFalse(ChatChangePolicy.pins(0,1,0));
    }
    @Test public void undoRefusesManualChangeAndRunsOnlyOnce() {
        String[] live={"after"};int[] count={0};
        ChatChangePolicy.Undo undo=new ChatChangePolicy.Undo();
        undo.add(()->live[0].equals("after"),()->{live[0]="before";count[0]++;});
        live[0]="manual";
        assertFalse(undo.run());assertEquals(0,count[0]);
        live[0]="after";
        assertFalse(undo.run());assertEquals("after",live[0]);
    }
    @Test public void undoChecksEveryChatBeforeTouchingAny() {
        boolean[] valid={true,false};int[] count={0};
        ChatChangePolicy.Undo undo=new ChatChangePolicy.Undo();
        undo.add(()->valid[0],()->count[0]++);undo.add(()->valid[1],()->count[0]++);
        assertFalse(undo.run());assertEquals(0,count[0]);
        ChatChangePolicy.Undo another=new ChatChangePolicy.Undo();
        another.add(()->true,()->count[0]++);assertTrue(another.run());assertEquals(1,count[0]);
        assertFalse(another.run());assertEquals(1,count[0]);
    }
    @Test public void folderNameAndLimitCheckedBeforeShowing() {
        assertTrue(ChatChangePolicy.name("Работа"));
        assertFalse(ChatChangePolicy.name(""));assertFalse(ChatChangePolicy.name("1234567890123"));
        assertFalse(ChatChangePolicy.name("Work\nHidden"));
        assertTrue(ChatChangePolicy.folder(false,false,9,10,5,100));
        assertFalse(ChatChangePolicy.folder(false,false,10,10,5,100));
        assertFalse(ChatChangePolicy.folder(true,true,10,10,5,100));
        assertFalse(ChatChangePolicy.folder(true,false,10,10,101,100));
    }
}
