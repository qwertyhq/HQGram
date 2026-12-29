package com.radolyn.ayugram.ai;

import org.junit.Test;
import static org.junit.Assert.*;

public class DraftTest {
    private static final String LONG="Сводка по чатам.\n1. Первое.\n2. Второе.";

    @Test public void brokenTextStaysUntilTheNextAttemptGetsFurther() {
        Draft draft=new Draft();
        assertEquals("Перв",draft.shown("Перв"));
        draft.broke("Первая строка");
        assertEquals("Первая строка",draft.shown(""));
        assertEquals("Первая строка",draft.shown("Перв"));
        assertEquals("Первая строка и вторая",draft.shown("Первая строка и вторая"));
        draft.broke("П");
        assertEquals("Первая строка",draft.shown(""));
        assertEquals("Коротко",draft.finish("Коротко"));
        assertEquals("",draft.shown(""));
    }

    @Test public void textBeforeAToolStaysInTheAnswer() {
        Draft draft=new Draft();
        assertTrue(draft.remark(LONG));
        assertEquals(LONG,draft.shown(""));
        assertEquals(LONG+"\n\nНапомню в шесть.",draft.finish("Напомню в шесть."));
        assertTrue(draft.remark(LONG));
        assertEquals(LONG,draft.finish(" "));
    }

    @Test public void passingWordIsNotAPartOfTheAnswer() {
        Draft draft=new Draft();
        draft.broke("Сейчас по");
        assertFalse(draft.remark("Сейчас посмотрю чаты."));
        assertEquals("Готово",draft.finish("Готово"));
    }
}
