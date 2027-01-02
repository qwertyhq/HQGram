package com.radolyn.ayugram.ai;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class AssistantNoticeTest {
    private static String text(String answer) {
        return AssistantNotice.text(answer,Map.of("c1","Анна","c2","Семья & дом")::get);
    }

    @Test public void previewsRequireEverySourceAndItsOwnChatKind() {
        Set<String> off=new HashSet<>();
        java.util.function.Predicate<String> enabled=key->!off.contains(key);
        java.util.function.Function<Long,Boolean> channel=id->id==-3L;
        List<Long> mixed=List.of(1L,-2L,-3L);
        assertTrue(AssistantNotice.previews(mixed,enabled,channel));
        off.add("EnablePreviewAll");
        assertFalse(AssistantNotice.previews(mixed,enabled,channel));
        assertTrue(AssistantNotice.previews(List.of(-2L,-3L),enabled,channel));
        off.add("EnablePreviewGroup");
        assertFalse(AssistantNotice.previews(List.of(-2L,-3L),enabled,channel));
        assertTrue(AssistantNotice.previews(List.of(-3L),enabled,channel));
        off.clear();
        off.add("EnablePreviewChannel");
        assertFalse(AssistantNotice.previews(mixed,enabled,channel));
        off.clear();
        off.add("content_preview_-2");
        assertFalse(AssistantNotice.previews(mixed,enabled,channel));
        assertFalse(AssistantNotice.previews(List.of(-3L),enabled,id->null));
    }

    @Test public void namesReplaceLabelsAndNumbersGoAway() {
        assertEquals("Анна ждёт ответа. В Семья & дом тихо.",text("{{c1}} ждёт ответа [12]. В {{c2}} тихо [3, 4][5–7]."));
        assertEquals("Чат удалён",text("Чат {{c9}} удалён"));
    }

    @Test public void markupIsNotShown() {
        assertEquals("Итоги Главное: купить молоко до 18:00 сделано",
            text("## Итоги\n\n**Главное:**\n- купить `молоко`\n- *до 18:00*\n- [x] ~~сделано~~\n\n---"));
        assertEquals("Имя Срок Анна завтра",text("| Имя | Срок |\n|---|:---:|\n| Анна | завтра |"));
        assertEquals("Смотри сайт и цитату",text("> Смотри [сайт](https://example.org/a_b) и ![цитату](x)"));
        assertEquals("код",text("```java\nкод\n```"));
    }

    @Test(timeout=2000) public void longLinesOfSignsAreQuick() {
        String line="-".repeat(1500);
        assertEquals("Итог "+"-".repeat(194)+"…",text("Итог\n"+line+"x"));
        assertEquals("Итог дальше",text("Итог\n"+line+"\nдальше"));
        assertEquals("Итог дальше",text("Итог\n"+"- ".repeat(400)+"---\nдальше"));
        text((" ".repeat(50)+"* _ - |").repeat(5000)+"x");
        text("[".repeat(100000));
        text(" ".repeat(100000)+"x");
    }

    @Test public void ordinarySignsStay() {
        assertEquals("2 * 3 = 6, snake_case, C# и a-b",text("2 * 3 = 6, snake_case, C# и a-b"));
        assertEquals("[важно] не забудь",text("[важно] не забудь"));
    }

    @Test public void aLongAnswerIsCutAtAWord() {
        String cut=text("слово ".repeat(100));
        assertTrue(cut.length()<=200);
        assertTrue(cut.endsWith("слово…"));
        String emoji=text("\ud83d\ude42".repeat(300));
        assertEquals(200,emoji.codePointCount(0,emoji.length()));
        assertTrue(emoji.startsWith("\ud83d\ude42") && emoji.endsWith("\ud83d\ude42…"));
        assertEquals("",text("   "));
    }
}
