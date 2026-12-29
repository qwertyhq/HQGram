package com.radolyn.ayugram.rotation;

import java.time.*;
import java.util.*;

final class RotationSchedule {
    static final int ALL = 127, LIMIT = 30;
    static final class Entry {
        String value;
        int duration, start = 540, end = 1080, days = ALL;
        boolean timed;

        Entry(String value, int duration) {
            this.value = value;
            this.duration = duration;
        }

        Entry(Entry other) {
            this(other.value, other.duration);
            start = other.start;
            end = other.end;
            days = other.days;
            timed = other.timed;
        }

        int minutes() { return end == start ? 1440 : (end - start + 1440) % 1440; }

        boolean contains(int day, int minute) {
            if (!timed) return false;
            if (minute < start) {
                minute += 1440;
                day = (day + 6) % 7;
            }
            return (days & (1 << day)) != 0 && minute < start + minutes();
        }

        boolean overlaps(Entry other) {
            if (!timed || !other.timed) return false;
            for (int day = 0; day < 7; day++) {
                if (contains(day, other.start) && other.contains(day, other.start)
                        || contains(day, start) && other.contains(day, start)) return true;
            }
            return false;
        }
    }

    final int index, next;
    final long change;

    private RotationSchedule(int index, int next, long change) {
        this.index = index;
        this.next = next;
        this.change = change;
    }

    private static int winner(List<Entry> entries, ZonedDateTime time) {
        int day = time.getDayOfWeek().getValue() - 1;
        int minute = time.getHour() * 60 + time.getMinute();
        for (int i = 0; i < entries.size(); i++)
            if (entries.get(i).contains(day, minute)) return i;
        return -1;
    }

    private static void boundary(Set<Long> times, ZoneId zone, LocalDateTime local) {
        // A missing minute has no instant. A repeated minute has two.
        for (ZoneOffset offset : zone.getRules().getValidOffsets(local))
            times.add(local.toEpochSecond(offset));
    }

    static RotationSchedule at(List<Entry> entries, long now, ZoneId zone) {
        Instant instant = Instant.ofEpochSecond(now);
        ZonedDateTime local = instant.atZone(zone);
        int current = winner(entries, local);
        TreeSet<Long> times = new TreeSet<>();
        LocalDate today = local.toLocalDate();
        // Include yesterday's overnight slots and another week if DST skips a slot.
        for (int i = -1; i <= 14; i++) {
            LocalDate date = today.plusDays(i);
            int bit = 1 << (date.getDayOfWeek().getValue() - 1);
            for (Entry entry : entries) {
                if (!entry.timed || (entry.days & bit) == 0) continue;
                LocalDateTime start = date.atStartOfDay().plusMinutes(entry.start);
                boundary(times, zone, start);
                boundary(times, zone, start.plusMinutes(entry.minutes()));
            }
        }
        var transition = zone.getRules().nextTransition(instant);
        if (transition != null) times.add(transition.toEpochSecond());
        for (long time : times.tailSet(now, false)) {
            int next = winner(entries, Instant.ofEpochSecond(time).atZone(zone));
            if (next != current) return new RotationSchedule(current, next, time);
        }
        return new RotationSchedule(current, -1, 0);
    }
}
