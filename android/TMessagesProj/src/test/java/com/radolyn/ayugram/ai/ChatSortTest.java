package com.radolyn.ayugram.ai;

import com.google.gson.*;
import java.util.*;
import java.util.function.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class ChatSortTest {
    static List<ChatSort.Row> rows(int size) {
        List<ChatSort.Row> rows=new ArrayList<>();
        for(int i=1;i<=size;i++)rows.add(new ChatSort.Row("c"+i,"Title "+i,"channel",new JsonObject()));
        return rows;
    }
    static class Fake implements ChatSort.Backend {
        boolean live=true;int calls,cancelled,maxActive,active;
        Set<String> blocked=new HashSet<>();
        List<ChatSort.Batch> batches=new ArrayList<>();
        List<Consumer<ChatSort.Reply>> pending=new ArrayList<>();
        public boolean live(){return live;}
        public boolean allowed(ChatSort.Row row){return !blocked.contains(row.label);}
        public void classify(ChatSort.Batch batch,Consumer<ChatSort.Reply> done){calls++;active++;maxActive=Math.max(maxActive,active);batches.add(batch);pending.add(done);}
        public void cancel(){cancelled++;}
        void reply(int at,ChatSort.Reply reply){active--;Consumer<ChatSort.Reply> done=pending.set(at,null);done.accept(reply);}
    }
    @Test public void chunksAndBoundsConcurrency(){
        Fake f=new Fake();List<ChatSort.Result> end=new ArrayList<>();
        ChatSort sort=new ChatSort(rows(301),"News",false,8000,true,f,(a,b)->{},end::add);sort.start();
        assertEquals(3,f.calls);assertEquals(100,f.batches.get(0).rows.size());
        f.reply(0,ChatSort.Reply.ok("{\"yes\":[1],\"unsure\":[]}"));assertEquals(4,f.calls);assertEquals(1,f.batches.get(3).rows.size());
        f.reply(1,ChatSort.Reply.ok("{\"yes\":[],\"unsure\":[]}"));f.reply(2,ChatSort.Reply.ok("{\"yes\":[],\"unsure\":[]}"));f.reply(3,ChatSort.Reply.ok("{\"yes\":[],\"unsure\":[]}"));
        assertEquals(301,end.get(0).looked);assertEquals(1,end.get(0).matched);assertTrue(end.get(0).complete);assertEquals(3,f.maxActive);
    }
    @Test public void rejectsUnknownDuplicatesAndNonIntegers(){
        Fake f=new Fake();List<ChatSort.Result> end=new ArrayList<>();new ChatSort(rows(3),"news",false,8000,true,f,(a,b)->{},end::add).start();
        f.reply(0,ChatSort.Reply.ok("{\"yes\":[1,1,0,4,1.5,\"2\"],\"unsure\":[1,2,2,99]}"));
        JsonObject result=end.get(0).json(100000);assertEquals(1,result.getAsJsonArray("matches").size());assertEquals("c1",result.getAsJsonArray("matches").get(0).getAsJsonObject().get("chat").getAsString());assertEquals(1,result.getAsJsonArray("unsure").size());
    }
    @Test public void retriesOnlyOnceThenContinues(){
        Fake f=new Fake();List<ChatSort.Result>end=new ArrayList<>();new ChatSort(rows(101),"news",true,60000,true,f,(a,b)->{},end::add).start();
        f.reply(0,ChatSort.Reply.failed());assertEquals(2,f.calls);f.reply(1,ChatSort.Reply.ok("bad"));assertEquals(3,f.calls);f.reply(2,ChatSort.Reply.ok("{\"yes\":[1],\"unsure\":[]}"));assertEquals(1,end.get(0).looked);assertFalse(end.get(0).complete);assertEquals(100,end.get(0).json(100000).get("not_looked").getAsInt());
    }
    @Test public void stopAndLateCallbacksKeepPartialResult(){
        Fake f=new Fake();List<ChatSort.Result>end=new ArrayList<>();ChatSort s=new ChatSort(rows(300),"news",false,8000,true,f,(a,b)->{},end::add);s.start();f.reply(0,ChatSort.Reply.ok("{\"yes\":[1],\"unsure\":[]}"));s.stop();f.reply(1,ChatSort.Reply.ok("{\"yes\":[1],\"unsure\":[]}"));assertEquals(1,end.size());assertEquals(100,end.get(0).looked);assertFalse(end.get(0).complete);assertEquals(1,f.cancelled);
    }
    @Test public void closedDuringRequestAndProviderChange(){
        Fake f=new Fake();List<ChatSort.Result>end=new ArrayList<>();new ChatSort(rows(2),"news",false,8000,true,f,(a,b)->{},end::add).start();f.blocked.add("c1");f.reply(0,ChatSort.Reply.ok("{\"yes\":[1,2],\"unsure\":[]}"));assertEquals(1,end.get(0).looked);assertFalse(end.get(0).complete);
        Fake other=new Fake();new ChatSort(rows(3),"news",false,8000,true,other,(a,b)->{},end::add).start();other.live=false;other.reply(0,ChatSort.Reply.ok("{\"yes\":[1],\"unsure\":[]}"));assertEquals(0,end.get(1).looked);assertFalse(end.get(1).complete);
    }
    @Test public void limitRetainsMatches(){
        Fake f=new Fake();List<ChatSort.Result>end=new ArrayList<>();new ChatSort(rows(300),"news",false,8000,true,f,(a,b)->{},end::add).start();f.reply(0,ChatSort.Reply.ok("{\"yes\":[1],\"unsure\":[]}"));f.reply(1,ChatSort.Reply.limited());assertTrue(end.get(0).limited);assertEquals(1,end.get(0).matched);assertEquals(100,end.get(0).looked);
    }
    @Test public void emptyAndLocalContextAndEffort(){
        Fake f=new Fake();List<ChatSort.Result>end=new ArrayList<>();new ChatSort(rows(0),"news",true,8000,true,f,(a,b)->{},end::add).start();assertTrue(end.get(0).complete);assertEquals(0,f.calls);
        assertEquals("none",ChatSort.lowest(Set.of("max","none","low")));assertEquals("low",ChatSort.lowest(Set.of("medium","low")));assertEquals("",ChatSort.lowest(Set.of()));
    }
    @Test public void retainsLabelsAndStripsRequestDataFromResult(){
        Fake f=new Fake();List<ChatSort.Row> rows=rows(2);rows.get(0).data.addProperty("text","PRIVATE DATA");List<ChatSort.Result>end=new ArrayList<>();new ChatSort(rows,"news",false,8000,true,f,(a,b)->{},end::add).start();assertFalse(f.batches.get(0).input().toString().contains("c1"));f.reply(0,ChatSort.Reply.ok("{\"yes\":[1,2],\"unsure\":[]}"));String result=end.get(0).json(100).toString();assertTrue(result.contains("c1"));assertTrue(result.contains("c2"));assertFalse(result.contains("PRIVATE DATA"));
    }

    @Test public void visitsFiveThousandSynchronouslyWithoutRecursionAndKeepsEveryLabel(){
        List<ChatSort.Result>end=new ArrayList<>();int[] calls={0};
        ChatSort.Backend backend=new ChatSort.Backend(){
            public boolean live(){return true;} public boolean allowed(ChatSort.Row r){return true;}public void cancel(){}
            public void classify(ChatSort.Batch batch,Consumer<ChatSort.Reply> done){
                calls[0]++;JsonArray yes=new JsonArray();for(int i=1;i<=batch.rows.size();i++)yes.add(i);
                JsonObject json=new JsonObject();json.add("yes",yes);json.add("unsure",new JsonArray());done.accept(ChatSort.Reply.ok(json.toString()));
            }
        };
        Runtime runtime=Runtime.getRuntime();long memory=runtime.totalMemory()-runtime.freeMemory(),time=System.nanoTime();
        new ChatSort(rows(5000),"news",false,8000,true,backend,(a,b)->{},end::add).start();
        JsonObject result=end.get(0).json(100000);assertEquals(5000,end.get(0).looked);assertEquals(5000,end.get(0).matched);assertTrue(end.get(0).complete);assertEquals(50,calls[0]);
        assertEquals(5000,result.getAsJsonArray("matches").size());assertEquals("c5000",result.getAsJsonArray("matches").get(4999).getAsJsonObject().get("chat").getAsString());
        System.out.println("ChatSort 5000 rows elapsed_ms="+((System.nanoTime()-time)/1000000)+" heap_delta_bytes="+(runtime.totalMemory()-runtime.freeMemory()-memory));
    }
    @Test public void incompleteListingAndInvalidPayload(){
        Fake f=new Fake();List<ChatSort.Result>end=new ArrayList<>();new ChatSort(rows(1),"news",false,8000,false,f,(a,b)->{},end::add).start();
        f.reply(0,ChatSort.Reply.ok("{yes:[],unsure:[]}"));assertEquals(2,f.calls);f.reply(1,ChatSort.Reply.ok("{\"yes\":[],\"unsure\":[]}"));assertFalse(end.get(0).complete);assertEquals(1,end.get(0).looked);
    }
    @Test public void sourceClosedBeforeDispatchIsNeverSent(){
        Fake f=new Fake();f.blocked.add("c1");List<ChatSort.Result>end=new ArrayList<>();new ChatSort(rows(2),"news",false,8000,true,f,(a,b)->{},end::add).start();assertEquals(1,f.batches.get(0).rows.size());assertEquals("c2",f.batches.get(0).rows.get(0).label);
        f.reply(0,ChatSort.Reply.ok("{\"yes\":[1],\"unsure\":[]}"));assertEquals(1,end.get(0).looked);assertFalse(end.get(0).complete);
    }

    @Test public void acceptsFencedJsonAndExtraFieldsWithoutUnsure(){
        Fake f=new Fake();List<ChatSort.Result> end=new ArrayList<>();
        new ChatSort(rows(101),"news",false,8000,true,f,(a,b)->{},end::add).start();
        f.reply(0,ChatSort.Reply.ok("Here:\n```json\n{\"yes\":[1],\"unsure\":[2]}\n```"));
        f.reply(1,ChatSort.Reply.ok("Result: {\"yes\":[1],\"why\":\"news\"}."));
        assertEquals(2,f.calls);
        assertTrue(end.get(0).complete);
        assertEquals(2,end.get(0).matched);
        assertEquals(1,end.get(0).unsure.size());
    }

    @Test public void garbageOrInvalidArrayDoesNotMarkBatchReviewed(){
        for(String invalid:List.of("not JSON","{bad}","{\"yes\":{},\"unsure\":[]}","{\"yes\":[],\"unsure\":null}","{\"unsure\":[]}")){
            Fake f=new Fake();List<ChatSort.Result> end=new ArrayList<>();
            new ChatSort(rows(1),"news",false,8000,true,f,(a,b)->{},end::add).start();
            f.reply(0,ChatSort.Reply.ok(invalid));
            f.reply(1,ChatSort.Reply.ok(invalid));
            assertEquals(0,end.get(0).looked);
            assertFalse(end.get(0).complete);
        }
    }
    @Test public void fitsShortChatsUpToHundredAndBoundsSmallWindows(){
        Fake f=new Fake();List<ChatSort.Result> end=new ArrayList<>();
        new ChatSort(rows(230),"news",false,128000,true,f,(a,b)->{},end::add).start();
        assertEquals(100,f.batches.get(0).rows.size());
        assertEquals(100,f.batches.get(1).rows.size());
        assertEquals(30,f.batches.get(2).rows.size());
        List<ChatSort.Row> pending=rows(30);for(ChatSort.Row row:pending)row.pendingCharacters=514;
        Fake local=new Fake(),remote=new Fake();
        new ChatSort(pending,"news",true,1024,true,local,(a,b)->{},r->{}).start();
        new ChatSort(pending,"news",false,1024,true,remote,(a,b)->{},r->{}).start();
        assertEquals(1,local.batches.get(0).rows.size());
        assertEquals(10,remote.batches.get(0).rows.size());
    }

    @Test public void fitsRichRowsIncludingPendingMessagesInHalfBudget(){
        Fake f=new Fake();List<ChatSort.Row> source=rows(80);
        for(ChatSort.Row row:source){
            row.data.addProperty("description","x".repeat(200));
            JsonArray folders=new JsonArray();for(int i=0;i<20;i++)folders.add("F".repeat(64));row.data.add("folders",folders);
            JsonArray messages=new JsonArray();for(int i=0;i<3;i++)messages.add("M".repeat(160));row.data.add("messages",messages);
        }
        new ChatSort(source,"news",false,1024,true,f,(a,b)->{},r->{}).start();
        assertEquals(10,f.batches.get(0).rows.size());
        assertTrue(f.batches.get(0).input().toString().length()<=1000);
        Fake plain=new Fake(),withMessages=new Fake();List<ChatSort.Row> pending=rows(100);
        for(ChatSort.Row row:pending)row.pendingCharacters=514;
        new ChatSort(rows(100),"news",true,8000,true,plain,(a,b)->{},r->{}).start();
        new ChatSort(pending,"news",true,8000,true,withMessages,(a,b)->{},r->{}).start();
        assertTrue(withMessages.batches.get(0).rows.size()<plain.batches.get(0).rows.size());
    }

    @Test public void halvesTooLongBatchesBelowMinimumAndKeepsSuccessfulBatches(){
        Fake f=new Fake();List<ChatSort.Result> end=new ArrayList<>();
        new ChatSort(rows(300),"news",false,128000,true,f,(a,b)->{},end::add).start();
        f.reply(0,ChatSort.Reply.ok("{\"yes\":[1],\"unsure\":[]}"));
        f.reply(1,ChatSort.Reply.tooLong());
        assertEquals(50,f.batches.get(3).rows.size());
        f.reply(3,ChatSort.Reply.tooLong());
        assertEquals(50,f.batches.get(4).rows.size());
        f.reply(4,ChatSort.Reply.ok("{\"yes\":[1],\"unsure\":[]}"));
        assertEquals(25,f.batches.get(5).rows.size());
        f.reply(5,ChatSort.Reply.tooLong());
        f.reply(2,ChatSort.Reply.ok("{\"yes\":[],\"unsure\":[]}"));
        for(int i=6;i<f.pending.size();i++)if(f.pending.get(i)!=null)f.reply(i,ChatSort.Reply.ok("{\"yes\":[],\"unsure\":[]}"));
        assertEquals(300,end.get(0).looked);assertEquals(2,end.get(0).matched);assertTrue(end.get(0).complete);
        Fake small=new Fake();List<ChatSort.Result> omitted=new ArrayList<>();
        new ChatSort(rows(10),"news",false,1024,true,small,(a,b)->{},omitted::add).start();
        for(int i=0;i<small.pending.size();i++)if(small.pending.get(i)!=null)small.reply(i,ChatSort.Reply.tooLong());
        assertTrue(small.batches.stream().anyMatch(batch->batch.rows.size()<10));
        assertTrue(small.batches.stream().allMatch(batch->batch.splits<=3));
        assertEquals(0,omitted.get(0).looked);assertFalse(omitted.get(0).complete);
    }

    @Test public void learnedLimitIsScopedToProviderAndModel(){
        String key="sort-budget-"+System.nanoTime();
        ReadTools.learn(key,4000);
        Fake reduced=new Fake(),normal=new Fake();
        new ChatSort(rows(150),"news",false,128000,"none",0,key,true,reduced,(a,b)->{},r->{}).start();
        new ChatSort(rows(150),"news",false,128000,"none",0,key+"-other",true,normal,(a,b)->{},r->{}).start();
        assertTrue(reduced.batches.get(0).input().toString().length()<=1000);
        assertTrue(reduced.batches.get(0).rows.size()<normal.batches.get(0).rows.size());
    }

}
