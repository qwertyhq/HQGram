package com.radolyn.ayugram.translator;

import org.junit.Test;
import org.telegram.tgnet.TLRPC;
import java.util.*;
import static org.junit.Assert.*;

public class TranslationTextTest {
    private TLRPC.TL_textWithEntities source(String text) {
        TLRPC.TL_textWithEntities out=new TLRPC.TL_textWithEntities();out.text=text;return out;
    }
    @Test public void preservesFormattingAndLinkTargets() {
        TLRPC.TL_textWithEntities s=source("  Hello link  ");
        var bold=new TLRPC.TL_messageEntityBold();bold.offset=2;bold.length=5;s.entities.add(bold);
        var link=new TLRPC.TL_messageEntityTextUrl();link.offset=8;link.length=4;link.url="https://example.org/a";s.entities.add(link);
        TranslationText plan=new TranslationText(List.of(s));
        assertEquals(List.of("Hello","link"),plan.texts());
        TLRPC.TL_textWithEntities out=plan.restore(List.of("Привет","ссылка")).get(0);
        assertEquals("  Привет ссылка  ",out.text);
        assertEquals(2,out.entities.get(0).offset);assertEquals(6,out.entities.get(0).length);
        assertEquals("https://example.org/a",out.entities.get(1).url);
        assertEquals(9,out.entities.get(1).offset);assertEquals(6,out.entities.get(1).length);
        assertEquals(5,bold.length);
    }
    @Test public void protectedTokensAreNeverTranslatedOrSent() {
        TLRPC.TL_textWithEntities s=source("Go https://example.org @anna code");
        var url=new TLRPC.TL_messageEntityUrl();url.offset=3;url.length=19;s.entities.add(url);
        var mention=new TLRPC.TL_messageEntityMention();mention.offset=23;mention.length=5;s.entities.add(mention);
        var code=new TLRPC.TL_messageEntityCode();code.offset=29;code.length=4;s.entities.add(code);
        TranslationText plan=new TranslationText(List.of(s));
        assertEquals(List.of("Go"),plan.texts());
        assertEquals("Иди https://example.org @anna code",plan.restore(List.of("Иди")).get(0).text);
    }
    @Test public void boundsAndMalformedResultsFailClosed() {
        assertThrows(IllegalArgumentException.class,()->new TranslationText(List.of(source("a".repeat(TranslationText.MAX_CHARS+1)))));
        var p=new TranslationText(List.of(source("hello")));
        assertThrows(IllegalArgumentException.class,()->p.restore(List.of()));
        assertThrows(IllegalArgumentException.class,()->p.restore(List.of("")));
        assertThrows(IllegalArgumentException.class,()->p.restore(List.of("x".repeat(40001))));
    }
    @Test public void intersectingFormattingSplitsAndRetainsRanges() {
        TLRPC.TL_textWithEntities s=source("hello world");
        var bold=new TLRPC.TL_messageEntityBold();bold.offset=0;bold.length=11;s.entities.add(bold);
        var italic=new TLRPC.TL_messageEntityItalic();italic.offset=6;italic.length=5;s.entities.add(italic);
        var out=new TranslationText(List.of(s)).restore(List.of("привет","мир")).get(0);
        assertEquals("привет мир",out.text);
        assertTrue(out.entities.stream().anyMatch(e->e instanceof TLRPC.TL_messageEntityItalic&&e.offset==7&&e.length==3));
    }
    private void divided(String text) {
        TranslationText plan=new TranslationText(List.of(source(text)));
        assertTrue(plan.texts().size()>1);
        for(String part:plan.texts()) {
            assertTrue(part.length()<=TranslationText.MAX_PART);assertEquals(part.strip(),part);
            assertFalse(Character.isLowSurrogate(part.charAt(0)));assertFalse(Character.isHighSurrogate(part.charAt(part.length()-1)));
        }
        assertEquals(text,plan.restore(plan.texts()).get(0).text);
    }
    @Test public void longTextIsDividedWithoutLosingASymbol() {
        divided("One sentence here. ".repeat(900));divided("line\n\n".repeat(3000));divided("word ".repeat(3000));
        divided("文字。".repeat(4000));divided("a".repeat(12001));divided("x"+"\uD83D\uDE00".repeat(5000));divided("a".repeat(4095)+" ".repeat(5000)+"b".repeat(5000));
        divided("a".repeat(1000)+" ".repeat(5000)+"b");
    }
    @Test public void longTextIsDividedBetweenSentences() {
        for(String part:new TranslationText(List.of(source("One sentence here. ".repeat(900)))).texts())assertTrue(part.endsWith("."));
    }
    @Test public void formattingCoversEveryPieceOfALongText() {
        TLRPC.TL_textWithEntities s=source("word ".repeat(2000).strip());
        var bold=new TLRPC.TL_messageEntityBold();bold.offset=0;bold.length=s.text.length();s.entities.add(bold);
        var out=new TranslationText(List.of(s));var result=out.restore(out.texts()).get(0);
        assertEquals(1,result.entities.size());assertEquals(s.text.length(),result.entities.get(0).length);
    }
    @Test public void manyFormattedPartsAreNotRejected() {
        TLRPC.TL_textWithEntities s=source("ab ".repeat(400));
        for(int i=0;i<400;i++) {var bold=new TLRPC.TL_messageEntityBold();bold.offset=i*3;bold.length=1;s.entities.add(bold);}
        assertEquals(800,new TranslationText(List.of(s)).texts().size());
    }
}
