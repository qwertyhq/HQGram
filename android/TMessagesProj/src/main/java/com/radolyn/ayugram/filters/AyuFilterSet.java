/* HQGram local message filters, GNU GPL version 3 or later. */
package com.radolyn.ayugram.filters;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import com.google.re2j.Pattern;

public final class AyuFilterSet {
    public static final int MAX_RULES = 50;
    /** A busy phone makes any rule slow once. Only a rule that is slow every time is too heavy. */
    static final int SLOW_IN_A_ROW = 20;
    private static final class Compiled {
        final AyuFilterRule rule;
        final Pattern expression;
        volatile boolean stopped;
        volatile int slow;
        Compiled(AyuFilterRule rule) {
            this.rule = rule;
            try { expression = AyuRegex.compile(rule.expression, rule.caseSensitive); }
            catch (com.google.re2j.PatternSyntaxException invalid) { throw new IllegalArgumentException(invalid.getDescription(), invalid); }
        }
    }
    private final List<Compiled> compiled = new ArrayList<>();
    public final List<AyuFilterRule> rules;

    public AyuFilterSet(List<AyuFilterRule> rules) {
        if (rules.size() > MAX_RULES) throw new IllegalArgumentException("Too many rules");
        this.rules = Collections.unmodifiableList(new ArrayList<>(rules));
        java.util.HashSet<String> ids = new java.util.HashSet<>();
        int cost = 0;
        for (AyuFilterRule rule : rules) {
            if (!ids.add(rule.id)) throw new IllegalArgumentException("Duplicate rule ID");
            cost += AyuRegex.cost(rule.expression);
            if (cost > 4096) throw new IllegalArgumentException("Combined expression complexity");
            Compiled value = new Compiled(rule);
            if (rule.enabled) compiled.add(value);
        }
    }

    public boolean stopped(String id) {
        for (Compiled value : compiled) if (value.rule.id.equals(id)) return value.stopped;
        return false;
    }

    public boolean hides(long dialogId, CharSequence text) {
        return Boolean.TRUE.equals(match(dialogId, text));
    }

    /** Null means that the time ran out before every rule had its say, so the message may be asked about again. */
    Boolean match(long dialogId, CharSequence text) {
        if (text == null || text.length() == 0) return false;
        boolean unsure = false;
        long deadline = System.nanoTime() + 8_000_000L;
        for (Compiled value : compiled) {
            AyuFilterRule rule = value.rule;
            if (value.stopped || rule.dialogId != 0 && rule.dialogId != dialogId || rule.excludedDialogs.contains(dialogId)) continue;
            try {
                boolean found = AyuRegex.matches(value.expression, text);
                value.slow = 0;
                if (found) return true;
            } catch (AyuRegex.Limit e) {
                unsure = true;
                if (++value.slow >= SLOW_IN_A_ROW) value.stopped = true;
            } catch (IllegalArgumentException | StackOverflowError e) { value.stopped = true; }
            if (System.nanoTime() > deadline) return null;
        }
        return unsure ? null : false;
    }
}
