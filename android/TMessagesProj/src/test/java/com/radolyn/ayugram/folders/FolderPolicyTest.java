package com.radolyn.ayugram.folders;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class FolderPolicyTest {
    @Test public void roleRequiresGroupOrChannelAndIncludesCreator() {
        assertFalse(FolderPolicy.supports(1|2|16));
        assertTrue(FolderPolicy.supports(4));
        assertTrue(FolderPolicy.supports(8));
        assertEquals(0,FolderPolicy.effective(1,1));
        assertEquals(1,FolderPolicy.effective(4,1));
        assertEquals(0,FolderPolicy.effective(4,9));
        assertTrue(FolderPolicy.role(1,true,false));
        assertTrue(FolderPolicy.role(1,false,true));
        assertFalse(FolderPolicy.role(1,false,false));
        assertTrue(FolderPolicy.role(0,false,false));
    }

    @Test public void explicitSelectionAndExclusionKeepNativePriority() {
        assertTrue(FolderPolicy.includes(4,4,false,false,true,false,false,false));
        assertFalse(FolderPolicy.includes(4,4,false,false,true,true,true,false));
        assertFalse(FolderPolicy.includes(4,4,false,false,false,false,false,false));
        assertTrue(FolderPolicy.includes(4,4,false,false,false,false,true,false));
        assertFalse(FolderPolicy.includes(4,8,false,false,false,false,true,false));
        assertFalse(FolderPolicy.includes(4|128,4,true,false,false,false,true,false));
        assertFalse(FolderPolicy.includes(4|32,4,false,true,false,false,true,false));
    }

    @Test public void mutedExplicitChatAndMentionsDoNotInflateSoundOnlyCounter() {
        var rows=List.of(
            new FolderPolicy.Row(1,1,1,false,true,true),
            new FolderPolicy.Row(-2,4,1,false,true,true),
            new FolderPolicy.Row(-3,4,1,false,false,false),
            new FolderPolicy.Row(-4,4,1,true,false,true));
        assertEquals(2,FolderPolicy.count(rows,31,Set.of(1L,-2L),Set.of(),false,true));
        assertEquals(1,FolderPolicy.count(rows,4,Set.of(),Set.of(),true,true));
        assertEquals(2,FolderPolicy.count(rows,4,Set.of(),Set.of(),true,false));
        assertEquals(0,FolderPolicy.count(rows,4|128,Set.of(),Set.of(),true,true));
        assertEquals(0,FolderPolicy.count(rows,31,Set.of(),Set.of(-3L,-4L),false,true));
    }

    @Test public void ownerKeepsRuleWhenSlotChanges() {
        assertEquals(FolderPolicy.storageName(123),FolderPolicy.storageName(123));
        assertNotEquals(FolderPolicy.storageName(123),FolderPolicy.storageName(456));
    }

    @Test public void unreadCountsKeepWeightsAndSeparateAccounts() {
        var a=List.of(new FolderPolicy.Row(1,1,3,false,false,true));
        var b=List.of(new FolderPolicy.Row(1,1,1,false,true,true));
        assertEquals(3,FolderPolicy.count(a,31,Set.of(),Set.of(),false,true));
        assertEquals(0,FolderPolicy.count(b,31,Set.of(),Set.of(),false,true));
        assertEquals(3,FolderPolicy.count(a,31,Set.of(),Set.of(),false,true));
    }
}
