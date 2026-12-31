package com.radolyn.ayugram.report;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

final class Report {
    static final int MAX_BYTES = 64 * 1024;
    static final int CRASHES = 5, FREEZES = 10;

    static final class Event {
        final long time;
        final boolean freeze;
        final String text;

        Event(long time, boolean freeze, String text) {
            this.time = time;
            this.freeze = freeze;
            this.text = text;
        }
    }

    static String build(String header, List<Event> events) {
        SimpleDateFormat date = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.US);
        date.setTimeZone(TimeZone.getTimeZone("UTC"));
        List<Event> sorted = new ArrayList<>(events);
        sorted.sort((a, b) -> Long.compare(b.time, a.time));
        List<String> entries = new ArrayList<>();
        int crashes = 0, freezes = 0;
        for (Event event : sorted) {
            if (event.freeze ? ++freezes > FREEZES : ++crashes > CRASHES) continue;
            entries.add("\n\n" + date.format(new Date(event.time)) + "  " + event.text);
        }
        StringBuilder out = new StringBuilder(limit(header, 4096));
        int left = MAX_BYTES - out.toString().getBytes(StandardCharsets.UTF_8).length;
        int remaining = entries.size();
        for (String entry : entries) {
            String part = limit(entry, left / remaining--);
            out.append(part);
            left -= part.getBytes(StandardCharsets.UTF_8).length;
        }
        return out.toString();
    }

    static String limit(String text, int bytes) {
        byte[] encoded = text.getBytes(StandardCharsets.UTF_8);
        if (encoded.length <= bytes) return text;
        int end = bytes - 4;
        while ((encoded[end] & 0xc0) == 0x80) end--;
        return new String(encoded, 0, end, StandardCharsets.UTF_8) + "\n...";
    }
}
