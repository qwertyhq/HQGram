package com.radolyn.ayugram.export;

import static org.junit.Assert.*;
import org.junit.Test;

public class ExportFormatTest {
    @Test public void hostileContent() {
        assertEquals("&lt;img src=&quot;x&quot;&gt;&amp;&#39;",ExportFormat.escape("<img src=\"x\">&'"));
        String file = ExportFormat.name(44,"../..\\con:?\n\u202e.jpg");
        assertTrue(file.startsWith("files/44_"));
        assertFalse(file.substring(6).contains("/"));
        assertFalse(file.contains(".."));
        assertFalse(file.contains("\u202e"));
    }
    @Test public void onlyHarmlessLinks() {
        assertEquals("https://example.org/a?b=1",ExportFormat.link("https://example.org/a?b=1"));
        assertEquals("tg://resolve?domain=x",ExportFormat.link(" tg://resolve?domain=x"));
        assertEquals("http://example.org",ExportFormat.link("example.org"));
        assertEquals("http://example.org:8080/x",ExportFormat.link("example.org:8080/x"));
        for (String bad : new String[]{"javascript:alert(1)","JavaScript:x","data:text/html,x","file:///etc/passwd","vbscript:x","",null}) {
            assertNull(bad,ExportFormat.link(bad));
        }
    }
    @Test public void onlyPassingErrorsAreRepeated() {
        assertTrue(ExportFormat.temporary(500));
        assertTrue(ExportFormat.temporary(-1000));
        assertFalse(ExportFormat.temporary(400));
        assertFalse(ExportFormat.temporary(420));
    }
    @Test public void periodAndRateLimits() {
        assertTrue(ExportFormat.include(100,100,200));
        assertFalse(ExportFormat.include(200,100,200));
        assertEquals(40,ExportFormat.delay("FLOOD_WAIT_40"));
        assertEquals(3600,ExportFormat.delay("TAKEOUT_INIT_DELAY_3600"));
        assertEquals(-1,ExportFormat.delay("OTHER_999"));
        assertEquals("channel5000000000",ExportFormat.peer(-5000000000L,true));
    }
}
