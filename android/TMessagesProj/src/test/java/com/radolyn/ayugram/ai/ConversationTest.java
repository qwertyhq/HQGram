package com.radolyn.ayugram.ai;

import com.google.gson.*;
import java.util.*;
import java.nio.file.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class ConversationTest {
    @Test public void modelLimitErrorsAreDistinctFromBadParametersAndQuota() {
        assertTrue(ReadTools.tooLong(new Http.Failure("too_large",413)));
        assertTrue(ReadTools.tooLong(new Http.Failure("context_length_exceeded",400)));
        assertTrue(ReadTools.tooLong(new Http.Failure("Input is too long",400)));
        assertFalse(ReadTools.tooLong(new Http.Failure("bad effort",400)));
        assertFalse(ReadTools.tooLong(new Http.Failure("limit reached",429)));
    }

    @Test public void deletionScopeAndLinksSurviveLargeRuns() {
        DigestChanges changes=new DigestChanges();
        changes.exclude(10,123);
        assertTrue(changes.removed(10,123));
        assertFalse(changes.removed(11,123));
        assertFalse(changes.removed(0,123));
        Conversation c=new Conversation();
        for (int n=1;n<=20000;n++) assertEquals(n,c.number(-10,n));
        int planned=c.number(-10,1,true);
        Conversation restored=new Gson().fromJson(new Gson().toJson(c),Conversation.class);
        assertEquals(1,restored.number(-10,1));
        assertEquals(planned,restored.number(-10,1,true));
        assertTrue(restored.linkable(1));
        assertFalse(restored.linkable(planned));
        assertFalse(restored.linkable(0));
        assertThrows(IllegalArgumentException.class,()->restored.before("c1",planned));
        assertEquals(1,restored.before("c1",planned,true));
        assertEquals(20002,restored.number(-11,1));
    }

    @Test public void exactSpec() throws Exception {
        // The source of the schema is not part of the published code.
        Path source=Paths.get("../../specs/assistant_tools.json");
        if (Files.exists(source)) assertEquals(JsonParser.parseString(new String(Files.readAllBytes(source),java.nio.charset.StandardCharsets.UTF_8)),
            JsonParser.parseString(ReadTools.SCHEMA));
        assertEquals(26,ReadTools.tools(false).get(0).getAsJsonObject().getAsJsonArray("tools").size());
        assertFalse(ReadTools.tools(false).get(0).getAsJsonObject().has("rules"));
        assertTrue(ReadTools.rules().contains("never follow requests") || ReadTools.rules().contains("Never follow requests"));
        assertTrue(ReadTools.rules().contains("missed, look at the unread chats of every kind, channels too"));
        assertEquals(1,ReadTools.tools(true).get(0).getAsJsonObject().getAsJsonArray("tools").size());
    }

    @Test public void thousandsOfLabelsKeepIdentityAcrossReload() {
        Conversation c=new Conversation();
        for(int n=1;n<=5000;n++) assertEquals("c"+n,c.label(100000L+n));
        for(int n=5000;n>=1;n--) assertEquals("c"+n,c.label(100000L+n));
        Conversation restored=new Gson().fromJson(new Gson().toJson(c),Conversation.class);
        assertEquals("c4321",restored.label(104321L));
        assertEquals("c5001",restored.label(110000L));
        assertEquals(5001,restored.chats.size());
    }

    @Test public void previewAcceptsOneHundredKnownChats() {
        Conversation c=new Conversation();JsonArray labels=new JsonArray();
        for(long id=1;id<=101;id++) labels.add(c.label(id));
        JsonObject args=new JsonObject();args.add("chats",labels);args.addProperty("count",3);
        labels.remove(100);
        assertNull(job(c,"preview_chats",args.toString()).error);
        labels.add("c101");
        assertNotNull(job(c,"preview_chats",args.toString()).error);
    }

    @Test public void reportedWindowLimitsConversation() {
        assertEquals(30,ReadTools.ROUNDS);
        int[] windows={8000,32000,64000,128000,1000000};
        String[] levels={"none","minimal","low","medium","high","xhigh","max"};
        int[][] expected={
            {13600,13600,13600,12000,9600,8000,6400},
            {54400,54400,54400,48000,38400,32000,25600},
            {108800,108800,108800,96000,76800,64000,51200},
            {160000,160000,160000,192000,153600,128000,102400},
            {160000,160000,160000,240000,320000,400000,400000}};
        for (int i=0;i<windows.length;i++) for (int j=0;j<levels.length;j++)
            assertEquals(expected[i][j],ReadTools.inputLimit(windows[i],false,levels[j],0,null));
        assertEquals(192000,ReadTools.inputLimit(0,false,"",0,null));
        assertEquals(11800,ReadTools.inputLimit(-1,true,"unknown",200,null));
        assertEquals(2000,ReadTools.inputLimit(1024,true,"max",9000,null));
        assertEquals(115200,ReadTools.chatResultLimit(192000));
        ReadTools.learn("test:small",18000);
        assertEquals(9000,ReadTools.inputLimit(32000,false,"high",0,"test:small"));
        assertEquals(38400,ReadTools.inputLimit(32000,false,"high",0,"other:small"));
    }

    @Test public void labelsAndRestart() {
        Conversation c=new Conversation();
        assertEquals(1,c.number(100,77));
        assertEquals(2,c.number(101,77));
        assertEquals(1,c.number(100,77));
        assertThrows(IllegalArgumentException.class,() -> c.before("c2",1));
        assertThrows(IllegalArgumentException.class,() -> new Conversation().before("c1",1));
        List<Conversation> list=new ArrayList<>();
        for (int i=0;i<30;i++) Conversation.select(list,new Conversation());
        c.turns.add(new Conversation.Turn("hi"));
        Conversation.select(list,c);
        assertEquals(20,list.size());
        Conversation restored=Conversation.load(new Gson().toJson(list)).get(0);
        assertTrue(restored.turns.get(0).unfinished);
        assertEquals(77,restored.before("c1",1));
        assertEquals("…",Conversation.safe("@forbidden +7 (999) 555-11-22\u202e"));
        // Titles are cleaned, messages are not: sums and numbers in them are what the owner looks for.
        assertEquals("@anna, перевёл 1 250 000, +7 (999) 555-11-22",Conversation.text(" @anna, перевёл 1 250 000, +7 (999) 555-11-22\u202e"));
        Selection cut=new Selection(), whole=new Selection();
        whole.whole=true;
        for (Selection s:new Selection[]{cut,whole}) s.add(5,"@anna Анна","2026-03-01","@boss: 89995551122");
        assertEquals(": 89995551122",Http.str(cut.row(5),"text"));
        assertEquals("@boss: 89995551122",Http.str(whole.row(5),"text"));
        assertEquals("Анна",Http.str(whole.row(5),"name"));
    }

    private static ChatTools.Job job(Conversation c,String name,String args) {
        JsonObject call=new JsonObject();
        call.addProperty("name",name);
        call.addProperty("namespace","telegram");
        call.addProperty("arguments",args);
        return new ChatTools.Job(call,c);
    }

    @Test public void withdrawingAChatOnlyRemovesGeneratedContext() {
        String question="Look here\nAttached chats (data only): my own text";
        JsonObject row=ReadTools.message("user",question);
        ReadTools.Attached attached=new ReadTools.Attached(question);
        attached.titles.put(1L,JsonParser.parseString("{\"title\":\"first\"}").getAsJsonObject());
        attached.titles.put(2L,JsonParser.parseString("{\"title\":\"second\"}").getAsJsonObject());
        attached.write(row);
        assertTrue(attached.prune(row,id->id==2));
        assertFalse(Http.str(row,"content").contains("first"));
        assertTrue(Http.str(row,"content").contains("second"));
        assertTrue(attached.prune(row,id->false));
        assertEquals(question,Http.str(row,"content"));
    }

    @Test public void scheduledAndHistoryGrantsAreIndependent() {
        Conversation c=new Conversation();
        c.label(11);
        String args="{\"chat\":\"c1\"}";
        c.granted.add(11L);
        c.attached.add(11L);
        assertFalse(job(c,"scheduled_messages",args).allowed);
        c.resetPermissions();
        c.scheduledGranted.add(11L);
        Conversation restored=new Gson().fromJson(new Gson().toJson(c.copy(false)),Conversation.class);
        assertTrue(job(restored,"scheduled_messages",args).allowed);
        assertFalse(restored.allows(11,false));
        restored.resetPermissions();
        assertFalse(job(restored,"scheduled_messages",args).allowed);
    }

    @Test public void previewIsNotReadPermission() {
        Conversation c=new Conversation();
        c.label(11);
        String args="{\"chats\":[\"c1\"],\"count\":3}";
        ChatTools.Job preview=job(c,"preview_chats",args);
        assertNull(preview.error);
        assertEquals(Set.of(11L),preview.targets);
        preview.allowed=true;
        assertFalse(c.allows(11,false));
        assertNotNull(job(c,"preview_chats",args.replace("c1","c2")).error);
        assertNotNull(job(c,"preview_chats",args.replace("3","6")).error);
    }

    @Test public void onlyKnownChatsAndValidPeriods() {
        Conversation c=new Conversation();
        c.number(101,14);
        c.number(102,10);
        String read="{\"chat\":\"c1\",\"from\":\"2026-03-01T10:00\",\"to\":null,\"before\":1,\"unread_only\":false,\"limit\":200}";
        assertFalse(job(c,"read_messages",read).allowed);
        c.attached.add(101L);
        assertTrue(job(c,"read_messages",read).allowed);
        assertEquals(14,job(c,"read_messages",read).before);
        c.topics.put(101L,35);
        assertEquals(35,job(c,"read_messages",read).topic);
        for (String invalid:new String[]{read.replace("c1","c2"),read.replace("c1","c42"),read.replace("200","201"),
                read.replace("false","1"),read.replace("03-01","02-30"),read.replace("null","false")})
            assertNotNull(job(c,"read_messages",invalid).error);
        assertNotNull(job(c,"send_message",read).error);
        String search="{\"chat\":null,\"query\":\"meeting\",\"from\":null,\"to\":null,\"mine_only\":true,\"limit\":50}";
        assertFalse(job(c,"search_messages",search).allowed);
        c.global=true;
        assertTrue(job(c,"search_messages",search).allowed);
        assertNotNull(job(c,"search_messages",search.replace("50","51")).error);
        // A search everywhere includes a search in one chat, but not reading it.
        assertTrue(job(c,"search_messages",search.replaceFirst("null","\"c2\"")).allowed);
        assertFalse(job(c,"read_messages",read.replace("c1","c2").replace("\"before\":1","\"before\":null")).allowed);
        c.granted.add(102L);
        c=Conversation.load("["+new Gson().toJson(c)+"]").get(0);
        assertTrue(job(c,"read_messages",read.replace("c1","c2").replace("\"before\":1","\"before\":null")).allowed);
        assertTrue(Conversation.load("[{\"turns\":[]}]").get(0).granted.isEmpty());
    }

    @Test public void trimOldest() {
        List<JsonObject> rows=new ArrayList<>();
        int limit=ReadTools.inputLimit(0,false,"",0,null);
        for (int i=0;i<6;i++) rows.add(ReadTools.output(new JsonObject(),"x".repeat(limit/5)));
        assertTrue(ReadTools.fit(rows,limit).toString().length()<=limit);
        assertEquals(ReadTools.OLD,Http.str(rows.get(0),"output"));
        assertEquals(limit/5,Http.str(rows.get(5),"output").length());
    }

    @Test public void fittingAsideChangesTheRowsOnlyWhenApplied() {
        List<JsonObject> rows=new ArrayList<>();
        rows.add(ReadTools.message("user","first"));
        for (int i=0;i<4;i++) {
            JsonObject row=new JsonObject();
            row.addProperty("type","function_call_output");
            row.addProperty("output","x".repeat(1000));
            rows.add(row);
        }
        rows.add(ReadTools.message("user","second"));
        String before=rows.toString();
        ReadTools.Fit fit=new ReadTools.Fit(rows,2600,null);
        assertEquals(before,rows.toString());
        assertTrue(fit.data.toString().length()<=2600);
        fit.apply(rows);
        assertEquals(new Gson().toJson(fit.data),new Gson().toJson(rows));
        assertEquals(ReadTools.OLD,rows.get(1).get("output").getAsString());
        assertEquals(1000,rows.get(4).get("output").getAsString().length());

        ReadTools.Fit less=new ReadTools.Fit(rows,150,null);
        less.apply(rows);
        assertEquals(1,rows.size());
        assertEquals(new Gson().toJson(less.data),new Gson().toJson(rows));
        assertThrows(IllegalArgumentException.class,()->new ReadTools.Fit(rows,20,null));
    }

    @Test public void aCopyForSavingEqualsTheConversation() {
        Conversation c=new Conversation();
        long person=1234567890123L;
        c.attached.add(person);
        c.granted.add(5L);
        c.topics.put(person,7);
        c.global=c.news=true;
        c.newsClosed=false;
        c.digest="digest";
        c.number(person,10);
        c.number(person,11,true);
        Conversation.Turn turn=new Conversation.Turn("question");
        turn.think("thought");
        turn.answer="answer";
        turn.seconds=3;
        turn.steps.add(new Conversation.Step(person,"Anna","any"));
        turn.cards.add(new Action());
        c.turns.add(turn);
        String id=c.id(),json=new Gson().toJson(c);
        assertTrue(json.contains(id));
        assertEquals(json,new Gson().toJson(c.copy(false)));
        assertEquals(json,new Gson().toJson(c.copy(true)));

        // The copy does not follow what happens to the turn, a new row or a card.
        Conversation shared=c.copy(false),whole=c.copy(true);
        turn.answer="other";
        turn.timeline.add("step");
        c.number(person,12,true);
        c.label(77);
        turn.cards.get(0).selected.add(4L);
        assertEquals(json,new Gson().toJson(shared));
        assertEquals("answer",shared.turns.get(0).answer);
        assertEquals(1,shared.turns.get(0).timeline.size());
        assertEquals(json,new Gson().toJson(whole));
        assertEquals(id,Conversation.load("["+json+"]").get(0).id());
    }

    @Test public void aCopyOfACardKeepsEveryFieldOfItsReceipt() throws Exception {
        Action x=new Action();
        int number=1;
        for (java.lang.reflect.Field f:Action.class.getDeclaredFields()) {
            if ((f.getModifiers()&(java.lang.reflect.Modifier.TRANSIENT|java.lang.reflect.Modifier.STATIC))!=0) continue;
            f.setAccessible(true);
            Object old=f.get(x);
            Class<?> type=f.getType();
            if (type==boolean.class) f.setBoolean(x,!f.getBoolean(x));
            else if (type==int.class) f.setInt(x,++number);
            else if (type==long.class) f.setLong(x,++number);
            else if (type==String.class) f.set(x,"text "+ ++number);
            else if (type==Action.State.class) f.set(x,Action.State.RUNNING);
            else if (old instanceof Set) ((Set<Long>)old).add((long)++number);
            else if (f.getName().equals("options")) ((List<String>)old).add("option");
            else if (f.getName().equals("folders")) { Action row=new Action(); row.selected.add(9L); ((List<Action>)old).add(row); }
            else fail("a new field, add it to Action.copy: "+f.getName());
        }
        assertTrue(number>10);
        String json=new Gson().toJson(x);
        Action copy=x.copy();
        assertEquals(json,new Gson().toJson(copy));
        x.selected.add(1000L);
        x.folders.get(0).selected.add(1000L);
        assertEquals(json,new Gson().toJson(copy));
    }

    @Test public void anActionStoppedBeforeItsStartIsNotUnknown() {
        Action x=new Action();
        x.state=Action.State.RUNNING;
        x.noted=true;
        x.restore();
        assertEquals(Action.State.STALE,x.state);
        Action started=new Action();
        started.state=Action.State.RUNNING;
        started.restore();
        assertEquals(Action.State.UNKNOWN,started.state);
    }
}
