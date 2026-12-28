/* HQGram local filter transfer, GNU GPL version 3 or later. */
package com.radolyn.ayugram.filters;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/** A versioned UTF-8 text document. Percent escapes preserve tabs and newlines in expressions. */
public final class AyuFilterCodec {
    public static final int MAX_BYTES = 128 * 1024;
    private static final String HEADER = "HQGram filters 1";
    private AyuFilterCodec() {}

    private static String escape(String text) {
        try { return URLEncoder.encode(text, "UTF-8"); } catch (java.io.UnsupportedEncodingException impossible) { throw new AssertionError(impossible); }
    }
    private static String unescape(String text) {
        try { return URLDecoder.decode(text, "UTF-8"); } catch (java.io.UnsupportedEncodingException impossible) { throw new AssertionError(impossible); }
    }

    public static String encode(List<AyuFilterRule> rules) {
        StringBuilder out = new StringBuilder(HEADER).append('\n');
        for (AyuFilterRule rule : rules) {
            out.append(escape(rule.id)).append('\t').append(escape(rule.name)).append('\t').append(escape(rule.expression))
                    .append('\t').append(rule.dialogId).append('\t').append(rule.caseSensitive ? 1 : 0).append('\t').append(rule.enabled ? 1 : 0).append('\t');
            java.util.ArrayList<Long> ids = new java.util.ArrayList<>(rule.excludedDialogs);
            java.util.Collections.sort(ids);
            for (int i = 0; i < ids.size(); i++) { if (i > 0) out.append(','); out.append(ids.get(i)); }
            out.append('\n');
        }
        // All variable text is URL-encoded ASCII. Keep every saved set importable.
        if (out.length() > MAX_BYTES) throw new IllegalArgumentException("Filter document too large");
        return out.toString();
    }

    public static List<AyuFilterRule> decode(String text) {
        if (text == null || text.length() > MAX_BYTES || text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_BYTES || !text.startsWith(HEADER + "\n")) throw new IllegalArgumentException("Invalid filter document");
        String[] lines = text.split("\n", -1);
        ArrayList<AyuFilterRule> rules = new ArrayList<>();
        for (int i = 1; i < lines.length; i++) {
            if (i == lines.length - 1 && lines[i].isEmpty()) continue;
            String[] fields = lines[i].split("\t", -1);
            if (fields.length != 7 || !(fields[4].equals("0") || fields[4].equals("1")) || !(fields[5].equals("0") || fields[5].equals("1"))) throw new IllegalArgumentException("Invalid filter row");
            HashSet<Long> excludes = new HashSet<>();
            if (!fields[6].isEmpty()) for (String id : fields[6].split(",")) excludes.add(Long.parseLong(id));
            String expression = unescape(fields[2]);
            if (AyuRegex.problem(expression, fields[4].equals("1")) != null) throw new IllegalArgumentException("Invalid or slow expression");
            rules.add(new AyuFilterRule(unescape(fields[0]), unescape(fields[1]), expression, Long.parseLong(fields[3]), fields[4].equals("1"), fields[5].equals("1"), excludes));
            if (rules.size() > AyuFilterSet.MAX_RULES) throw new IllegalArgumentException("Too many filters");
        }
        return new AyuFilterSet(rules).rules;
    }
}
