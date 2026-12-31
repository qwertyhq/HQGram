package com.radolyn.ayugram.report;

import java.util.regex.Pattern;

final class Redactor {
    private static final String MASK = "<…>";
    private static final Pattern CODE = Pattern.compile("[a-zA-Z_$][a-zA-Z0-9_$.<>-]{0,240}");
    private static final Pattern THREAD = Pattern.compile("main|Thread-\\d{1,4}|pool-\\d{1,4}-thread-\\d{1,4}|"
            + "DefaultDispatcher-worker-\\d{1,3}|stageQueue|globalQueue|storageQueue|playerQueue|imageLoadQueue");
    private static final Pattern PRIVATE = Pattern.compile("\\d{5}|[a-zA-Z0-9]{32}");
    private static final Pattern QUOTED = Pattern.compile("\"[^\"]*\"|'[^']*'|«[^»]*»|“[^”]*”|‘[^’]*’");
    private static final Pattern SAFE = Pattern.compile("(?i)null|pointer|reference|empty|missing|invalid|illegal|"
            + "index|position|negative|positive|size|length|array|offset|out|of|bounds|range|failed|failure|"
            + "expected|but|was|is|not|found|closed|already|open|unable|to|access|denied|state|value|"
            + "error|exception|unknown|type|argument|timeout|operation|unsupported|format|memory|at|in|for");

    // Unquoted free text can also be the entire message of a thrown exception.
    static String message(String text) {
        if (text == null || text.isEmpty()) return "";
        if (text.length() > 512) return MASK;
        StringBuilder out = new StringBuilder();
        boolean masked = false;
        for (String token : QUOTED.matcher(text).replaceAll(MASK).trim().split("\\s+")) {
            boolean hide = !SAFE.matcher(token).matches();
            if (hide && masked) continue;
            if (out.length() != 0) out.append(' ');
            out.append(hide ? MASK : token);
            masked = hide;
        }
        return out.toString();
    }

    static String code(String value) {
        if ("<init>".equals(value) || "<clinit>".equals(value)) return value;
        return value != null && CODE.matcher(value).matches() && !PRIVATE.matcher(value).find() ? value : MASK;
    }

    static String crash(String thread, Throwable error) {
        StringBuilder out = new StringBuilder(2048);
        out.append("Java crash, thread: ").append(THREAD.matcher(thread).matches() ? thread : "background");
        for (int i = 0; i < 8 && error != null && out.length() < ReportStore.MAX_ENTRY; i++) {
            out.append(i == 0 ? "\n" : "\nCaused by: ").append(code(error.getClass().getName()));
            String detail = message(error.getMessage());
            if (!detail.isEmpty()) out.append(": ").append(detail);
            stack(out, error.getStackTrace());
            error = error.getCause();
        }
        return out.toString();
    }

    static void stack(StringBuilder out, StackTraceElement[] frames) {
        for (int i = 0; i < frames.length && i < 60 && out.length() < ReportStore.MAX_ENTRY; i++) {
            StackTraceElement f = frames[i];
            out.append("\n  at ").append(code(f.getClassName())).append('.').append(code(f.getMethodName()));
            if (f.getLineNumber() > 0) out.append(':').append(f.getLineNumber());
        }
    }
}
