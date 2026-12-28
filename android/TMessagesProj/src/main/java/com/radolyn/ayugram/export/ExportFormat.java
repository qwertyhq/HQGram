package com.radolyn.ayugram.export;

import java.util.regex.*;

final class ExportFormat {
    private static final Pattern DELAY = Pattern.compile("(?:FLOOD_WAIT_|TAKEOUT_INIT_DELAY_)([0-9]{1,9})");

    static int delay(String error) {
        if (error == null) return -1;
        Matcher m = DELAY.matcher(error);
        return m.matches() ? Integer.parseInt(m.group(1)) : -1;
    }

    static String escape(String text) {
        return text == null ? "" : text.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;")
                .replace("\"","&quot;").replace("'","&#39;");
    }

    static String name(int id, String raw) {
        String safe = raw == null ? "" : raw.replaceAll("[^\\p{L}\\p{N}._-]","_").replaceAll("\\.{2,}","_");
        if (safe.length() > 56) safe = safe.substring(safe.length()-56);
        if (safe.isEmpty() || safe.equals(".")) safe = "file";
        return "files/" + id + "_" + safe;
    }

    /** @return the address for a link in the page, or null when it must stay plain text */
    static String link(String url) {
        if (url == null) return null;
        String value = url.trim();
        if (value.matches("(?i)(https?|tg|ton|mailto|tel):.+")) return value;
        return value.isEmpty() || value.contains(":") && !value.matches("(?i)[^/?#:]+\\.[^/?#:]+:[0-9]+.*") ? null : "http://" + value;
    }

    /** Errors that pass by themselves: lost connection or a busy server. */
    static boolean temporary(int code) { return code <= 0 || code >= 500; }

    static boolean include(int date, int start, int end) {
        return date >= start && date < end;
    }

    static String peer(long id, boolean channel) {
        return (id > 0 ? "user" : channel ? "channel" : "chat") + Math.abs(id);
    }
}
