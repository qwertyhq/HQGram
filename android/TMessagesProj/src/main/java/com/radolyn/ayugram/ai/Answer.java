package com.radolyn.ayugram.ai;

import java.util.*;
import java.util.function.IntPredicate;
import java.util.regex.*;

/** Presentation-only citation numbers. The original source numbers remain unchanged. */
final class Answer {
    private static final Pattern REFERENCE=Pattern.compile("\\s*\\[[0-9]+(?:\\s*[,;]\\s*[0-9]+)*\\](?!\\()(?:\\s*[,;]?\\s*\\[[0-9]+(?:\\s*[,;]\\s*[0-9]+)*\\](?!\\())*");
    private static final Pattern DIGITS=Pattern.compile("[0-9]+");
    private static final Pattern BLOCK=Pattern.compile("^\\s*(?:[-*+•#>|`~]|[0-9]+[.)])");
    private static final Pattern ITEM=Pattern.compile("^\\s*(?:[-*+•]|[0-9]+[.)])\\s");
    static final class Prepared {
        final String text;
        final List<Integer> references;
        Prepared(String text,List<Integer> references) { this.text=text;this.references=List.copyOf(references); }
    }

    static Prepared prepare(String source,IntPredicate valid) {
        List<Integer> references=new ArrayList<>();
        String[] lines=source.trim().split("\n",-1);
        StringBuilder out=new StringBuilder();
        boolean fenced=false;
        for(int i=0;i<lines.length;i++) {
            String line=lines[i];
            boolean fence=line.trim().startsWith("```");
            if(i>0)out.append('\n');
            if(fenced || fence) { out.append(line);if(fence)fenced=!fenced;continue; }
            line=line.replaceFirst("^(\\s*)•\\s*","$1- ").replaceFirst("^#{1,6}\\s+","##### ");
            Set<Integer> shown=new LinkedHashSet<>();
            Matcher match=REFERENCE.matcher(line);
            StringBuffer prepared=new StringBuffer();
            while(match.find()) {
                StringBuilder replacement=new StringBuilder();
                Matcher digits=DIGITS.matcher(match.group());
                while(digits.find()) {
                    int n;
                    try { n=Integer.parseInt(digits.group()); } catch(NumberFormatException ignored) { continue; }
                    if(!valid.test(n) || shown.contains(n) || shown.size()>=2)continue;
                    shown.add(n);
                    if(!references.contains(n))references.add(n);
                    replacement.append('\u00a0').append('[').append(references.indexOf(n)+1).append(']');
                }
                match.appendReplacement(prepared,Matcher.quoteReplacement(replacement.toString()));
            }
            match.appendTail(prepared);
            String text=prepared.toString().trim();
            int next=i+1;
            while(next<lines.length && lines[next].trim().isEmpty())next++;
            if(!text.isEmpty() && text.length()<=40 && next<lines.length && shown.isEmpty()
                    && !text.contains("**") && ".,;!?".indexOf(text.charAt(text.length()-1))<0
                    && !BLOCK.matcher(text).find() && !line.isEmpty() && !Character.isWhitespace(line.charAt(0))
                    && ITEM.matcher(lines[next]).find())
                prepared=new StringBuffer("##### "+(text.endsWith(":")?text.substring(0,text.length()-1):text));
            out.append(prepared);
        }
        return new Prepared(out.toString(),references);
    }
}
