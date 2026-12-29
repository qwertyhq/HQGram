package com.radolyn.ayugram.ai;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class DigestPickerTest {
    @Test public void cancelKeepsSavedScheduleAndPermission() {
        Digest saved=new Digest();
        saved.folder="Customers";
        saved.time="20:00";
        saved.provider="provider:first";
        saved.days=new LinkedHashSet<>(List.of("mon","fri"));
        saved.allowed=new LinkedHashSet<>(List.of(11L,12L));
        Digest edited=DigestPicker.draft(saved);
        edited.days.remove("mon");
        edited.allowed.clear();
        edited.provider="provider:second";
        edited.time="21:00";
        assertEquals("20:00",saved.time);
        assertEquals(Set.of("mon","fri"),saved.days);
        assertEquals(Set.of(11L,12L),saved.allowed);
        assertEquals("provider:first",saved.provider);
    }

    @Test public void providerConsentCannotBeReused() {
        assertFalse(DigestPicker.needsConsent("one","one"));
        assertTrue(DigestPicker.needsConsent("one","two"));
        assertTrue(DigestPicker.needsConsent(null,"two"));
        assertTrue(DigestPicker.needsConsent("","two"));
    }

    @Test public void timeSelectionUsesHoursAndMinutesOnly() {
        assertEquals("00:00",DigestPicker.selectedTime(0,0));
        assertEquals("09:05",DigestPicker.selectedTime(9,5));
        assertEquals("23:59",DigestPicker.selectedTime(23,59));
        Locale previous=Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("ar"));
            assertEquals("20:07",DigestPicker.selectedTime(20,7));
        } finally { Locale.setDefault(previous); }
        for (int[] invalid:new int[][]{{-1,0},{24,0},{0,-1},{0,60}})
            assertThrows(java.time.DateTimeException.class,()->DigestPicker.selectedTime(invalid[0],invalid[1]));
    }

    @Test public void daysHaveStableMondayOrderAndRequireSelection() {
        assertEquals(List.of("mon","wed","sun"),DigestPicker.orderedDays(Set.of("sun","wed","mon")));
        assertTrue(DigestPicker.validDays(Set.of("mon")));
        assertFalse(DigestPicker.validDays(Set.of()));
        assertFalse(DigestPicker.validDays(Set.of("Monday")));
        assertFalse(DigestPicker.validDays(null));
    }
}
