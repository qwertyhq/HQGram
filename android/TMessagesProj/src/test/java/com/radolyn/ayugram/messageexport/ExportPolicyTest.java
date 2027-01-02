package com.radolyn.ayugram.messageexport;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class ExportPolicyTest {
    @Test public void restrictedChatsAndMessagesNeverExport() {
        assertTrue(ExportPolicy.allowed(1,1,false,false,false,false,false,false,false,false,false,false));
        for (int bit=0;bit<10;bit++) {
            boolean[] flags=new boolean[10];flags[bit]=true;
            assertFalse(ExportPolicy.allowed(1,1,flags[0],flags[1],flags[2],flags[3],flags[4],flags[5],flags[6],flags[7],flags[8],flags[9]));
        }
        assertFalse(ExportPolicy.allowed(1,2,false,false,false,false,false,false,false,false,false,false));
        assertFalse(ExportPolicy.allowed(0,0,false,false,false,false,false,false,false,false,false,false));
    }
    @Test public void hiddenTextNeverAppearsInExportText() {
        List<int[]> masks=List.of(new int[]{3,9},new int[]{6,12});
        assertEquals("abc█████████mnop",ExportPolicy.redact("abcdefghijklmnop",masks));
        assertEquals("████",ExportPolicy.redact("hide",List.of(new int[]{-100,100})));
        assertEquals("name",ExportPolicy.redact("name",List.of(new int[]{3,1})));
        assertFalse(ExportPolicy.redact("my password",List.of(new int[]{3,11})).contains("password"));
        assertEquals("x██y",ExportPolicy.redact("x😀y",List.of(new int[]{2,3})));
    }
    @Test public void onlyVisibleSavedTranscriptionsReplaceTheAttachmentLabel() {
        String raw="one secret";
        assertEquals("Voice",ExportPolicy.content(null,"Voice",raw,false));
        assertEquals("caption",ExportPolicy.content("caption","Voice",raw,false));
        CharSequence text=ExportPolicy.content(null,"Voice",raw,true);
        assertEquals(raw,text);
        String masked=ExportPolicy.redact(text.toString(),List.of(new int[]{4,10}));
        assertEquals("one ██████",masked);
        assertEquals("███ ██████",ExportPolicy.redact(masked,List.of(new int[]{0,3})));
        assertEquals("one ██████",ExportPolicy.redact(masked,List.of()));
    }
    @Test public void bitmapBudgetIsBoundedBeforeAllocation() {
        assertTrue(ExportPolicy.fits(1080,1800));
        assertFalse(ExportPolicy.fits(1080,20000));
        assertFalse(ExportPolicy.fits(0,100));
        assertFalse(ExportPolicy.fits(Integer.MAX_VALUE,Integer.MAX_VALUE));
    }
}
