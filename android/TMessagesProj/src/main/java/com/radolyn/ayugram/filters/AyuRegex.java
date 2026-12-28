/* HQGram bounded local regular expressions, GNU GPL version 3 or later. */
package com.radolyn.ayugram.filters;

import com.google.re2j.Pattern;
import com.google.re2j.PatternSyntaxException;

/** RE2 uses linear-time matching. Size limits also bound compilation and per-message work. */
public final class AyuRegex {
    public static final int MAX_EXPRESSION = 256;
    public static final int MAX_TEXT = 8192;
    static final int MAX_COST = 2048;
    private AyuRegex() {}
    static final class Limit extends RuntimeException {
        Limit() { super("Match limit", null, false, false); }
    }
    private static final class Budget {
        int remaining = 100000;
        final long deadline = System.nanoTime() + 4_000_000L;
        void take() {
            if (--remaining < 0 || (remaining & 15) == 0 && System.nanoTime() > deadline) throw new Limit();
        }
    }
    static final class BoundedText implements CharSequence {
        final CharSequence text;
        final Budget budget;
        BoundedText(CharSequence text) { this(text, new Budget()); }
        private BoundedText(CharSequence text, Budget budget) { this.text = text; this.budget = budget; }
        public int length() { return text.length(); }
        public char charAt(int index) { budget.take(); return text.charAt(index); }
        public CharSequence subSequence(int from, int to) { return new BoundedText(text.subSequence(from, to), budget); }
        public String toString() { return text.toString(); }
    }

    /** Conservative expansion estimate prevents huge counted repetitions during RE2 compilation. */
    static int cost(String expression) {
        if (expression == null || expression.isEmpty() || expression.length() > MAX_EXPRESSION) throw new IllegalArgumentException("Expression length");
        long cost = expression.length();
        boolean characterClass = false;
        for (int i = 0; i < expression.length(); i++) {
            char ch = expression.charAt(i);
            if (ch == '\\') { i++; continue; }
            if (ch == '[') { characterClass = true; continue; }
            if (ch == ']') { characterClass = false; continue; }
            if (characterClass || ch != '{') continue;
            int end = expression.indexOf('}', i + 1);
            if (end < 0) continue;
            String counts = expression.substring(i + 1, end);
            int comma = counts.indexOf(',');
            String max = comma < 0 ? counts : counts.substring(comma + 1);
            if (max.isEmpty()) max = comma < 0 ? counts : counts.substring(0, comma);
            boolean digits = !max.isEmpty();
            for (int n = 0; n < max.length(); n++) if (max.charAt(n) < '0' || max.charAt(n) > '9') { digits = false; break; }
            if (!digits) { i = end; continue; }
            try {
                int count = Integer.parseInt(max);
                if (count < 0 || count > 100) throw new IllegalArgumentException("Repetition limit");
                cost *= Math.max(1, count);
                if (cost > MAX_COST) throw new IllegalArgumentException("Expression complexity");
            } catch (NumberFormatException excessive) { throw new IllegalArgumentException("Repetition limit"); }
            i = end;
        }
        return (int) cost;
    }

    static Pattern compile(String expression, boolean sensitive) {
        cost(expression);
        return Pattern.compile(expression, sensitive ? 0 : Pattern.CASE_INSENSITIVE);
    }

    public static String problem(String expression, boolean sensitive) {
        try {
            compile(expression, sensitive);
            return null;
        } catch (PatternSyntaxException e) { return e.getDescription(); }
        catch (IllegalArgumentException e) { return "Expression exceeds a length or complexity limit"; }
    }

    static boolean matches(Pattern expression, CharSequence text) {
        return text.length() <= MAX_TEXT && expression.matcher(new BoundedText(text)).find();
    }
}
