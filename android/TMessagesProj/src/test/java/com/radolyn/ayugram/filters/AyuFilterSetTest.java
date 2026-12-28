package com.radolyn.ayugram.filters;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class AyuFilterSetTest {
    private AyuFilterRule rule(long chat, boolean sensitive, String regex, Long... excluded) {
        return new AyuFilterRule("id", "Example", regex, chat, sensitive, true, new HashSet<>(Arrays.asList(excluded)));
    }
    @Test public void sharedAndPerChatRulesRespectCaseAndExclusions() {
        AyuFilterSet shared = new AyuFilterSet(Arrays.asList(rule(0, false, "sale", 8L)));
        assertTrue(shared.hides(7, "SALE today"));
        assertFalse(shared.hides(8, "sale today"));
        AyuFilterSet scoped = new AyuFilterSet(Arrays.asList(rule(7, true, "sale")));
        assertFalse(scoped.hides(7, "SALE"));
        assertTrue(scoped.hides(7, "sale"));
        assertFalse(scoped.hides(8, "sale"));
    }
    @Test public void disabledRulesAndNonMatchingTextStayVisible() {
        AyuFilterRule off = new AyuFilterRule("id", "Off", "sale", 0, false, false, Collections.emptySet());
        assertFalse(new AyuFilterSet(Arrays.asList(off)).hides(7, "sale"));
        assertFalse(new AyuFilterSet(Arrays.asList(rule(0, false, "sale"))).hides(7, "hello"));
    }
    @Test public void invalidAndExcessivelySlowExpressionsAreRejected() {
        assertNotNull(AyuRegex.problem("[", false));
        assertNotNull(AyuRegex.problem("(?=sale)", false));
        assertNotNull(AyuRegex.problem("(a)\\1", false));
        assertNull(AyuRegex.problem("(a+)+$", false));
        assertNotNull(AyuRegex.problem("(a{100}){100}", false));
        assertNotNull(AyuRegex.problem("a{99999999}", false));
        assertNull(AyuRegex.problem("\\d{4}-\\d{2}-\\d{2}", false));
        assertNull(AyuRegex.problem("\\b(ad|sale)\\b", false));
    }
    @Test public void localTransferRoundTripPreservesScopeAndExclusions() {
        AyuFilterRule in = rule(-7, true, "a\\tb\n.+", 8L, -19L);
        List<AyuFilterRule> out = AyuFilterCodec.decode(AyuFilterCodec.encode(Arrays.asList(in)));
        assertEquals(1, out.size());
        assertEquals(in.expression, out.get(0).expression);
        assertEquals(in.dialogId, out.get(0).dialogId);
        assertEquals(in.excludedDialogs, out.get(0).excludedDialogs);
        assertTrue(out.get(0).caseSensitive);
    }
    @Test public void importIsValidatedBeforeReplacingAnything() {
        try { AyuFilterCodec.decode("HQGram filters 1\nbroken"); fail(); } catch (IllegalArgumentException expected) {}
        String valid = AyuFilterCodec.encode(Arrays.asList(rule(0, false, "hello")));
        try { AyuFilterCodec.decode(valid + "bad\n"); fail(); } catch (IllegalArgumentException expected) {}
    }
    @Test public void nestedRepetitionIsLinearAndLongInputFailsOpen() {
        char[] chars = new char[8191]; Arrays.fill(chars, 'a');
        AyuFilterSet filters = new AyuFilterSet(Arrays.asList(rule(0, false, "(a+)+$")));
        assertFalse(filters.hides(7, new String(chars) + "!"));
        assertFalse(filters.hides(7, new String(chars) + "aa!"));
    }
    @Test public void oversizedAndDuplicateRuleSetsAreRejected() {
        ArrayList<AyuFilterRule> many = new ArrayList<>();
        for (int i = 0; i < 51; i++) many.add(new AyuFilterRule("id" + i, "", "x", 0, true, true, Collections.emptySet()));
        try { new AyuFilterSet(many); fail(); } catch (IllegalArgumentException expected) { }
        try { new AyuFilterSet(Arrays.asList(rule(0, true, "x"), rule(0, true, "y"))); fail(); } catch (IllegalArgumentException expected) { }
    }
    @Test public void escapedQuantifiersAndUnicodeCaseRemainUsable() {
        assertNull(AyuRegex.problem("\\{999999\\}", false));
        assertTrue(new AyuFilterSet(Arrays.asList(rule(0, false, "привет"))).hides(-7, "ПРИВЕТ"));
        assertFalse(new AyuFilterSet(Arrays.asList(rule(0, true, "привет"))).hides(-7, "ПРИВЕТ"));
    }
    @Test public void transferRejectsDuplicateAndInvalidDisabledRules() {
        AyuFilterRule bad = new AyuFilterRule("bad", "", "[", 0, false, false, Collections.emptySet());
        try { new AyuFilterSet(Arrays.asList(bad)); fail(); } catch (IllegalArgumentException expected) { }
        String document = AyuFilterCodec.encode(Arrays.asList(rule(0, true, "x"), rule(0, true, "y")));
        try { AyuFilterCodec.decode(document); fail(); } catch (IllegalArgumentException expected) { }
    }
    @Test public void malformedCountsAndInputSlicesDoNotCrash() {
        String[] cases = {"{}", "{,}", "{a}", "a{", "a{1,}", "a{9999999999999999999999999}", "[{}]", "a{1,2,3}", "\\{", "(abc"};
        for (String expression : cases) AyuRegex.problem(expression, false);
        assertNotNull(AyuRegex.problem("a{9999999999999999999999999}", false));
        CharSequence bounded = new AyuRegex.BoundedText("abcde");
        assertEquals("bcd", bounded.subSequence(1, 4).toString());
        assertEquals('c', bounded.subSequence(1, 4).charAt(1));
    }
}
