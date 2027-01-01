package com.radolyn.ayugram.ai;

import org.commonmark.node.*;
import org.telegram.tgnet.tl.TL_iv;
import org.telegram.tlgen.*;
import org.telegram.ui.Components.MarkdownParser;
import java.util.*;
import java.util.regex.*;

/** The only links allowed in a local answer are known citations and exact source URLs. */
final class AssistantMarkup {
    private static final Pattern REF=Pattern.compile("\\{\\{(c[0-9]{1,9})\\}\\}|\\[([0-9]{1,9})\\]");
    private static final Pattern URL=Pattern.compile("https?://[^\\s<>\\[\\]\\u0000-\\u001f]+");
    static final String LOCAL="hq-local:";
    private final Map<String,String> labels;
    private final Set<String> allowed;
    private final boolean export;
    private final List<String> refs=new ArrayList<>();
    private String prefix;

    AssistantMarkup(Map<String,String> labels,Set<String> allowed,boolean export) {
        this.labels=labels;
        this.allowed=allowed;
        this.export=export;
    }

    static void addresses(String source,Set<String> urls) {
        Matcher m=URL.matcher(source);
        while (m.find()) urls.add(m.group().replaceFirst("[.,;!?)]+$",""));
    }

    String protect(String source) {
        prefix="\ue000";
        while (source.contains(prefix)) prefix+="\ue001";
        refs.clear();
        StringBuffer out=new StringBuffer();
        Matcher m=REF.matcher(source);
        while (m.find()) {
            m.appendReplacement(out,prefix+refs.size()+"\ue002");
            refs.add(m.group());
        }
        m.appendTail(out);
        return out.toString();
    }

    private Matcher tokens(String s) { return Pattern.compile(prefix+"([0-9]{1,8})\ue002").matcher(s); }
    private String ref(Matcher m) {
        int i=Integer.parseInt(m.group(1));
        return i<refs.size()?refs.get(i):m.group();
    }

    String restore(String text) {
        Matcher m=tokens(text);
        StringBuffer out=new StringBuffer();
        while (m.find()) m.appendReplacement(out,Matcher.quoteReplacement(ref(m)));
        m.appendTail(out);
        return out.toString();
    }

    private void replace(Node n,String value) {
        n.insertBefore(new Text(value));
        n.unlink();
    }

    private void inline(Text n) {
        String s=n.getLiteral();
        Matcher m=tokens(s);
        int start=0;
        while (m.find()) {
            if (start<m.start()) n.insertBefore(new Text(s.substring(start,m.start())));
            String key=ref(m);
            if (!labels.containsKey(key)) n.insertBefore(new Text(key));
            else if (!export) {
                Link link=new Link(LOCAL+key,null);
                link.appendChild(new Text(labels.get(key)));
                n.insertBefore(link);
            } else if (key.startsWith("{")) n.insertBefore(new Text(labels.get(key)));
            start=m.end();
        }
        n.setLiteral(s.substring(start));
    }

    void filter(Node parent,int depth) {
        if (depth>48) throw new IllegalArgumentException();
        for (Node n=parent.getFirstChild(),next;n!=null;n=next) {
            next=n.getNext();
            if (n instanceof HtmlBlock html) {
                Paragraph p=new Paragraph();
                p.appendChild(new Text(restore(html.getLiteral())));
                n.insertBefore(p);
                n.unlink();
            } else if (n instanceof HtmlInline html) replace(n,restore(html.getLiteral()));
            else if (n instanceof Code code) code.setLiteral(restore(code.getLiteral()));
            else if (n instanceof FencedCodeBlock code) code.setLiteral(restore(code.getLiteral()));
            else if (n instanceof IndentedCodeBlock code) code.setLiteral(restore(code.getLiteral()));
            else if (n instanceof Text text) inline(text);
            else if (n instanceof Image || n instanceof Link) {
                String url=restore(n instanceof Link l?l.getDestination():((Image)n).getDestination());
                StringBuilder label=new StringBuilder();
                n.accept(new AbstractVisitor(){
                    @Override public void visit(Text t) { label.append(restore(t.getLiteral())); }
                    @Override public void visit(Code t) { label.append(restore(t.getLiteral())); }
                });
                String full=label.length()==0 || url.contentEquals(label)?url:label+" ("+url+")";
                if (n instanceof Link && allowed.contains(url) && URL.matcher(url).matches()) {
                    Link link=new Link(url,null);
                    link.appendChild(new Text(full));
                    n.insertBefore(link);
                    n.unlink();
                } else replace(n,full);
            } else filter(n,depth+1);
        }
    }

    /** Hold an unfinished marker until the next chunk. The final answer always uses the original. */
    static String preview(String text) {
        int start=text.lastIndexOf('\n')+1;
        String line=text.substring(start);
        if (line.startsWith("|") && !line.endsWith("|")) return text.substring(0,start);
        int link=line.lastIndexOf('[');
        if (link>=0 && (line.indexOf(']',link)<0 || line.indexOf("](",link)>=0 && line.indexOf(')',link)<0))
            line=line.substring(0,link);
        for (String token:new String[]{"**","`"}) {
            int open=-1;
            for (int i=0;(i=line.indexOf(token,i))>=0;i+=token.length()) open=open<0?i:-1;
            if (open>=0 && !line.startsWith("```")) line=line.substring(0,open)+line.substring(open+token.length());
        }
        if (line.endsWith("*") && !line.endsWith("**")) line=line.substring(0,line.length()-1);
        return text.substring(0,start)+line;
    }

    static String digestBody(String text) {
        int at=text.indexOf("\n\n> ");
        return at<0?text:text.substring(0,at);
    }

    static String digestNote(String text) {
        int at=text.indexOf("\n\n> ");
        return at<0?"":text.substring(at+4).replace("\n\n> ","\n").replace("\n> ","\n");
    }

    static TL_iv.textPlain plain(String value) {
        TL_iv.textPlain text=new TL_iv.textPlain();
        text.text=value;
        return text;
    }

    static TL_iv.pageBlockParagraph line(String text) {
        TL_iv.pageBlockParagraph p=new TL_iv.pageBlockParagraph();
        p.text=plain(text);
        return p;
    }

    private static final Pattern TOOL=Pattern.compile("(?<![\\p{L}\\p{N}_])(?:"+String.join("|",ReadTools.names())+")(?![\\p{L}\\p{N}_])");

    /** Names of the tools mean nothing to the owner: a paragraph of a thought with such a name is not shown. */
    static String readable(String thought) {
        if (!TOOL.matcher(thought).find()) return thought;
        List<String> kept=new ArrayList<>();
        for (String part:thought.split("\n")) if (!TOOL.matcher(part).find()) kept.add(part);
        return String.join("\n",kept).replaceAll("\n{3,}","\n\n").trim();
    }

    /** Reasoning summaries mark their titles with **. */
    static TL_iv.pageBlockParagraph thought(String text) {
        TL_iv.pageBlockParagraph p=new TL_iv.pageBlockParagraph();
        TL_iv.textConcat all=new TL_iv.textConcat();
        String[] parts=text.split("\\*\\*",-1);
        for (int i=0;i<parts.length;i++) {
            if (parts[i].isEmpty()) continue;
            if (i%2==0 || i==parts.length-1) all.texts.add(plain(parts[i]));
            else {
                TL_iv.textBold bold=new TL_iv.textBold();
                bold.text=plain(parts[i]);
                all.texts.add(bold);
            }
        }
        p.text=all.texts.size()==1?all.texts.get(0):all;
        return p;
    }

    /** The last lines of a thought, cut at a word. */
    static String tail(String text) {
        List<String> lines=new ArrayList<>();
        for (String s:text.replace("**","").split("\\n")) if (!s.trim().isEmpty()) lines.add(s.trim());
        String s=String.join("\n",lines.subList(Math.max(0,lines.size()-4),lines.size()));
        if (s.length()<=160) return s;
        s=s.substring(s.length()-160);
        int space=s.indexOf(' ');
        return "…"+(space<0?s:s.substring(space+1));
    }

    TLGen_RichMessage build(String answer,String title,List<String> history,boolean thinking,boolean open) {
        TLGen_RichMessage message=new TLGen_RichMessage();
        if (thinking) {
            TL_iv.pageBlockThinking head=new TL_iv.pageBlockThinking();
            head.text=plain(title);
            message.blocks.add(head);
            if (!history.isEmpty()) {
                String tail=tail(history.get(history.size()-1));
                if (!tail.isEmpty()) message.blocks.add(line(tail));
            }
        } else if (!history.isEmpty()) {
            TL_iv.pageBlockDetails details=new TL_iv.pageBlockDetails();
            details.title=plain(title);
            details.open=open;
            for (String step:history) if (!step.isEmpty()) details.blocks.add(thought(step));
            message.blocks.add(details);
        } else if (!title.isEmpty()) {
            // Nothing to unfold. The title is shown at once while the answer below it is typed.
            TL_iv.pageBlockGroup head=new TL_iv.pageBlockGroup();
            head.id="steps";
            head.no_animate=true;
            head.blocks.add(line(title));
            message.blocks.add(head);
        }
        if (!answer.isEmpty()) {
            ArrayList<TL_iv.PageBlock> blocks=new ArrayList<>();
            try {
                if (answer.length()<=65536 && !Pattern.compile("(?m)^.{8193}").matcher(answer).find())
                    MarkdownParser.parse(protect(answer),blocks,node -> filter(node,0));
            } catch (RuntimeException | StackOverflowError malformed) { blocks.clear(); }
            if (blocks.isEmpty()) blocks.add(line(answer));
            message.blocks.addAll(blocks);
        }
        return message;
    }
}
