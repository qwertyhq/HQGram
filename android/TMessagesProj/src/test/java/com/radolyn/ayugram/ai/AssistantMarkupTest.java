package com.radolyn.ayugram.ai;

import org.commonmark.node.*;
import org.commonmark.parser.Parser;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class AssistantMarkupTest {
    @Test public void digestCountersStaySeparateFromTheList() {
        String text="- One\n- Two\n\n> Без нового: 2\n\n> Не вошло чатов: 1";
        assertEquals("- One\n- Two",AssistantMarkup.digestBody(text));
        assertEquals("Без нового: 2\nНе вошло чатов: 1",AssistantMarkup.digestNote(text));
        assertEquals("",AssistantMarkup.digestNote("Previous summary"));
    }

    private static final String SAMPLE="""
        [1]: {{c1}} [1][2]
        ### Header
        **bold**, *italic*, ~~gone~~, $a+b$
        - [x] item
          - {{c1}}
        1. [1]

        > quote

        | Who | When |
        |---|---|
        | {{c1}} | [2] |

        ~~~java
        // [1] {{c1}}
        ~~~

        `[2]` [source](https://ok.test/) [false](https://bad.test/)
        ![image](https://bad.test/load)
        <img src="https://bad.test/secret">

        ---
        """;
    private final Parser parser=Parser.builder().extensions(Arrays.asList(TablesExtension.create(),StrikethroughExtension.create())).build();
    private AssistantMarkup markup(boolean share) {
        return new AssistantMarkup(Map.of("[1]","[1]","[2]","[2]","{{c1}}","Ann"),Set.of("https://ok.test/"),share);
    }
    private final List<String> urls=new ArrayList<>();
    private final StringBuilder content=new StringBuilder();
    private void inspect(Node node) {
        assertFalse(node instanceof HtmlInline || node instanceof HtmlBlock || node instanceof Image);
        if (node instanceof Link link) urls.add(link.getDestination());
        if (node instanceof Text t) content.append(t.getLiteral());
        if (node instanceof Code code) content.append(code.getLiteral());
        if (node instanceof FencedCodeBlock code) content.append(code.getLiteral());
        for (Node child=node.getFirstChild();child!=null;child=child.getNext()) inspect(child);
    }
    private void parse(AssistantMarkup a,String text) {
        String protectedText=a.protect(text);
        assertEquals(text,a.restore(protectedText));
        Node document=parser.parse(protectedText);
        a.filter(document,0);
        urls.clear();
        content.setLength(0);
        inspect(document);
        assertFalse(content.toString().contains("\ue000"));
    }
    @Test public void streamingPrefixesAndCitations() {
        AssistantMarkup a=markup(false);
        for (int i=0;i<=SAMPLE.length();i++) {
            parse(a,AssistantMarkup.preview(SAMPLE.substring(0,i)));
            parse(a,SAMPLE.substring(0,i));
        }
        assertEquals(List.of("hq-local:[1]","hq-local:{{c1}}","hq-local:[1]","hq-local:[2]","hq-local:{{c1}}",
            "hq-local:[1]","hq-local:{{c1}}","hq-local:[2]","https://ok.test/"),urls);
        assertTrue(content.toString().contains("// [1] {{c1}}"));
        assertTrue(content.toString().contains("source (https://ok.test/)"));
        assertTrue(content.toString().contains("false (https://bad.test/)"));
        assertTrue("Telegram draws the checkbox itself",content.toString().contains("[x] item"));
    }
    @Test public void thoughtsKeepBoldTitles() {
        var text=(org.telegram.tgnet.tl.TL_iv.textConcat)AssistantMarkup.thought("**Dates**\n\nof the **trip").text;
        assertEquals(3,text.texts.size());
        assertTrue(text.texts.get(0) instanceof org.telegram.tgnet.tl.TL_iv.textBold);
        assertEquals("Dates",((org.telegram.tgnet.tl.TL_iv.textPlain)text.texts.get(0).text).text);
        assertEquals("trip",((org.telegram.tgnet.tl.TL_iv.textPlain)text.texts.get(2)).text);
        assertEquals("b\nc\nd\ne",AssistantMarkup.tail("a\n\n**b**\nc\nd\ne"));
        String cut=AssistantMarkup.tail("word ".repeat(60));
        assertTrue(cut.startsWith("…word ") && cut.length()<=161);
    }
    @Test public void thoughtsLoseOnlyParagraphsWithToolNames() {
        assertEquals("**Новости**\n\nСмотрю каналы за сутки.",
            AssistantMarkup.readable("**Новости**\n\nI should call read_news with feed added.\n\nСмотрю каналы за сутки."));
        assertEquals("one\ntwo",AssistantMarkup.readable("one\nthen `telegram.find_chats`, limit 5\ntwo"));
        assertEquals("",AssistantMarkup.readable("Calling read_news(feed=added)"));
        // Whole words only, any language.
        for (String text:List.of("The owner wants an overview of the news, I will look at every channel and sum it up for the last day.",
                "my_read_news is not a tool","read_newsletter","Искал: новости","reading news","a\n\n\n\nb",""))
            assertEquals(text,AssistantMarkup.readable(text));
        for (String name:ReadTools.names()) assertEquals(name,"",AssistantMarkup.readable("Use "+name+"."));
        assertEquals(26,ReadTools.names().size());
    }

    @Test public void onlyThoughtsAreFiltered() {
        Conversation.Turn t=new Conversation.Turn("Что нового?");
        t.timeline.add("Искал чаты: remind");
        t.think("I will use read_news now");
        t.timeline.add("Прочитал новости «Добавленные»");
        t.think("Собираю главное\nchecking search_messages");
        assertEquals(List.of("Искал чаты: remind","Прочитал новости «Добавленные»","Собираю главное"),t.shown());
        assertEquals("the saved timeline stays whole",4,t.timeline.size());
        com.google.gson.Gson gson=new com.google.gson.Gson();
        assertEquals(t.shown(),gson.fromJson(gson.toJson(t),Conversation.Turn.class).shown());
        // An older conversation does not tell the steps from the thoughts.
        Conversation.Turn old=gson.fromJson("{question:'q',timeline:['Looked through 5 chats','call read_news','call read_news\\nok']}",Conversation.Turn.class);
        assertEquals(List.of("Looked through 5 chats","ok"),old.shown());
        old.think("more");
        assertEquals(List.of("Looked through 5 chats","ok","more"),old.shown());
    }

    @Test public void titleWithoutThoughtsIsAPlainLine() {
        AssistantMarkup a=markup(false);
        var head=(org.telegram.tgnet.tl.TL_iv.pageBlockGroup)a.build("","Думал 12 с",List.of(),false,false).blocks.get(0);
        assertTrue(head.no_animate);
        assertEquals("Думал 12 с",((org.telegram.tgnet.tl.TL_iv.textPlain)head.blocks.get(0).text).text);
        assertTrue(a.build("","Думал 12 с",List.of("step"),false,false).blocks.get(0) instanceof org.telegram.tgnet.tl.TL_iv.pageBlockDetails);
        assertTrue(a.build("","",List.of(),false,false).blocks.isEmpty());
        assertEquals("only the status is left",1,a.build("","Думаю…",List.of(),true,false).blocks.size());
    }

    @Test public void shareDropsLocalLinksAndOnlyKnownAddressesSurvive() {
        parse(markup(true),SAMPLE);
        assertEquals(List.of("https://ok.test/"),urls);
        assertTrue(content.toString().contains("Ann"));
        assertTrue(content.toString().contains("// [1] {{c1}}"));
        parse(markup(false),"[name](hq-local:[1]) [name](javascript:alert) [1] [99]");
        assertEquals(List.of("hq-local:[1]"),urls);
        assertTrue(content.toString().contains("[99]"));
    }
}
