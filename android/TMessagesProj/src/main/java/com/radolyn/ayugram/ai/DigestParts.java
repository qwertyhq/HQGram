package com.radolyn.ayugram.ai;
import com.google.gson.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.*;
import java.util.regex.*;
/** In-memory parts of a read-only summary. Request numbers belong only to their own batch. */
final class DigestParts {
    private static final AtomicLong ids=new AtomicLong();
    private static final Pattern REFERENCE=Pattern.compile("\\[([0-9][0-9,\\s]*)\\]");
    private static final Pattern LABEL=Pattern.compile("\\{\\{(c[1-9][0-9]*)\\}\\}");
    static final class Part {
        final long key;
        final String chat,topic;
        /** Posts of a channel. Nobody waits for an answer there. */
        final boolean channel;
        final JsonArray messages;
        Part(String chat,String topic,JsonArray messages){
            this(chat,topic,false,messages);
        }
        Part(String chat,String topic,boolean channel,JsonArray messages){
            this(ids.incrementAndGet(),chat,topic(topic),channel,messages);
        }
        private Part(long key,String chat,String topic,boolean channel,JsonArray messages){
            this.key=key;
            this.chat=chat;
            this.topic=topic;
            this.channel=channel;
            this.messages=messages;
        }
        Part withMessages(JsonArray messages){
            return new Part(key,chat,topic,channel,messages);
        }
        Set<Integer> references(){
            Set<Integer> out=new LinkedHashSet<>();
            for(JsonElement item:messages)try{
                out.add(item.getAsJsonObject().get("number").getAsInt());
            }
            catch(RuntimeException ignored){
            }
            return out;
        }
        JsonObject json(int number){
            JsonObject row=new JsonObject();
            row.addProperty("part",number);
            row.addProperty("chat",chat);
            if(!topic.isEmpty())row.addProperty("topic",topic);
            if(channel)row.addProperty("channel",true);
            row.add("messages",messages);
            return row;
        }
    }
    static final class Batch {
        final List<Part> parts;
        final int retry,depth;
        Batch(List<Part> parts,int retry,int depth){
            this.parts=List.copyOf(parts);
            this.retry=retry;
            this.depth=depth;
        }
        JsonObject payload(){
            JsonArray rows=new JsonArray();
            for(int i=0;i<parts.size();i++)rows.add(parts.get(i).json(i+1));
            JsonObject out=new JsonObject();
            out.add("parts",rows);
            return out;
        }
    }
    /** Each dispatch validates at most 64 messages, including a very large single topic. */
    static final class Preparation implements Runnable {
        private final Batch source;
        private final Function<Part,Part> prune;
        private final Consumer<Runnable> post;
        private final Consumer<Batch> ready;
        private final List<Part> valid=new ArrayList<>();
        private JsonArray kept=new JsonArray();
        private int partAt,messageAt;
        Preparation(Batch source,Function<Part,Part> prune,Consumer<Runnable> post,Consumer<Batch> ready) {
            this.source=source;this.prune=prune;this.post=post;this.ready=ready;
        }
        @Override public void run() {
            if(partAt==source.parts.size()) { ready.accept(new Batch(valid,source.retry,source.depth));return; }
            Part part=source.parts.get(partAt);
            JsonArray slice=new JsonArray();
            for(int end=Math.min(part.messages.size(),messageAt+64);messageAt<end;messageAt++)slice.add(part.messages.get(messageAt));
            Part checked=prune.apply(part.withMessages(slice));
            if(checked!=null)kept.addAll(checked.messages);
            if(messageAt==part.messages.size()) {
                if(!kept.isEmpty())valid.add(kept.size()==part.messages.size()?part:part.withMessages(kept));
                partAt++;messageAt=0;kept=new JsonArray();
            }
            post.accept(this);
        }
    }

    static final class Summary {
        final Part part;
        final String summary,waiting;
        final boolean important;
        Summary(Part part,String summary,String waiting,boolean important){
            this.part=part;
            this.summary=summary;
            this.waiting=waiting;
            this.important=important;
        }
    }
    static final class Reply {
        final String text;
        final boolean limited,tooLong;
        boolean changed;
        Map<Integer,Summary> parsed;
        private Reply(String text,boolean limited,boolean tooLong){
            this.text=text;
            this.limited=limited;
            this.tooLong=tooLong;
        }
        static Reply ok(String text){
            return new Reply(text,false,false);
        }
        static Reply ok(String text,Batch batch){
            Reply reply=ok(text);
            reply.parsed=parse(text,batch,batch.retry>0);
            return reply;
        }
        static Reply changed(){
            Reply reply=failed();
            reply.changed=true;
            return reply;
        }
        static Reply failed(){
            return new Reply(null,false,false);
        }
        static Reply limited(){
            return new Reply(null,true,false);
        }
        static Reply tooLong(){
            return new Reply(null,false,true);
        }
    }
    static final class Result {
        final List<Summary> summaries;
        final List<Part> omitted;
        final boolean complete,limited,stopped;
        Result(List<Summary> summaries,List<Part> omitted,boolean stopped,boolean limited){
            this.summaries=summaries;
            this.omitted=omitted;
            this.stopped=stopped;
            this.limited=limited;
            complete=!stopped&&omitted.isEmpty();
        }
    }
    interface Backend {
        boolean live();
        /** Drop messages that disappeared or became protected. Edits keep their original snapshot. */
        Part prune(Part part);
        default boolean visible(Part part){
            return prune(part)!=null;
        }
        // The Android host yields between batches so three slots do not block one frame.
        default boolean defer(Runnable resume) { return false; }
        default void prepare(Batch batch,Consumer<Batch> ready) {
            List<Part> valid=new ArrayList<>();
            for(Part part:batch.parts) {
                Part clean=prune(part);
                if(clean!=null&&!clean.messages.isEmpty())valid.add(clean);
            }
            ready.accept(new Batch(valid,batch.retry,batch.depth));
        }
        void request(Batch batch,Consumer<Reply> done);
        void cancel();
        void reduced(int attemptedChars);
    }
    private final List<Part> all;
    private final Map<Long,Summary> accepted=new HashMap<>();
    private final ArrayDeque<Batch> queue=new ArrayDeque<>();
    private final Backend backend;
    private final BiConsumer<Integer,Integer> progress;
    private final Consumer<Result> done;
    private final int parallel;
    private int active;
    private boolean started,finished,pumping,stopped,limited;
    DigestParts(List<Part> parts,int budget,boolean local,Backend backend,BiConsumer<Integer,Integer> progress,Consumer<Result> done){
        all=new ArrayList<>(parts);
        parallel=local?1:3;
        this.backend=backend;
        this.progress=progress;
        this.done=done;
        queue.addAll(batches(parts,budget,0,0));
    }
    synchronized void start(){
        if(started||finished)return;
        started=true;
        report();
        pump();
    }
    synchronized void stop(){
        if(finished)return;
        stopped=true;
        backend.cancel();
        finish();
    }
    private void report(){
        progress.accept(accepted.size(),all.size());
    }
    private synchronized void pump(){
        if(pumping||finished)return;
        pumping=true;
        try{
            while(!finished&&active<parallel&&!queue.isEmpty()){
                if(!backend.live()){
                    stop();
                    break;
                }
                Batch queued=queue.removeFirst();
                active++;
                backend.prepare(queued,batch->{
                    synchronized(DigestParts.this) {
                        if(finished)return;
                        if(!backend.live()) { stop();return; }
                        if(batch.parts.isEmpty()) { active--;pump();return; }
                        boolean[] returned={false};
                        Consumer<Reply> callback=reply->{
                            synchronized(DigestParts.this){
                                if(returned[0]||finished)return;
                                returned[0]=true;
                                complete(batch,reply);
                            }
                        };
                        try { backend.request(batch,callback); }
                        catch(RuntimeException failure) { callback.accept(Reply.failed()); }
                        // Preparation may have yielded while the other slots were still empty.
                        pump();
                    }
                });
                if (!finished && active<parallel && !queue.isEmpty() && backend.defer(this::pump)) return;
            }
            if(!finished&&active==0&&queue.isEmpty())finish();
        }
        finally{
            pumping=false;
        }
    }
    private void complete(Batch batch,Reply reply){
        active--;
        if(!backend.live()){
            stop();
            return;
        }
        if(reply!=null&&reply.changed){
            // Local privacy changes did not produce a model response and do not spend its retry.
            queue.addFirst(batch);
            pump();
            return;
        }
        if(reply!=null&&reply.limited){
            limited=true;
            stop();
            return;
        }
        if(reply!=null&&reply.tooLong){
            backend.reduced(batch.payload().toString().length());
            if(batch.depth<3)divide(batch);
            report();
            pump();
            return;
        }
        Map<Integer,Summary> rows=reply!=null&&reply.parsed!=null?reply.parsed:parse(reply==null?null:reply.text,batch,batch.retry>0);
        List<Part> bad=new ArrayList<>();
        for(int i=0;i<batch.parts.size();i++){
            Part part=batch.parts.get(i);
            Summary summary=rows.get(i+1);
            if(summary!=null&&backend.visible(part))accepted.put(part.key,summary);
            else if(batch.retry==0)bad.add(part);
        }
        if(!bad.isEmpty())queue.addFirst(new Batch(bad,1,batch.depth));
        report();
        pump();
    }
    private void divide(Batch batch){
        if(batch.parts.size()>1){
            int half=batch.parts.size()/2;
            queue.addFirst(new Batch(batch.parts.subList(half,batch.parts.size()),batch.retry,batch.depth+1));
            queue.addFirst(new Batch(batch.parts.subList(0,half),batch.retry,batch.depth+1));
            return;
        }
        Part source=batch.parts.get(0);
        List<Part> children=new ArrayList<>();
        if(source.messages.size()>1){
            int half=source.messages.size()/2;
            JsonArray a=new JsonArray(),b=new JsonArray();
            for(int i=0;i<source.messages.size();i++)(i<half?a:b).add(source.messages.get(i));
            children.add(new Part(source.chat,source.topic,source.channel,a));
            children.add(new Part(source.chat,source.topic,source.channel,b));
        }
        else if(source.messages.size()==1){
            JsonObject message=source.messages.get(0).getAsJsonObject();
            String text=string(message,"text");
            if(text.length()>1){
                int half=text.offsetByCodePoints(0,text.codePointCount(0,text.length())/2);
                for(String value:List.of(text.substring(0,half),text.substring(half))){
                    JsonObject copy=message.deepCopy();
                    copy.addProperty("text",value);
                    JsonArray messages=new JsonArray();
                    messages.add(copy);
                    children.add(new Part(source.chat,source.topic,source.channel,messages));
                }
            }
        }
        if(children.isEmpty())return;
        int index=0;
        while(index<all.size()&&all.get(index).key!=source.key)index++;
        if(index<all.size()){
            all.remove(index);
            all.addAll(index,children);
        }
        for(int i=children.size()-1;i>=0;i--)queue.addFirst(new Batch(List.of(children.get(i)),batch.retry,batch.depth+1));
    }
    private void finish(){
        if(finished)return;
        finished=true;
        List<Summary> good=new ArrayList<>();
        List<Part> bad=new ArrayList<>();
        boolean live=backend.live();
        for(Part part:all){
            Summary value=accepted.get(part.key);
            if(value!=null&&live&&backend.visible(value.part))good.add(value);
            else bad.add(part);
        }
        done.accept(new Result(good,bad,stopped,limited));
    }
    static List<Part> split(List<JsonObject> rows,int budget){
        if(budget<100)throw new IllegalArgumentException();
        List<Part> parts=new ArrayList<>();
        for(JsonObject row:rows){
            String chat=string(row,"chat"),topic=string(row,"topic");
            boolean channel=row.has("channel");
            JsonArray messages=new JsonArray();
            int length=0;
            int overhead=new Batch(List.of(new Part(chat,topic,channel,messages)),0,0).payload().toString().length();
            for(JsonElement message:messageFragments(row.getAsJsonArray("messages"),budget-overhead-4)){
                int size=message.toString().length()+1;
                if(length+size+overhead>budget&&!messages.isEmpty()){
                    parts.add(new Part(chat,topic,channel,messages));
                    messages=new JsonArray();
                    length=0;
                }
                if(size+overhead>budget)throw new IllegalArgumentException("message exceeds input budget");
                messages.add(message);
                length+=size;
            }
            if(!messages.isEmpty())parts.add(new Part(chat,topic,channel,messages));
        }
        return parts;
    }
    private static List<JsonElement> messageFragments(JsonArray messages,int maximum){
        List<JsonElement> result=new ArrayList<>();
        for(JsonElement message:messages){
            if(message.toString().length()+1<=maximum){
                result.add(message);
                continue;
            }
            JsonObject original=message.getAsJsonObject();
            String text=string(original,"text");
            if(text.isEmpty())throw new IllegalArgumentException("message metadata exceeds input budget");
            int from=0;
            while(from<text.length()){
                int low=from,high=text.length();
                while(low<high){
                    int middle=low+(high-low+1)/2;
                    JsonObject trial=original.deepCopy();
                    trial.addProperty("text",text.substring(from,middle));
                    if(trial.toString().length()+1<=maximum)low=middle;
                    else high=middle-1;
                }
                if(low>from&&low<text.length()&&Character.isHighSurrogate(text.charAt(low-1)))low--;
                if(low<=from)throw new IllegalArgumentException("message metadata exceeds input budget");
                JsonObject fragment=original.deepCopy();
                fragment.addProperty("text",text.substring(from,low));
                result.add(fragment);
                from=low;
            }
        }
        return result;
    }
    static List<Batch> batches(List<Part> parts,int budget,int retry,int depth){
        List<Batch> result=new ArrayList<>();
        List<Part> group=new ArrayList<>();
        int size=12;
        for(Part part:parts){
            int chars=part.json(40).toString().length()+1;
            if(!group.isEmpty()&&(group.size()==40||size+chars>budget)){
                result.add(new Batch(group,retry,depth));
                group=new ArrayList<>();
                size=12;
            }
            group.add(part);
            size+=chars;
        }
        if(!group.isEmpty())result.add(new Batch(group,retry,depth));
        return result;
    }
    static Map<Integer,Summary> parse(String text,Batch batch,boolean second){
        Map<Integer,Summary> result=new LinkedHashMap<>();
        if(text==null)return result;
        JsonObject root;
        try{
            int start=text.indexOf('{'),end=text.lastIndexOf('}');
            if(start<0||end<=start)return result;
            root=JsonParser.parseString(text.substring(start,end+1)).getAsJsonObject();
            if(!root.has("parts")||!root.get("parts").isJsonArray())return result;
        }
        catch(RuntimeException malformed){
            return result;
        }
        for(JsonElement element:root.getAsJsonArray("parts"))try{
            JsonObject row=element.getAsJsonObject();
            JsonPrimitive number=row.getAsJsonPrimitive("part");
            if(number==null||!number.isNumber())continue;
            int n=number.getAsBigDecimal().intValueExact();
            if(n<1||n>batch.parts.size()||result.containsKey(n))continue;
            Part part=batch.parts.get(n-1);
            Set<Integer> refs=part.references();
            String summary=clean(string(row,"summary"),refs,part.chat,12000);
            String waiting=part.channel?"":string(row,"waiting");
            if(!waiting.isEmpty())try{
                waiting=clean(waiting,refs,part.chat,4000);
            }
            catch(RuntimeException invalid){
                waiting="";
            }
            if(!second&&!REFERENCE.matcher(summary+waiting).find())continue;
            JsonElement important=row.get("important");
            boolean high=important!=null&&important.isJsonPrimitive()&&important.getAsJsonPrimitive().isBoolean()&&important.getAsBoolean();
            result.put(n,new Summary(part,summary,waiting,high));
        }
        catch(RuntimeException broken){
        }
        return result;
    }
    static String clean(String text,Set<Integer> references,String chat,int limit){
        if(text==null||text.length()>limit)throw new IllegalArgumentException();
        text=text.replaceAll("!\\[[^\\]]*\\]\\([^)]*\\)","").replaceAll("\\[([^\\]]+)\\]\\([^)]*\\)","[$1]") .replaceAll("</?[^>]+>","").replaceAll("(?m)^#{1,6}\\s*","").replace("**","").replace("__","").replace("```","");
        Matcher matcher=REFERENCE.matcher(text);
        StringBuffer out=new StringBuffer();
        while(matcher.find()){
            List<String> keep=new ArrayList<>();
            for(String item:matcher.group(1).split("[,\\s]+"))try{
                int n=Integer.parseInt(item);
                if(references.contains(n))keep.add("["+n+"]");
            }
            catch(NumberFormatException ignored){
            }
            matcher.appendReplacement(out,Matcher.quoteReplacement(String.join(" ",keep)));
        }
        matcher.appendTail(out);
        matcher=LABEL.matcher(out.toString());
        out=new StringBuffer();
        while(matcher.find())matcher.appendReplacement(out,matcher.group(1).equals(chat)?Matcher.quoteReplacement(matcher.group()):"");
        matcher.appendTail(out);
        text=out.toString().replaceAll("[\\p{Cc}&&[^\\n\\t]]","").replaceAll("[ \\t]+"," ").replaceAll("[ \\t]+\\n","\n").trim();
        if(text.isEmpty())throw new IllegalArgumentException();
        return text;
    }
    static String bullets(String text) { return bullets(text,""); }
    static String bullets(String text,String prefix) {
        List<String> lines=lines(text);
        lines.replaceAll(line->"- "+prefix+line);
        return String.join("\n",lines);
    }
    static List<String> lines(String text) {
        List<String> lines=new ArrayList<>();
        for(String line:text.split("\\R")) {
            line=line.trim().replaceFirst("^(?:[-*•]\\s+|[0-9]+[.)]\\s+)","").trim();
            if(!line.isEmpty())lines.add(line);
        }
        return lines;
    }

    static String topic(String title){
        return title==null?"":title.replaceAll("\\{\\{[^}]*\\}\\}","").replaceAll("[\\[\\]{}()*_`<>#~\\p{Cc}]"," ").replaceAll("\\s+"," ").trim();
    }
    private static String string(JsonObject row,String key){
        JsonElement value=row.get(key);
        return value!=null&&value.isJsonPrimitive()&&value.getAsJsonPrimitive().isString()?value.getAsString():"";
    }
}
