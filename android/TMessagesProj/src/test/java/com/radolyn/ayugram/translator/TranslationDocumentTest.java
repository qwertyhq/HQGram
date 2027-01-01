package com.radolyn.ayugram.translator;

import org.junit.Test;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_iv;
import org.telegram.tgnet.tl.TL_keyboard;
import org.telegram.tlgen.*;
import java.lang.reflect.*;
import java.util.*;
import static org.junit.Assert.*;

public class TranslationDocumentTest {
    private TL_iv.textPlain plain(String value) {var text=new TL_iv.textPlain();text.text=value;return text;}
    private TLRPC.TL_textWithEntities result(String value) {var text=new TLRPC.TL_textWithEntities();text.text=value;return text;}
    @Test public void richStructureAndLinkTargetSurviveWithoutMutatingSource() {
        TLRPC.Message source=new TLRPC.TL_message();source.rich_message=new TLGen_RichMessage();
        var paragraph=new TL_iv.pageBlockParagraph();var bold=new TL_iv.textBold();var url=new TL_iv.textUrl();
        url.url="https://example.org/a";url.text=plain("hello");bold.text=url;paragraph.text=bold;source.rich_message.blocks.add(paragraph);
        TranslationDocument document=new TranslationDocument(source);
        assertEquals(1,document.texts().size());assertEquals("hello",document.texts().get(0).text);
        var translated=document.restore(List.of(result("привет")));
        var copy=(TL_iv.textBold)translated.rich.blocks.get(0).text;
        assertEquals("https://example.org/a",((TL_iv.textUrl)copy.text).url);
        assertEquals("привет",((TL_iv.textPlain)copy.text.text).text);
        assertEquals("hello",((TL_iv.textPlain)url.text).text);
    }
    @Test public void codeInRichMessageStaysLiteral() {
        TLRPC.Message source=new TLRPC.TL_message();source.rich_message=new TLGen_RichMessage();
        var paragraph=new TL_iv.pageBlockParagraph();var code=new TL_iv.textFixed();code.text=plain("print(42)");paragraph.text=code;
        source.rich_message.blocks.add(paragraph);
        TranslationDocument document=new TranslationDocument(source);
        assertTrue(document.texts().isEmpty());
        assertEquals("print(42)",((TL_iv.textPlain)document.restore(List.of()).rich.blocks.get(0).text.text).text);
    }
    private static final Set<Class<?>> TRANSLATED=Set.of(TL_iv.textPlain.class,TL_iv.textBold.class,TL_iv.textItalic.class,
        TL_iv.textUnderline.class,TL_iv.textStrike.class,TL_iv.textUrl.class,TL_iv.textConcat.class,TL_iv.textSubscript.class,
        TL_iv.textSuperscript.class,TL_iv.textMarked.class,TL_iv.textAnchor.class,TL_iv.textSpoiler.class);
    private List<String> sent(TL_iv.PageBlock block) {
        TLRPC.Message source=new TLRPC.TL_message();source.rich_message=new TLGen_RichMessage();source.rich_message.blocks.add(block);
        List<String> out=new ArrayList<>();for(var text:new TranslationDocument(source).texts())out.add(text.text);return out;
    }
    private List<String> sent(TL_iv.RichText text) {var block=new TL_iv.pageBlockParagraph();block.text=text;return sent(block);}
    private TL_iv.RichText filled(Class<?> type) throws Exception {
        var node=(TL_iv.RichText)type.getDeclaredConstructor().newInstance();
        for(Class<?> owner=type;owner!=Object.class;owner=owner.getSuperclass())for(Field field:owner.getDeclaredFields()) {
            if(Modifier.isStatic(field.getModifiers()) || field.getName().equals("parentRichText"))continue;
            field.setAccessible(true);
            if(field.getType()==String.class)field.set(node,"secret");
            if(field.getType()==TL_iv.RichText.class)field.set(node,plain("secret"));
            if(field.getType()==TL_keyboard.InlineButtonType.class) {var url=new TL_keyboard.TL_inlineButtonTypeUrl();url.url="secret";field.set(node,url);}
        }
        if(node instanceof TL_iv.textConcat)node.texts.add(plain("secret"));
        return node;
    }
    @Test public void onlyPlainFormattingLeavesTheDevice() throws Exception {
        Set<Class<?>> translated=new HashSet<>();int checked=0;
        for(Class<?> type:TL_iv.class.getDeclaredClasses()) {
            if(!TL_iv.RichText.class.isAssignableFrom(type) || Modifier.isAbstract(type.getModifiers()))continue;
            checked++;List<String> sent=sent(filled(type));
            if(!sent.isEmpty())translated.add(type);
            for(String text:sent)assertEquals(type.getSimpleName(),"secret",text);
        }
        assertEquals(TRANSLATED,translated);assertTrue(checked>TRANSLATED.size());
    }
    private void literal(TL_iv.RichText text) {text.text=plain("secret");assertEquals(text.getClass().getSimpleName(),List.of(),sent(text));}
    @Test public void bankCardStaysLiteral() {literal(new TL_iv.textBankCard());}
    @Test public void walletStaysLiteral() {literal(new TL_iv.textTonAddress());}
    @Test public void automaticLinkStaysLiteral() {var text=new TL_iv.textAutoUrl();text.url="u";literal(text);}
    @Test public void automaticEmailStaysLiteral() {var text=new TL_iv.textAutoEmail();text.email="e";literal(text);}
    @Test public void automaticPhoneStaysLiteral() {literal(new TL_iv.textAutoPhone());}
    @Test public void emailStaysLiteral() {var text=new TL_iv.textEmail();text.email="e";literal(text);}
    @Test public void phoneStaysLiteral() {var text=new TL_iv.textPhone();text.phone="p";literal(text);}
    @Test public void mentionStaysLiteral() {literal(new TL_iv.textMention());}
    @Test public void mentionByNameStaysLiteral() {literal(new TL_iv.textMentionName());}
    @Test public void hashtagStaysLiteral() {literal(new TL_iv.textHashtag());}
    @Test public void cashtagStaysLiteral() {literal(new TL_iv.textCashtag());}
    @Test public void botCommandStaysLiteral() {literal(new TL_iv.textBotCommand());}
    @Test public void dateStaysLiteral() {literal(new TL_iv.textDate());}
    @Test public void codeBlockAndFormulaStayLiteral() {
        var code=new TL_iv.pageBlockPreformatted();code.text=plain("secret");code.language="java";assertEquals(List.of(),sent(code));
        var math=new TL_iv.pageBlockMath();math.source="secret";assertEquals(List.of(),sent(math));
    }
    @Test public void literalNeighboursKeepTheirPlace() {
        TLRPC.Message source=new TLRPC.TL_message();source.rich_message=new TLGen_RichMessage();
        var card=new TL_iv.textBankCard();card.text=plain("4242 4242");
        var line=new TL_iv.textConcat();line.texts.add(plain("pay to "));line.texts.add(card);line.texts.add(plain(" today"));
        var block=new TL_iv.pageBlockParagraph();block.text=line;source.rich_message.blocks.add(block);
        TranslationDocument document=new TranslationDocument(source);
        assertEquals(2,document.texts().size());
        var texts=document.restore(List.of(result("оплати на "),result(" сегодня"))).rich.blocks.get(0).text.texts;
        assertEquals("оплати на ",((TL_iv.textPlain)texts.get(0)).text);
        assertEquals("4242 4242",((TL_iv.textPlain)texts.get(1).text).text);
        assertEquals(" сегодня",((TL_iv.textPlain)texts.get(2)).text);
    }
    @Test public void listsTablesQuotesAndCaptionsAreTranslated() {
        var list=new TL_iv.pageBlockList();var item=new TLGen_PageListItem_pageListItemText();item.text=plain("item");list.items.add(item);
        assertEquals(List.of("item"),sent(list));
        var table=new TL_iv.pageBlockTable();table.title=plain("title");var row=new TLGen_PageTableRow();var cell=new TLGen_PageTableCell();
        cell.text=plain("cell");cell.flags=1<<7;row.cells.add(cell);table.rows.add(row);assertEquals(Set.of("title","cell"),new HashSet<>(sent(table)));
        var quote=new TL_iv.pageBlockBlockquote();quote.text=plain("quote");quote.caption=plain("author");
        assertEquals(Set.of("quote","author"),new HashSet<>(sent(quote)));
        var photo=new TL_iv.pageBlockPhoto();photo.caption=new TLGen_PageCaption();photo.caption.text=plain("photo");photo.caption.credit=plain("credit");
        assertEquals(Set.of("photo","credit"),new HashSet<>(sent(photo)));
    }
    @Test public void longArticleIsNotRejected() {
        TLRPC.Message source=new TLRPC.TL_message();source.rich_message=new TLGen_RichMessage();
        for(int i=0;i<1500;i++) {var block=new TL_iv.pageBlockParagraph();block.text=plain("p"+i);source.rich_message.blocks.add(block);}
        assertEquals(1500,new TranslationDocument(source).texts().size());
    }
}
