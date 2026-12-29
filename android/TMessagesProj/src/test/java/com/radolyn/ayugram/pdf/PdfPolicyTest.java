package com.radolyn.ayugram.pdf;

import org.junit.Test;
import static org.junit.Assert.*;

public class PdfPolicyTest {
    @Test public void oversizedAndInvalidPagesCannotAllocate() {
        for (int[] page:new int[][]{{0,1},{1,0},{-1,2},{50001,2},{2,Integer.MAX_VALUE}})
            assertThrows(IllegalArgumentException.class,()->PdfPolicy.size(page[0],page[1],1080));
        for (int[] page:new int[][]{{612,792},{50000,50000},{1,50000},{50000,1}}) {
            int[] size=PdfPolicy.size(page[0],page[1],50000);
            assertTrue(size[0]>0 && size[1]>0);
            assertTrue(size[0]<=PdfPolicy.MAX_SIDE && size[1]<=PdfPolicy.MAX_SIDE);
            assertTrue((long)size[0]*size[1]<=PdfPolicy.MAX_PIXELS);
        }
        assertFalse(PdfPolicy.bitmap(100000,100000));
        assertFalse(PdfPolicy.bitmap(0,100));
        assertTrue(PdfPolicy.frame(100,50,100*50*4+8));
        assertFalse(PdfPolicy.frame(100,50,100*50*4+7));
        assertFalse(PdfPolicy.frame(100000,100000,1));
        assertFalse(PdfPolicy.frame(100,50,100*50*4+9));
    }
    @Test public void pageNavigationRejectsWrongPagesAndOverflow() {
        assertEquals(0,PdfPolicy.page("1",200));
        assertEquals(199,PdfPolicy.page("200",200));
        for (String page:new String[]{"0","-1","201","2147483648","1x",""," 1","1.0"})
            assertThrows(IllegalArgumentException.class,()->PdfPolicy.page(page,200));
    }
    @Test public void copiedTextRespectsTheOriginalProtection() {
        assertTrue(PdfPolicy.copy(true,false,false,false,false));
        assertFalse(PdfPolicy.copy(false,false,false,false,false));
        assertFalse(PdfPolicy.copy(true,true,false,false,false));
        assertFalse(PdfPolicy.copy(true,false,true,false,false));
        assertFalse(PdfPolicy.copy(true,false,false,true,false));
        assertFalse(PdfPolicy.copy(true,false,false,false,true));
    }
    @Test public void transportAndDocumentLimitsAreBounded() {
        assertTrue(PdfPolicy.file(8));
        assertFalse(PdfPolicy.file(0));
        assertFalse(PdfPolicy.file(PdfPolicy.MAX_FILE+1));
        assertTrue(PdfPolicy.count(1));
        assertTrue(PdfPolicy.count(10000));
        assertFalse(PdfPolicy.count(0));
        assertFalse(PdfPolicy.count(10001));
        assertEquals("abc",PdfPolicy.text("abc"));
        assertEquals(PdfPolicy.MAX_TEXT,PdfPolicy.text("a".repeat(PdfPolicy.MAX_TEXT+5)).length());
    }
}
