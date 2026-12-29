package com.radolyn.ayugram.ai;

import java.time.ZonedDateTime;
import org.junit.Test;
import static org.junit.Assert.*;

public class ReminderTest {
    @Test public void timestamps() {
        ZonedDateTime now=ZonedDateTime.parse("2026-12-29T15:00+03:00");
        String valid="{{2026-12-31T15:00}}";
        Reminder item=Reminder.parse("# Heading\n- Task [1, 2] "+valid+"\nNo tasks",now).get(0);
        assertEquals("Task",item.text);
        assertEquals(now.plusDays(2).toEpochSecond(),item.date);
        assertEquals("Task ",Reminder.visible("Task {{2026-12"));
        assertTrue(Reminder.parse("No tasks",now).isEmpty());
        for (String tag:new String[]{"","{{bad}}","{{2026-02-30T15:00}}","{{2026-12-29T14:00}}",valid+valid}) {
            Reminder fallback=Reminder.parse("1. Meeting "+tag,now).get(0);
            assertEquals("Meeting",fallback.text);
            assertEquals(now.plusDays(1).withHour(9).toEpochSecond(),fallback.date);
        }
        assertFalse(item.confirm(5,4));
        assertFalse(item.confirm(5,0x7ffffffe));
        assertTrue(item.confirm(5,10));
        assertFalse(item.confirm(5,11));
    }
}
