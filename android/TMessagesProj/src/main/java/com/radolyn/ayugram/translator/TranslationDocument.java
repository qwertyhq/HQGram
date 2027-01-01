/* Изменено для HQGram. */
package com.radolyn.ayugram.translator;

import java.lang.reflect.*;
import java.util.*;
import org.telegram.messenger.TranslateController;
import org.telegram.tgnet.*;
import org.telegram.tgnet.tl.TL_iv;
import org.telegram.tlgen.*;

/** A local copy of Telegram's structure. Only text leaves are passed to the translation service. */
public final class TranslationDocument {
    /**
     * The only parts of a rich message whose text may leave the device, subclasses included. Links, addresses, names,
     * cards, wallets, dates and code are absent here just as in TranslationText, and so is any type Telegram adds later.
     */
    private static final Set<Class<?>> SENT=Set.of(
        TL_iv.textPlain.class,TL_iv.textBold.class,TL_iv.textItalic.class,TL_iv.textUnderline.class,TL_iv.textStrike.class,
        TL_iv.textUrl.class,TL_iv.textConcat.class,TL_iv.textSubscript.class,TL_iv.textSuperscript.class,TL_iv.textMarked.class,
        TL_iv.textAnchor.class,TL_iv.textSpoiler.class,
        TL_iv.pageBlockTitle.class,TL_iv.pageBlockSubtitle.class,TL_iv.pageBlockAuthorDate.class,TL_iv.pageBlockHeader.class,
        TL_iv.pageBlockSubheader.class,TL_iv.pageBlockParagraph.class,TL_iv.pageBlockFooter.class,TL_iv.pageBlockKicker.class,
        TL_iv.pageBlockHeading1.class,TL_iv.pageBlockHeading2.class,TL_iv.pageBlockHeading3.class,
        TL_iv.pageBlockHeading4.class,TL_iv.pageBlockHeading5.class,TL_iv.pageBlockHeading6.class,
        TL_iv.pageBlockBlockquote.class,TL_iv.pageBlockBlockquoteBlocks.class,TL_iv.pageBlockPullquote.class,
        TL_iv.pageBlockGroup.class,TL_iv.pageBlockDetails.class,TL_iv.pageBlockThinking.class,
        TL_iv.pageBlockList.class,TL_iv.pageBlockOrderedList.class,TLGen_PageListItem.class,TLGen_PageListOrderedItem.class,
        TL_iv.pageBlockTable.class,TLGen_PageTableRow.class,TLGen_PageTableCell.class,TL_iv.pageBlockRelatedArticles.class,
        TL_iv.pageBlockPhoto.class,TL_iv.pageBlockVideo.class,TL_iv.pageBlockAudio.class,TL_iv.pageBlockMap.class,
        TL_iv.pageBlockDocument.class,TL_iv.pageBlockCover.class,TL_iv.pageBlockCollage.class,TL_iv.pageBlockSlideshow.class,
        TL_iv.pageBlockEmbed.class,TL_iv.pageBlockEmbedPost.class,TLGen_PageCaption.class);
    public static final class Result {
        public TLRPC.TL_textWithEntities text;
        public TranslateController.PollText poll;
        public TLGen_RichMessage rich;
        public boolean transcription;
    }
    private final Result result=new Result();
    private final List<TLRPC.TL_textWithEntities> texts=new ArrayList<>();
    private final List<TL_iv.textPlain> leaves=new ArrayList<>();
    public TranslationDocument(TLRPC.Message source) {
        if(source.rich_message!=null) {
            SerializedData out=new SerializedData();
            try {
                source.rich_message.serializeToStream(out);SerializedData in=new SerializedData(out.toByteArray());
                try {result.rich=TLGen_RichMessage.TLdeserialize(in,in.readInt32(true),true);}
                finally {in.cleanup();}
            }finally{out.cleanup();}
            Set<Object> visited=Collections.newSetFromMap(new IdentityHashMap<>());
            for(TL_iv.PageBlock block:result.rich.blocks)walk(block,visited,0);
        } else if(source.media instanceof TLRPC.TL_messageMediaPoll poll) {
            result.poll=TranslateController.PollText.fromPoll(poll);
            texts.add(result.poll.question);
            for(TLRPC.PollAnswer answer:result.poll.answers)texts.add(answer.text);
            if(result.poll.solution!=null)texts.add(result.poll.solution);
        } else {
            result.transcription=source.voiceTranscriptionOpen && source.voiceTranscriptionFinal && source.voiceTranscription!=null;
            TLRPC.TL_textWithEntities text=new TLRPC.TL_textWithEntities();
            text.text=result.transcription?source.voiceTranscription:source.message;
            if(!result.transcription)text.entities=source.entities;
            texts.add(text);
        }
    }
    private static boolean sent(Class<?> type) {
        for(;type!=null;type=type.getSuperclass())if(SENT.contains(type))return true;
        return false;
    }
    private void walk(Object node,Set<Object> visited,int depth) {
        if(node==null || !visited.add(node))return;
        if(depth>32 || visited.size()>8192)throw new IllegalArgumentException();
        if(node instanceof TL_iv.textPlain plain) {
            TLRPC.TL_textWithEntities text=new TLRPC.TL_textWithEntities();text.text=plain.text;texts.add(text);leaves.add(plain);return;
        }
        if(node instanceof List<?> list) {for(Object child:list)walk(child,visited,depth+1);return;}
        if(!sent(node.getClass()))return;
        for(Field field:node.getClass().getFields()) {
            if(Modifier.isStatic(field.getModifiers()) || field.getName().equals("parentRichText"))continue;
            if(!TLObject.class.isAssignableFrom(field.getType()) && !List.class.isAssignableFrom(field.getType()))continue;
            try{walk(field.get(node),visited,depth+1);}catch(IllegalAccessException impossible){throw new IllegalArgumentException();}
        }
    }
    public List<TLRPC.TL_textWithEntities> texts() {return texts;}
    public Result restore(List<TLRPC.TL_textWithEntities> values) {
        if(values.size()!=texts.size())throw new IllegalArgumentException();
        if(result.rich!=null) {for(int i=0;i<leaves.size();i++)leaves.get(i).text=values.get(i).text;}
        else if(result.poll!=null) {
            int index=0;result.poll.question=values.get(index++);
            for(TLRPC.PollAnswer answer:result.poll.answers)answer.text=values.get(index++);
            if(result.poll.solution!=null)result.poll.solution=values.get(index);
        } else result.text=values.get(0);
        return result;
    }
}
