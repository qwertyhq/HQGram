package com.radolyn.ayugram.updates;

import java.net.URL;
import java.util.regex.*;

public final class ReleasePolicy {
    private static final Pattern NAME = Pattern.compile("HQGram-([0-9]+(?:\\.[0-9]+)*)-([1-9][0-9]{0,8})-arm64\\.apk");
    public static int version(String name) {
        Matcher m = NAME.matcher(name);
        return m.matches() ? Integer.parseInt(m.group(2)) : 0;
    }
    public static boolean allowed(URL url, boolean redirected) {
        return "https".equals(url.getProtocol()) && url.getPort() == -1 && url.getUserInfo() == null &&
            (redirected ? "release-assets.githubusercontent.com".equals(url.getHost()) :
                "github.com".equals(url.getHost()) && url.getPath().startsWith("/qwertyhq/HQGram/releases/download/"));
    }
    /** The part of the release notes that matters on a phone, as "**bold**" text without the rest of Markdown. */
    public static String notes(String body) {
        StringBuilder ours = new StringBuilder(), all = new StringBuilder();
        boolean code = false, wanted = false;
        for (String line : body.replace("\r", "").split("\n")) {
            line = line.trim();
            if (line.startsWith("```")) { code = !code; continue; }
            if (code || line.startsWith("|") || line.startsWith(">") || line.startsWith("<")) continue;
            if (line.startsWith("#")) line = "**" + line.replaceFirst("#+\\s*", "") + "**";
            line = line.replaceAll("!?\\[([^\\]]*)\\]\\([^)]*\\)", "$1").replace("`", "");
            if (line.matches("[^-*•].{0,40}:")) line = "**" + line.substring(0, line.length() - 1) + "**";
            if (line.matches("\\*\\*[^*]+\\*\\*")) {
                String title = line.substring(2, line.length() - 2).toLowerCase(java.util.Locale.ROOT);
                wanted = title.startsWith("android") || title.startsWith("во всех версиях") || title.startsWith("all versions");
                line = (wanted && ours.length() > 0 ? "\n" : "") + line;
            } else if (line.startsWith("- ") || line.startsWith("* ")) line = "• " + line.substring(2);
            if (wanted && !line.isEmpty()) ours.append(line).append('\n');
            all.append(line).append('\n');
        }
        String result = ours.length() > 0 ? ours.toString() : all.toString();
        return result.replaceAll("\n{3,}", "\n\n").trim();
    }
    public static boolean due(long now, long last, boolean enabled) {
        return enabled && (last == 0 || now < last || now - last >= 86400000L);
    }
}
