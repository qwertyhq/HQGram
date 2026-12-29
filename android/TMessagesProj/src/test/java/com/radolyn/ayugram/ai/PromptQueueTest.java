package com.radolyn.ayugram.ai;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class PromptQueueTest {
    @Test public void shortWindowNeverSilentlyDropsFirstQueuedQuestion() {
        var a=ReadTools.message("user","first");
        var b=ReadTools.message("user","second");
        var rows=new ArrayList<>(List.of(ReadTools.message("user","old"),a,b));
        assertThrows(IllegalArgumentException.class,()->ReadTools.fit(rows,b.toString().length()+3,a));
        assertSame(a,rows.get(0));
        assertEquals(2,rows.size());
    }

    @Test public void capturesFilesAndTopicsAtSubmissionAndDrainsOnlyOnce() {
        PromptQueue q=new PromptQueue();
        Attachment f=new Attachment();
        List<Attachment> files=new ArrayList<>(List.of(f));
        Map<Long,Integer> chats=new LinkedHashMap<>();
        chats.put(-3L,12);
        q.offer("first",files,chats);
        chats.clear();files.clear();
        q.offer("second",files,chats);
        q.offer("third",files,chats);
        q.items.remove(1);
        List<Conversation.Turn> turns=q.drain();
        assertEquals(2,turns.size());
        assertEquals("first",turns.get(0).question);
        assertEquals(Map.of(-3L,12),turns.get(0).contextChats);
        assertSame(f,turns.get(0).files.get(0));
        assertEquals("third",turns.get(1).question);
        assertTrue(turns.get(1).contextChats.isEmpty());
        assertTrue(q.drain().isEmpty());
    }

    @Test public void fullQueueRejectsWithoutLosingExistingItemsAndRestoresInOrder() {
        PromptQueue q=new PromptQueue();
        Attachment f=new Attachment();
        for(int i=1;i<=10;i++)assertTrue(q.offer("message "+i,List.of(f),Map.of()));
        assertTrue(q.full());
        assertFalse(q.offer("lost",List.of(),Map.of()));
        PromptQueue.Draft draft=q.restore();
        assertEquals(10,draft.files.size());
        assertTrue(draft.text.startsWith("message 1\n\nmessage 2"));
        assertTrue(draft.text.endsWith("message 10"));
        assertFalse(q.full());
        assertTrue(q.restore().text.isEmpty());
    }
}
