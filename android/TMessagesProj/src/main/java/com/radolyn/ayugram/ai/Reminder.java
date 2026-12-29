package com.radolyn.ayugram.ai;

import java.time.*;
import java.util.*;
import java.util.regex.*;

final class Reminder {
    private static final Pattern ITEM=Pattern.compile("^(?:•|\\d+[.)])\\s+(.+)$");
    private static final Pattern DATE=Pattern.compile("\\{\\{(\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d)\\}\\}$");
    final String text;
    final long date;
    private boolean scheduled;

    private Reminder(String text,long date) {
        this.text=text;
        this.date=date;
    }

    synchronized boolean confirm(long now,int seconds) {
        if (scheduled || seconds<=now || seconds>=0x7ffffffe) return false;
        return scheduled=true;
    }

    static String visible(String raw) {
        return raw.replaceAll("\\{\\{[^\\n}]*\\}*","").replaceAll("\\{$","");
    }

    static long tomorrow(ZonedDateTime now) { return now.toLocalDate().plusDays(1).atTime(9,0).atZone(now.getZone()).toEpochSecond(); }

    static List<Reminder> parse(String raw,ZonedDateTime now) {
        List<Reminder> result=new ArrayList<>();
        long tomorrow=tomorrow(now);
        for (String line:Selection.plain(raw).split("\\n")) {
            Matcher item=ITEM.matcher(line.trim());
            if (!item.matches()) continue;
            String value=item.group(1);
            String text=visible(value).replaceAll("\\s*\\[\\d+\\]","").trim();
            if (text.isEmpty()) continue;
            long date=tomorrow;
            Matcher tag=DATE.matcher(value);
            if (tag.find() && tag.start()==value.indexOf("{{")) {
                try {
                    LocalDateTime local=LocalDateTime.parse(tag.group(1));
                    ZonedDateTime when=local.atZone(now.getZone());
                    if (when.toLocalDateTime().equals(local) && when.isAfter(now) && when.toEpochSecond()<0x7ffffffe)
                        date=when.toEpochSecond();
                } catch (DateTimeException ignored) { }
            }
            result.add(new Reminder(text,date));
        }
        return result;
    }
}
