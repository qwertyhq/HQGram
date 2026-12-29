package com.radolyn.ayugram.rotation;

import com.google.gson.Gson;
import com.radolyn.ayugram.rotation.RotationSchedule.Entry;
import org.junit.Test;
import java.time.*;
import java.util.*;
import static org.junit.Assert.*;

public class RotationScheduleTest {
    private static final ZoneId WARSAW = ZoneId.of("Europe/Warsaw");
    private static final ZoneId UTC = ZoneOffset.UTC;
    private static Entry slot(int start, int end, int days) {
        Entry e = new Entry("work",1800);
        e.start = start;
        e.end = end;
        e.days = days;
        e.timed = true;
        return e;
    }
    private static long at(String time) { return Instant.parse("2026-"+time+":00Z").getEpochSecond(); }
    private static void check(ZoneId zone,String time,int current,int next,String change,Entry... entries) {
        var result = RotationSchedule.at(Arrays.asList(entries),at(time),zone);
        assertEquals(current,result.index);
        assertEquals(next,result.next);
        assertEquals(change == null ? 0 : at(change),result.change);
    }

    @Test public void overnightBelongsToFriday() {
        Entry sleep = slot(1380,480,16);
        check(UTC,"01-03T00:00",0,-1,"01-03T08:00",sleep);
        check(UTC,"01-03T08:00",-1,0,"01-09T23:00",sleep);
        check(UTC,"01-02T22:59",-1,0,"01-02T23:00",sleep);
    }

    @Test public void emptyUntimedAndFullDay() {
        check(UTC,"01-05T10:00",-1,-1,null);
        check(UTC,"01-05T10:00",-1,-1,null,new Entry("off",3600));
        check(UTC,"01-05T10:00",0,-1,null,slot(0,0,127));
        check(UTC,"01-06T08:59",0,-1,"01-06T09:00",slot(540,540,1));
    }

    @Test public void precedenceAndHalfOpenBorders() {
        Entry high = slot(540,570,31), low = slot(480,600,31);
        assertTrue(high.overlaps(low));
        assertTrue(low.overlaps(high));
        assertFalse(high.overlaps(slot(570,600,31)));
        assertTrue(slot(1380,60,64).overlaps(slot(0,30,1)));
        check(UTC,"01-05T08:59",1,0,"01-05T09:00",high,low);
        check(UTC,"01-05T09:00",0,1,"01-05T09:30",high,low);
        check(UTC,"01-05T09:30",0,-1,"01-05T10:00",low,high);
    }

    @Test public void zoneAndClockChange() {
        Entry work = slot(540,1080,31);
        check(UTC,"01-05T08:30",-1,0,"01-05T09:00",work);
        check(WARSAW,"01-05T08:30",0,-1,"01-05T17:00",work);
        check(WARSAW,"01-05T07:59",-1,0,"01-05T08:00",work);
    }

    @Test public void missingAndRepeatedMinutes() {
        Entry sunday = slot(150,210,64);
        check(WARSAW,"03-29T00:59",-1,0,"03-29T01:00",sunday);
        check(WARSAW,"03-29T01:00",0,-1,"03-29T01:30",sunday);
        check(WARSAW,"03-29T00:30",-1,0,"04-05T00:00",slot(120,150,64));
        check(WARSAW,"10-25T00:40",0,-1,"10-25T01:00",sunday);
        check(WARSAW,"10-25T01:00",-1,0,"10-25T01:30",sunday);
        check(WARSAW,"10-25T01:45",0,-1,"10-25T02:30",sunday);
    }

    @Test public void legacyGsonRoundTrip() {
        Rotation.State s = Rotation.State.decode("{\"values\":[\"first\",\"second\"],\"random\":true,\"active\":true,"
                +"\"restore\":false,\"interval\":4,\"position\":1,\"due\":3000,\"backoff\":0,\"blocked\":2500,"
                +"\"original\":\"old\",\"last\":\"second\",\"pending\":\"first\"}");
        s = Rotation.State.decode(new Gson().toJson(s));
        assertTrue(s.active && s.random && !s.scheduled);
        assertEquals("old",s.original);
        assertEquals("first",s.pending);
        assertEquals("second",s.last);
        assertEquals(1,s.position);
        assertEquals(3000,s.due);
        assertEquals(2500,s.blocked);
        assertEquals(2,s.entries.size());
        assertEquals("first",s.entries.get(0).value);
        assertEquals("second",s.entries.get(1).value);
        for (Entry entry : s.entries) assertEquals(86400,entry.duration);
    }

    @Test public void manualChangeDependsOnDisplayedValue() {
        Rotation.State s = new Rotation.State();
        s.scheduled = true;
        s.original = s.last = "ordinary";
        assertTrue(s.accept("new ordinary"));
        assertEquals("new ordinary",s.original);
        s.position = 0;
        s.last = "at work ";
        assertTrue(s.accept("at work"));
        assertFalse(s.accept("manually edited"));
        assertEquals("new ordinary",s.original);
    }

    @Test public void floodWaitCrossesBorderAndEditsRespectOneMinute() {
        Rotation.State s = new Rotation.State();
        s.scheduled = true;
        s.entries.add(slot(540,570,127));
        s.entries.add(slot(570,600,127));
        long now = at("01-05T09:29");
        assertEquals(0,s.target(now,UTC,0));
        s.blocked = now+120;
        s.elapsedWrite = 100;
        assertEquals(1,s.target(s.earliest(now*1000,100),UTC,0));
        s.blocked = 0;
        assertEquals(now+60,s.earliest(now*1000+10000,10100));
        assertEquals(now-50,s.earliest((now-100)*1000,10100));
        assertEquals(0,s.earliest(now*1000,60100));
    }

    @Test public void pausedReceiverAndLogoutDuringRequest() {
        assertTrue(RotationPolicy.RECEIVER_TIMEOUT_MS > 0 && RotationPolicy.RECEIVER_TIMEOUT_MS <= 8000);
        assertTrue(RotationPolicy.valid(true,true,42,42));
        assertFalse(RotationPolicy.valid(true,true,42,0));
        assertFalse(RotationPolicy.valid(true,true,42,43));
        assertFalse(RotationPolicy.valid(true,false,42,42));
        assertFalse(RotationPolicy.valid(false,true,42,42));
    }

    @Test public void retryPreservesPendingAndOriginal() {
        Rotation.State s = new Rotation.State();
        s.original = "ordinary";
        s.pending = "work";
        s.scheduled = true;
        assertEquals(160,s.retryAt(100,60));
        s.scheduled = false;
        s.entries.add(slot(540,570,127));
        s.position = 0;
        assertEquals(1900,s.retryAt(100,60));
        s.entries.get(0).duration = 604800;
        assertEquals(1000,s.recoverAt(100));
        s.blocked = 5000;
        assertEquals(5000,s.recoverAt(100));
        s.blocked = 0;
        s.restore = true;
        assertEquals(160,s.recoverAt(100));
        assertEquals(160,s.retryAt(100,60));
        assertEquals("ordinary",s.original);
        assertEquals("work",s.pending);
    }
}
