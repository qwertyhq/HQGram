package com.radolyn.ayugram.ai;

import com.google.gson.*;
import java.util.*;
import java.util.function.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class DigestPartsTest {
    private static JsonObject row(String chat,String topic,int from,int count) {
        JsonObject row=new JsonObject();row.addProperty("chat",chat);row.addProperty("topic",topic);
        JsonArray messages=new JsonArray();
        for(int n=from;n<from+count;n++) { JsonObject m=new JsonObject();m.addProperty("number",n);m.addProperty("text","message "+n);messages.add(m); }
        row.add("messages",messages);return row;
    }
    private static String answer(DigestParts.Batch batch) {
        JsonArray summaries=new JsonArray();int number=0;
        for(DigestParts.Part part:batch.parts) {
            JsonObject row=new JsonObject();row.addProperty("part",++number);
            row.addProperty("summary","News ["+part.references().iterator().next()+"]");row.addProperty("waiting","");row.addProperty("important",number%2==0);summaries.add(row);
        }
        JsonObject out=new JsonObject();out.add("parts",summaries);return out.toString();
    }
    static class Fake implements DigestParts.Backend {
        boolean live=true;int calls,active,maximum,cancelled,reduced;Set<String> blocked=new HashSet<>();
        Set<Integer> removed=new HashSet<>();
        List<DigestParts.Batch> sent=new ArrayList<>();List<Consumer<DigestParts.Reply>> pending=new ArrayList<>();
        public boolean live(){return live;}
        public DigestParts.Part prune(DigestParts.Part part){
            if(blocked.contains(part.chat))return null;
            JsonArray kept=new JsonArray();for(JsonElement message:part.messages)if(!removed.contains(message.getAsJsonObject().get("number").getAsInt()))kept.add(message);
            return kept.isEmpty()?null:part.withMessages(kept);
        }
        public void request(DigestParts.Batch batch,Consumer<DigestParts.Reply> callback){calls++;active++;maximum=Math.max(maximum,active);sent.add(batch);pending.add(callback);}
        public void cancel(){cancelled++;}
        public void reduced(int attempted){reduced=attempted;}
        void reply(int at,DigestParts.Reply reply){active--;Consumer<DigestParts.Reply> done=pending.set(at,null);done.accept(reply);}
        void success(int at){reply(at,DigestParts.Reply.ok(answer(sent.get(at))));}
    }
    @Test public void summaryLinesRemainSeparateListItems() {
        assertEquals("- First [1]\n- Second [2]\n- Third [3]",DigestParts.bullets("First [1]\n• Second [2]\n- Third [3]"));
        assertEquals("- Group · First [1]\n- Group · Second [2]",DigestParts.bullets("First [1]\nSecond [2]","Group · "));
        assertEquals("",DigestParts.bullets(" \n "));
    }

    @Test public void preparationSlicesBigPartsAndPreservesOneNumberSpace() {
        ArrayDeque<Runnable> posted=new ArrayDeque<>();
        List<DigestParts.Part> parts=DigestParts.split(List.of(row("c1","Topic",1,1000),row("c2","",1001,20)),100000);
        List<DigestParts.Batch> result=new ArrayList<>();int[] maximum={0};
        DigestParts.Preparation prepare=new DigestParts.Preparation(new DigestParts.Batch(parts,1,2),part->{
            maximum[0]=Math.max(maximum[0],part.messages.size());
            JsonArray kept=new JsonArray();for(JsonElement m:part.messages)if(m.getAsJsonObject().get("number").getAsInt()!=500)kept.add(m);
            return kept.isEmpty()?null:part.withMessages(kept);
        },posted::add,result::add);
        prepare.run();assertTrue(result.isEmpty());
        while(!posted.isEmpty())posted.remove().run();
        assertTrue(maximum[0]<=64);assertEquals(2,result.get(0).parts.size());
        assertEquals(999,result.get(0).parts.get(0).messages.size());
        assertEquals(parts.get(0).key,result.get(0).parts.get(0).key);
        assertEquals(1,result.get(0).retry);assertEquals(2,result.get(0).depth);
    }

    @Test public void stopWhilePreparingCannotSendAndDeferredBatchesKeepThreeSlots() {
        ArrayDeque<Runnable> posted=new ArrayDeque<>();
        Fake fake=new Fake() {
            @Override public void prepare(DigestParts.Batch batch,Consumer<DigestParts.Batch> ready) {
                new DigestParts.Preparation(batch,this::prune,posted::add,ready).run();
            }
        };
        List<JsonObject> rows=new ArrayList<>();for(int n=1;n<=100;n++)rows.add(row("c"+n,"",n,1));
        List<DigestParts.Result> results=new ArrayList<>();
        DigestParts run=new DigestParts(DigestParts.split(rows,100000),100000,false,fake,(a,b)->{},results::add);
        run.start();assertEquals(0,fake.calls);assertEquals(3,posted.size());
        run.stop();while(!posted.isEmpty())posted.remove().run();
        assertEquals(0,fake.calls);assertEquals(1,results.size());assertTrue(results.get(0).stopped);
    }

    @Test public void asyncPreparationKeepsRequestsBoundedAndRetainsAllReplies() {
        ArrayDeque<Runnable> posted=new ArrayDeque<>();
        Fake fake=new Fake() {
            @Override public void prepare(DigestParts.Batch batch,Consumer<DigestParts.Batch> ready) {
                new DigestParts.Preparation(batch,this::prune,posted::add,ready).run();
            }
        };
        List<JsonObject> rows=new ArrayList<>();for(int n=1;n<=100;n++)rows.add(row("c"+n,"",n,1));
        List<DigestParts.Result> results=new ArrayList<>();
        new DigestParts(DigestParts.split(rows,100000),100000,false,fake,(a,b)->{},results::add).start();
        while(!posted.isEmpty())posted.remove().run();
        assertEquals(3,fake.calls);assertEquals(3,fake.maximum);
        fake.success(0);fake.success(1);fake.success(2);
        assertEquals(100,results.get(0).summaries.size());assertTrue(results.get(0).complete);
    }

    @Test public void uiYieldsBetweenStartsAndStopSuppressesQueuedWork() {
        ArrayDeque<Runnable> posted=new ArrayDeque<>();
        Fake fake=new Fake() {
            @Override public boolean defer(Runnable resume) { posted.add(resume); return true; }
        };
        List<JsonObject> rows=new ArrayList<>();
        for(int n=1;n<=90;n++)rows.add(row("c"+n,"",n,1));
        List<DigestParts.Result> results=new ArrayList<>();
        DigestParts run=new DigestParts(DigestParts.split(rows,100000),100000,false,fake,(a,b)->{},results::add);
        run.start();
        assertEquals(1,fake.calls);
        posted.remove().run();
        assertEquals(2,fake.calls);
        run.stop();
        posted.remove().run();
        assertEquals(2,fake.calls);
        assertEquals(1,results.size());
    }

    @Test public void fitsManyTopicsOfOneGroupInSingleRequestAndNumbersEachBatchFromOne(){
        List<JsonObject> rows=new ArrayList<>();for(int n=0;n<12;n++)rows.add(row("c1","Topic "+n,n*10+1,10));
        List<DigestParts.Part> parts=DigestParts.split(rows,100000);assertEquals(12,parts.size());
        Fake fake=new Fake();List<DigestParts.Result> end=new ArrayList<>();new DigestParts(parts,100000,false,fake,(a,b)->{},end::add).start();
        assertEquals(1,fake.calls);assertEquals(12,fake.sent.get(0).payload().getAsJsonArray("parts").size());
        assertEquals(1,fake.sent.get(0).payload().getAsJsonArray("parts").get(0).getAsJsonObject().get("part").getAsInt());
        fake.success(0);assertEquals(12,end.get(0).summaries.size());assertTrue(end.get(0).complete);
    }
    @Test public void oneBadPartRetriesOnlyThatPartAndKeepsOthers(){
        Fake f=new Fake();List<DigestParts.Result> end=new ArrayList<>();
        new DigestParts(DigestParts.split(List.of(row("c1","",1,1),row("c2","",2,1)),4000),4000,false,f,(a,b)->{},end::add).start();
        f.reply(0,DigestParts.Reply.ok("before ```json\n{\"parts\":[{\"part\":1,\"summary\":\"Good [1] [99] {{c9}}\",\"waiting\":\"\",\"important\":true},{\"part\":2,\"summary\":\"\"}]}\n``` after"));
        assertEquals(2,f.calls);assertEquals(1,f.sent.get(1).parts.size());assertEquals("c2",f.sent.get(1).parts.get(0).chat);
        f.reply(1,DigestParts.Reply.ok("{\"parts\":[{\"part\":1,\"summary\":\"No citations this time\"}]}"));
        assertEquals(2,end.get(0).summaries.size());assertEquals("Good [1]",end.get(0).summaries.get(0).summary);assertTrue(end.get(0).complete);
    }
    @Test public void citationsExpandAndUnknownNumbersAndLabelsDisappear(){
        assertEquals("Ready [1] [2]",DigestParts.clean("**Ready** [1, 2, 99] {{c9}}",Set.of(1,2),"c1",4000));
        assertEquals("Topic title",DigestParts.topic("[Topic] **title** {{c9}}"));
    }
    @Test public void missingCitationsRetryOnceAndGarbageFailsIndependently(){
        Fake f=new Fake();List<DigestParts.Result>end=new ArrayList<>();new DigestParts(DigestParts.split(List.of(row("c1","",1,1)),4000),4000,false,f,(a,b)->{},end::add).start();
        f.reply(0,DigestParts.Reply.ok("{\"parts\":[{\"part\":1,\"summary\":\"uncited\"}]}"));assertEquals(2,f.calls);
        f.reply(1,DigestParts.Reply.failed());assertEquals(1,end.get(0).omitted.size());assertFalse(end.get(0).complete);
    }
    @Test public void tooLongSplitsBatchThenMessageAndRemembersAttemptedBudget(){
        Fake f=new Fake();List<DigestParts.Result>end=new ArrayList<>();List<JsonObject>rows=new ArrayList<>();for(int n=0;n<8;n++)rows.add(row("c"+(n+1),"",n+1,1));
        new DigestParts(DigestParts.split(rows,4000),4000,true,f,(a,b)->{},end::add).start();
        f.reply(0,DigestParts.Reply.tooLong());assertEquals(4,f.sent.get(1).parts.size());assertTrue(f.reduced>0);
        for(int at=1;at<f.calls;at++)if(f.pending.get(at)!=null)f.success(at);
        assertTrue(end.get(0).complete);assertEquals(8,end.get(0).summaries.size());assertEquals(1,f.maximum);
    }
    @Test public void stopLimitAndClosedChatPreserveCompletedParts(){
        for(boolean limited:List.of(false,true)) {
            Fake f=new Fake();List<DigestParts.Result>end=new ArrayList<>();List<JsonObject>rows=new ArrayList<>();for(int n=0;n<85;n++)rows.add(row("c"+(n+1),"",n+1,1));
            DigestParts work=new DigestParts(DigestParts.split(rows,100000),100000,false,f,(a,b)->{},end::add);work.start();assertEquals(3,f.maximum);
            f.success(0);f.blocked.add("c1");
            if(limited)f.reply(1,DigestParts.Reply.limited());else work.stop();
            assertEquals(39,end.get(0).summaries.size());assertFalse(end.get(0).complete);assertEquals(limited,end.get(0).limited);assertEquals(1,f.cancelled);
        }
    }
    @Test public void fakeAccountWithTwentyThousandMessagesVisitsEveryTopicWithoutSendingForbidden(){
        List<JsonObject> rows=new ArrayList<>();int message=0;
        for(int chat=1;chat<=120;chat++)for(int topic=0;topic<(chat<=10?12:1);topic++) {
            int count=chat==120?20000-message:chat<=10?80:95;
            rows.add(row("c"+chat,chat<=10?"Topic "+topic:"",message+1,count));message+=count;
        }
        assertEquals(20000,message);List<DigestParts.Part>parts=DigestParts.split(rows,18000);Set<String>topics=new HashSet<>();Set<Integer>numbers=new HashSet<>();
        Fake f=new Fake();List<DigestParts.Result>end=new ArrayList<>();new DigestParts(parts,18000,false,f,(a,b)->{},end::add).start();
        for(int at=0;at<f.calls;at++)if(f.pending.get(at)!=null){DigestParts.Batch batch=f.sent.get(at);assertTrue(batch.parts.size()<=40);assertTrue(batch.payload().toString().length()<=18000);for(DigestParts.Part p:batch.parts){numbers.addAll(p.references());if(!p.topic.isEmpty())topics.add(p.chat+"/"+p.topic);}f.success(at);}
        assertEquals(20000,numbers.size());assertEquals(120,topics.size());assertEquals(parts.size(),end.get(0).summaries.size());assertTrue(end.get(0).complete);
    }

    @Test public void oversizedSingleMessageKeepsAllTextAndOriginalReference(){
        JsonObject row=row("c1","",1,1);String text="Большое "+"сообщение\n".repeat(900);
        row.getAsJsonArray("messages").get(0).getAsJsonObject().addProperty("text",text);
        List<DigestParts.Part> parts=DigestParts.split(List.of(row),2000);
        assertTrue(parts.size()>1);StringBuilder restored=new StringBuilder();
        for(DigestParts.Part part:parts){assertEquals(Set.of(1),part.references());restored.append(part.messages.get(0).getAsJsonObject().get("text").getAsString());assertTrue(new DigestParts.Batch(List.of(part),0,0).payload().toString().length()<=2000);}
        assertEquals(text,restored.toString());
    }

    @Test public void deletingOneMessageAndLockingOneChatOnlyPrunesTheUnsentPortion(){
        List<JsonObject> rows=new ArrayList<>();for(int n=1;n<=40;n++)rows.add(row("c"+n,"",n,1));
        JsonObject editedSnapshot=row("c41","",41,2);
        rows.add(editedSnapshot);rows.add(row("c42","",43,1));
        Fake f=new Fake();List<DigestParts.Result> end=new ArrayList<>();
        new DigestParts(DigestParts.split(rows,100000),100000,true,f,(a,b)->{},end::add).start();
        assertEquals(1,f.calls);
        f.removed.add(41);f.blocked.add("c42");
        // Telegram's edited source is separate from the already captured message JSON.
        JsonObject editedSource=editedSnapshot.deepCopy();editedSource.getAsJsonArray("messages").get(1).getAsJsonObject().addProperty("text","edited later");
        f.success(0);
        assertEquals(2,f.calls);DigestParts.Batch remaining=f.sent.get(1);
        assertEquals(1,remaining.parts.size());assertEquals(Set.of(42),remaining.parts.get(0).references());
        assertFalse(remaining.payload().toString().contains("edited later"));
        f.success(1);assertEquals(41,end.get(0).summaries.size());assertEquals(1,end.get(0).omitted.size());assertFalse(end.get(0).complete);
    }

    @Test public void eachForbiddenChatIsExcludedEvenIfItWasSelected(){
        for(String reason:List.of("secret","locked","noforwards","disappearing","paid","deleted archive","other chat","777000")){
            JsonObject blocked=row("c1",reason,1,1);blocked.getAsJsonArray("messages").get(0).getAsJsonObject().addProperty("text","FORBIDDEN "+reason);
            Fake f=new Fake();f.blocked.add("c1");List<DigestParts.Result>end=new ArrayList<>();
            new DigestParts(DigestParts.split(List.of(blocked,row("c2","",2,1)),4000),4000,false,f,(a,b)->{},end::add).start();
            assertFalse(f.sent.get(0).payload().toString().contains("FORBIDDEN"));f.success(0);
            assertEquals(1,end.get(0).summaries.size());assertEquals(1,end.get(0).omitted.size());
        }
    }

    @Test public void repeatedPrivacyChangesDoNotSpendTheMalformedReplyRetry(){
        Fake f=new Fake();List<DigestParts.Result> end=new ArrayList<>();
        new DigestParts(DigestParts.split(List.of(row("c1","",1,4)),4000),4000,true,f,(a,b)->{},end::add).start();
        f.removed.add(1);f.reply(0,DigestParts.Reply.changed());
        f.removed.add(2);f.reply(1,DigestParts.Reply.changed());
        assertEquals(Set.of(3,4),f.sent.get(2).parts.get(0).references());
        f.reply(2,DigestParts.Reply.failed());assertEquals(4,f.calls);f.success(3);
        assertEquals(1,end.get(0).summaries.size());assertTrue(end.get(0).complete);
    }

    private static JsonObject posts(String chat,int from,int count) { JsonObject row=row(chat,"",from,count);row.addProperty("channel",true);return row; }

    @Test public void channelStaysAChannelInEveryPieceAndIsNeverWaited() {
        List<DigestParts.Part> parts=DigestParts.split(List.of(posts("c1",1,60),row("c2","",61,2)),600);
        assertTrue(parts.size()>3);
        for(DigestParts.Part part:parts) {
            assertEquals(part.chat.equals("c1"),part.channel);
            assertEquals(part.channel,part.json(1).has("channel"));
            assertEquals(part.channel,part.withMessages(part.messages).channel);
        }
        for(DigestParts.Batch batch:DigestParts.batches(parts,600,0,0))assertTrue(batch.payload().toString().length()<=600);
        DigestParts.Batch batch=new DigestParts.Batch(DigestParts.split(List.of(posts("c1",1,1),row("c2","",2,1)),4000),0,0);
        Map<Integer,DigestParts.Summary> rows=DigestParts.parse("{parts:[{part:1,summary:'Rate cut [1]',waiting:'Subscribe [1]',important:true},{part:2,summary:'Plan [2]',waiting:'Answer [2]'}]}",batch,false);
        assertEquals("",rows.get(1).waiting);assertTrue(rows.get(1).important);assertEquals("Answer [2]",rows.get(2).waiting);
        assertTrue("a source only in waiting is no source for a channel",DigestParts.parse("{parts:[{part:1,summary:'Rate cut',waiting:'Subscribe [1]'}]}",batch,false).isEmpty());
        // A request that is too long is divided twice: by parts and then by messages.
        Fake fake=new Fake();List<DigestParts.Result> result=new ArrayList<>();
        new DigestParts(DigestParts.split(List.of(posts("c1",1,4)),4000),4000,true,fake,(a,b)->{},result::add).start();
        fake.reply(0,DigestParts.Reply.tooLong());
        for(int i=1;i<fake.sent.size();i++) { assertTrue(fake.sent.get(i).parts.stream().allMatch(part->part.channel));fake.success(i); }
        assertEquals(2,result.get(0).summaries.size());
    }
}
