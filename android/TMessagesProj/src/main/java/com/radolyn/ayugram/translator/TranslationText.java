/*
 * Formatting strategy adapted from exteraGram's FormattedTranslation.
 * Copyright @exteraGram, 2022-2026. GNU GPL v. 3 or later.
 * Изменено для HQGram.
 */
package com.radolyn.ayugram.translator;

import org.telegram.tgnet.SerializedData;
import org.telegram.tgnet.TLRPC;
import java.util.*;

/** Formatting stays local. Only individually translatable text spans enter the service request. */
public final class TranslationText {
    /** The whole message, and one text sent for it. Telegram's own messages never reach either. */
    public static final int MAX_CHARS=60000,MAX_PART=4096,MAX_OUTPUT=40000;
    private static final class Part {
        final int message;
        final String text;
        final List<TLRPC.MessageEntity> entities;
        final boolean literal;
        Part(int message,String text,List<TLRPC.MessageEntity> entities,boolean literal) {
            this.message=message;this.text=text;this.entities=entities;this.literal=literal;
        }
    }
    private final List<Part> parts=new ArrayList<>();
    private final List<String> texts=new ArrayList<>();
    private final int messages,limit;
    public TranslationText(List<TLRPC.TL_textWithEntities> sources) {
        messages=sources.size();int chars=0;
        for (int i=0;i<messages;i++) {
            TLRPC.TL_textWithEntities source=sources.get(i);
            String text=Objects.requireNonNull(source.text);
            chars+=text.length();if(chars>MAX_CHARS)throw new IllegalArgumentException();
            TreeSet<Integer> boundaries=new TreeSet<>(List.of(0,text.length()));
            List<TLRPC.MessageEntity> valid=new ArrayList<>();
            for (TLRPC.MessageEntity e:source.entities) {
                if (e.offset<0 || e.length<=0 || (long)e.offset+e.length>text.length()) throw new IllegalArgumentException();
                valid.add(e);boundaries.add(e.offset);boundaries.add(e.offset+e.length);
            }
            // Preserve all leading/trailing whitespace without relying on a provider's normalization.
            List<Integer> edges=new ArrayList<>(boundaries);
            for(int j=1;j<edges.size();j++) {
                int a=edges.get(j-1),b=edges.get(j);
                while(a<b && Character.isWhitespace(text.charAt(a)))a++;
                while(b>a && Character.isWhitespace(text.charAt(b-1)))b--;
                boundaries.add(a);boundaries.add(b);
                while(b-a>MAX_PART) {
                    boundaries.add(a=cut(text,a));
                    while(Character.isWhitespace(text.charAt(a)))a++;
                    boundaries.add(a);
                }
            }
            int left=0;
            for(int right:boundaries) {
                if(right<=left)continue;
                List<TLRPC.MessageEntity> active=new ArrayList<>();boolean literal=true;
                String value=text.substring(left,right);
                for(int j=0;j<value.length();j++)if(!Character.isWhitespace(value.charAt(j)))literal=false;
                for(TLRPC.MessageEntity e:valid)if(e.offset<=left && e.offset+e.length>=right) {
                    active.add(e);
                    if (!format(e)) literal=true;
                }
                parts.add(new Part(i,value,active,literal));left=right;
                if(!literal)texts.add(value);
            }
        }
        limit=Math.max(MAX_OUTPUT,chars*4);
    }
    /** Where a long text is divided: after a line or sentence, else after a word, else between two characters. */
    private static int cut(String text,int from) {
        int end=from+MAX_PART,word=0;
        for(int i=end;i>from+MAX_PART/2 || word==0 && i>from;i--) {
            char last=text.charAt(i-1);boolean gap=Character.isWhitespace(text.charAt(i)) && !Character.isWhitespace(last);
            if(i>from+MAX_PART/2 && ("。！？".indexOf(last)>=0 || gap && (text.charAt(i)=='\n' || ".!?…".indexOf(last)>=0)))return i;
            if(gap && word==0)word=i;
        }
        return word!=0?word:Character.isSurrogatePair(text.charAt(end-1),text.charAt(end))?end-1:end;
    }
    private static boolean format(TLRPC.MessageEntity e) {
        return e instanceof TLRPC.TL_messageEntityBold || e instanceof TLRPC.TL_messageEntityItalic
            || e instanceof TLRPC.TL_messageEntityUnderline || e instanceof TLRPC.TL_messageEntityStrike
            || e instanceof TLRPC.TL_messageEntitySpoiler || e instanceof TLRPC.TL_messageEntityBlockquote
            || e instanceof TLRPC.TL_messageEntityTextUrl;
    }
    public List<String> texts() { return texts; }
    public List<TLRPC.TL_textWithEntities> restore(List<String> translated) {
        if(translated.size()!=texts.size())throw new IllegalArgumentException();
        List<TLRPC.TL_textWithEntities> output=new ArrayList<>();
        List<StringBuilder> text=new ArrayList<>();
        List<Map<TLRPC.MessageEntity,TLRPC.MessageEntity>> previous=new ArrayList<>();
        for(int i=0;i<messages;i++) { output.add(new TLRPC.TL_textWithEntities());text.add(new StringBuilder());previous.add(new IdentityHashMap<>()); }
        int index=0,total=0;
        for(Part p:parts) {
            String value=p.literal?p.text:translated.get(index++);
            if(value==null || !p.literal && value.isBlank() || (total+=value.length())>limit)throw new IllegalArgumentException();
            StringBuilder buffer=text.get(p.message);int start=buffer.length();buffer.append(value);
            Map<TLRPC.MessageEntity,TLRPC.MessageEntity> active=new IdentityHashMap<>();
            for(TLRPC.MessageEntity source:p.entities) {
                TLRPC.MessageEntity entity=previous.get(p.message).get(source);
                if(entity!=null && entity.offset+entity.length==start)entity.length+=value.length();
                else {entity=copy(source);entity.offset=start;entity.length=value.length();output.get(p.message).entities.add(entity);}
                active.put(source,entity);
            }
            previous.set(p.message,active);
        }
        for(int i=0;i<messages;i++)output.get(i).text=text.get(i).toString();
        return output;
    }
    private static TLRPC.MessageEntity copy(TLRPC.MessageEntity source) {
        SerializedData out=new SerializedData();
        try {
            source.serializeToStream(out);SerializedData in=new SerializedData(out.toByteArray());
            try {
                TLRPC.MessageEntity result=TLRPC.MessageEntity.TLdeserialize(in,in.readInt32(true),true);
                if(result instanceof TLRPC.TL_messageEntityCustomEmoji && source instanceof TLRPC.TL_messageEntityCustomEmoji)
                    ((TLRPC.TL_messageEntityCustomEmoji)result).document=((TLRPC.TL_messageEntityCustomEmoji)source).document;
                return result;
            } finally {in.cleanup();}
        } finally {out.cleanup();}
    }
}
