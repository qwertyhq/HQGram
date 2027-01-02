package com.radolyn.ayugram.ai;

import com.google.gson.*;
import java.time.*;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class DigestTest {
    private static final ZoneId UTC=ZoneOffset.UTC;
    private static final String PROVIDER="provider:one";
    private static long at(String time) { return Instant.parse(time).getEpochSecond(); }
    private static final Conversation CHATS=new Conversation();
    static { CHATS.label(-21);CHATS.label(-22);CHATS.label(33); }
    private static Digest parse(String json) {
        return Digest.parse(JsonParser.parseString(json).getAsJsonObject(),label->Action.peer(CHATS,label,7));
    }
    /** Every argument the assistant has to send, with the given ones changed. */
    private static Digest ask(String json) {
        JsonObject args=JsonParser.parseString("{change:'create',source:null,name:null,folder:null,chats:null,time:null,days:null,focus:null}").getAsJsonObject();
        JsonObject changed=JsonParser.parseString(json).getAsJsonObject();
        for (String key:changed.keySet()) args.add(key,changed.get(key));
        return parse(args.toString());
    }
    private Digest sample() {
        Digest d=parse("{change:'create',source:'folder',name:null,chats:null,folder:'Customers',time:'20:00',days:null,focus:null}");
        d.activate(at("2026-03-26T12:00:00Z"),UTC,PROVIDER,Set.of(11L,12L));
        return d;
    }

    @Test public void digestAndFollowupLabelsNeverCollide() {
        Conversation links=new Conversation(),followup=new Conversation();
        links.number(111,1);
        followup.number(222,2);
        assertEquals("{{c2}} [2]",DigestManager.remap("{{c1}} [1]",links,followup));
        assertEquals(2,followup.before("c1",1));
        assertEquals(1,followup.before("c2",2));
    }

    @Test public void retryOnlyBeforeDisclosureAndWithinGrace() {
        Digest d=sample();
        d.started=300;
        assertTrue(d.retry(301));
        assertFalse(d.retry(302));
        d.retried=false;d.disclosed=true;
        assertFalse(d.retry(303));
        d.disclosed=false;
        assertFalse(d.retry(301+Digest.GRACE));
    }

    @Test public void keepOnlyReferencesInSavedIssues() {
        Digest d=sample();
        d.links.number(11,7);d.links.number(12,10);
        Conversation.Turn turn=new Conversation.Turn("daily");
        turn.answer="{{c2}} [2]";
        d.addIssue(turn);
        d.compact();
        assertEquals(1,d.links.messages.size());
        assertEquals("{{c1}} [1]",turn.answer);
        assertEquals(10,d.links.before("c1",1));
        assertEquals(12L,(long)d.links.chats.get("c1"));
        assertTrue(ChatChangePolicy.matches("👨‍💻 Работа","👨💻 Работа"));
    }
    @Test public void strictArgumentsAndDays() {
        Digest d=sample();
        assertEquals(7,d.days.size());assertEquals("",d.focus);assertTrue(d.future);
        assertEquals(Set.of(11L,12L),d.allowed);assertNotNull(UUID.fromString(d.id));
        for (String value:List.of("24:00","9:00","20:60","20:00:00",""))
            assertThrows(IllegalArgumentException.class,()->parse("{change:'create',source:'folder',name:null,chats:null,folder:'X',time:'"+value+"',days:null,focus:null}"));
        for (String value:List.of("[]","['mon','mon']","['Monday']"))
            assertThrows(IllegalArgumentException.class,()->parse("{change:'create',source:'folder',name:null,chats:null,folder:'X',time:'20:00',days:"+value+",focus:null}"));
        assertThrows(IllegalArgumentException.class,()->parse("{change:'create',source:'folder',name:null,chats:null,folder:'X',time:'20:00',days:null,focus:'"+"a".repeat(501)+"'}"));
    }

    @Test public void sixHoursAndNetworkDelay() {
        Digest d=sample();long due=at("2026-03-26T20:00:00Z");
        assertEquals(0,d.due(due-1,UTC,PROVIDER));
        assertEquals(due,d.next(due-1,UTC,PROVIDER));
        assertEquals(due,d.due(due,UTC,PROVIDER));
        assertEquals(due,d.due(due+6*3600,UTC,PROVIDER));
        assertEquals(0,d.due(due+6*3600+1,UTC,PROVIDER));
        assertFalse(d.claim(due+6*3600+1,UTC,PROVIDER));
        assertEquals(at("2026-03-27T20:00:00Z"),d.next(due+6*3600+1,UTC,PROVIDER));
    }

    @Test public void claimedReceiptSurvivesProcessDeathAndRepeatedAlarm() {
        Digest d=sample();long due=at("2026-03-26T20:00:00Z");
        assertTrue(d.claim(due,UTC,PROVIDER));assertFalse(d.claim(due,UTC,PROVIDER));
        assertTrue(d.running);assertEquals(due,d.started);
        Digest restarted=new Gson().fromJson(new Gson().toJson(d),Digest.class);
        restarted.recover();assertFalse(restarted.running);
        assertFalse(restarted.claim(due+1,UTC,PROVIDER));
        assertFalse(restarted.claim(due-60,UTC,PROVIDER));
        assertEquals(0,restarted.lastSuccess);
        assertTrue(restarted.claim(at("2026-03-27T20:00:00Z"),UTC,PROVIDER));
    }

    @Test public void timezoneAndClockChangesDoNotRepeatOneDay() {
        Digest d=sample();long due=at("2026-03-26T20:00:00Z");
        assertTrue(d.claim(due,UTC,PROVIDER));d.complete(due+60,true);
        assertEquals(due+60,d.lastSuccess);
        assertFalse(d.claim(due+3600,ZoneId.of("America/New_York"),PROVIDER));
        assertFalse(d.claim(due+4*3600,ZoneId.of("America/New_York"),PROVIDER));
        assertFalse(d.claim(due-3600,ZoneId.of("Europe/Moscow"),PROVIDER));
        assertEquals(at("2026-03-27T20:00:00Z"),d.next(due+60,UTC,PROVIDER));
    }

    @Test public void daylightSavingOverlapAndGap() {
        ZoneId zone=ZoneId.of("Europe/Berlin");Digest d=sample();d.time="02:30";
        d.activate(at("2026-10-24T12:00:00Z"),zone,PROVIDER,Set.of());
        long first=at("2026-10-25T00:30:00Z");assertTrue(d.claim(first,zone,PROVIDER));d.complete(first+5,true);
        assertFalse(d.claim(at("2026-10-25T01:30:00Z"),zone,PROVIDER));
        Digest gap=sample();gap.time="02:30";gap.activate(at("2026-03-28T12:00:00Z"),zone,PROVIDER,Set.of());
        assertEquals(at("2026-03-29T01:30:00Z"),gap.next(at("2026-03-28T23:00:00Z"),zone,PROVIDER));
    }

    @Test public void consentProviderAndThreeFailures() {
        Digest d=sample();long due=at("2026-03-26T20:00:00Z");
        assertEquals(0,d.due(due,UTC,"provider:two"));
        assertTrue(d.pauseForProvider("provider:two"));assertFalse(d.enabled);
        d.approve("provider:two");assertTrue(d.enabled);
        assertTrue(d.claim(due,UTC,"provider:two"));d.complete(due+1,false);
        for(int i=1;i<=2;i++){assertTrue(d.claim(due+i*86400,UTC,"provider:two"));d.complete(due+i*86400+1,false);}
        assertEquals(3,d.failures);assertFalse(d.enabled);
        assertFalse(d.claim(due+3*86400,UTC,"provider:two"));
    }

    @Test public void folderConsentSurvivesEditsButNotIdReuse() {
        Digest d=sample();
        d.folderId=2;
        assertTrue(d.sameFolder(0)); // Existing records have no generation yet.
        d.folder="Renamed";
        d.allowed.add(13L);
        assertTrue(d.sameFolder(0));
        assertFalse(d.sameFolder(1));
        d.folderGeneration=1;
        Digest saved=new Gson().fromJson(new Gson().toJson(d),Digest.class);
        assertTrue(saved.sameFolder(1));
        assertFalse(saved.sameFolder(2));
        saved.folderId=-1;
        assertFalse(saved.sameFolder(1));
    }

    @Test public void oneRunOnlyKeepsAnAlreadyActiveScheduleForTheSameProvider() {
        for (boolean active:List.of(false,true)) for (boolean same:List.of(false,true)) {
            Digest old=sample(),d=sample();
            old.enabled=active;
            d.change="run_now";
            d.scheduled=false; // The folder menu always asks about one run.
            if (!same) d.activate(old.activated,UTC,"provider:two",old.allowed);
            d.confirmSchedule(old);
            assertTrue(d.scheduled);
            assertFalse(d.manual.isEmpty());
            assertEquals(active && same,d.enabled);
            assertEquals(active && same,d.next(old.activated,UTC,d.provider)>0);
        }
        Digest fresh=sample();
        fresh.change="run_now";
        fresh.confirmSchedule(null);
        assertFalse(fresh.scheduled);
        assertFalse(fresh.enabled);
        assertFalse(fresh.manual.isEmpty());
    }

    @Test public void editingDoesNotResumeOrSchedule() {
        for (boolean scheduled:List.of(false,true)) {
            Digest old=sample(),d=sample();
            d.scheduled=old.scheduled=scheduled;
            old.enabled=false;
            d.change="edit";
            d.confirmSchedule(old);
            assertEquals(scheduled,d.scheduled);
            assertFalse(d.enabled);
            assertEquals(0,d.next(old.activated,UTC,PROVIDER));
            d.change=scheduled?"resume":"create";
            d.scheduled=true;
            d.confirmSchedule(old);
            assertTrue(d.enabled);
        }
    }

    @Test public void manualRunAndStandaloneDoNotEnableAnAlarm() {
        Digest d=sample();long now=at("2026-03-26T13:00:00Z");
        assertTrue(d.claimManual(now,PROVIDER,"tap-one"));assertFalse(d.claimManual(now,PROVIDER,"tap-two"));
        d.complete(now+1,true);assertFalse(d.claimManual(now+2,PROVIDER,"tap-one"));
        assertTrue(d.claimManual(now+2,PROVIDER,"tap-two"));d.complete(now+3,true);
        assertFalse(d.claimManual(now+4,PROVIDER,"tap-one"));
        Digest once=Digest.once("Customers",PROVIDER);
        assertEquals(0,once.next(now,UTC,PROVIDER));assertEquals(0,once.due(now,UTC,PROVIDER));
        assertTrue(once.claimManual(now,PROVIDER,"run"));once.complete(now+1,true);
        assertFalse(once.enabled);assertFalse(once.claimManual(now+1,PROVIDER,"again"));
    }

    @Test public void weekdaysAndCreationAfterTodaysTime() {
        Digest d=sample();d.days=Set.of("mon");
        long thursday=at("2026-03-26T20:00:00Z");
        assertEquals(0,d.due(thursday,UTC,PROVIDER));
        assertEquals(at("2026-03-30T20:00:00Z"),d.next(thursday,UTC,PROVIDER));
        Digest late=sample();late.activate(thursday+60,UTC,PROVIDER,Set.of());
        assertEquals(0,late.due(thursday+60,UTC,PROVIDER));
        assertFalse(late.claim(thursday+60,UTC,PROVIDER));
    }

    @Test public void historyBoundAndFirstWindow() {
        Digest d=sample();long now=at("2026-03-26T20:00:00Z");assertEquals(now-86400,d.since(now));
        for(int i=0;i<35;i++)d.addIssue(new Conversation.Turn("issue "+i));
        assertEquals(30,d.issues.size());assertEquals("issue 5",d.issues.get(0).question);
        assertTrue(d.claim(now,UTC,PROVIDER));d.complete(now+10,true);assertEquals(now+10,d.since(now+60));
    }

    @Test public void threeSources() {
        Digest folder=ask("{source:'folder',folder:'Работа',time:'19:00',days:['mon','tue','wed','thu','fri']}");
        assertTrue(folder.folders());assertEquals("Работа",folder.folder);assertEquals(5,folder.days.size());
        Digest chats=ask("{source:'chats',name:'Заказчики',chats:['c1','c3','c1'],time:'10:00',focus:'сроки'}");
        assertTrue(chats.chosen());assertEquals(Set.of(-21L,33L),chats.allowed);
        assertEquals("Заказчики",chats.name);assertEquals("сроки",chats.focus);
        Digest news=ask("{source:'news',time:'09:00'}");
        assertTrue(news.news());assertEquals("",news.name);assertEquals(7,news.days.size());
        // The place itself is enough to understand the source.
        assertTrue(ask("{folder:'Работа',time:'19:00'}").folders());
        assertTrue(ask("{chats:['c2'],time:'19:00'}").chosen());
        StringBuilder many=new StringBuilder("[");
        Conversation big=new Conversation();
        for (int i=1;i<=51;i++) { big.label(100+i);many.append(i>1?",":"").append("'c").append(i).append("'"); }
        JsonObject args=JsonParser.parseString("{change:'create',source:'chats',name:null,folder:null,chats:"+many+"],time:'10:00',days:null,focus:null}").getAsJsonObject();
        assertThrows(IllegalArgumentException.class,()->Digest.parse(args,label->Action.peer(big,label,7)));
        args.getAsJsonArray("chats").remove(50);
        assertEquals(50,Digest.parse(args,label->Action.peer(big,label,7)).allowed.size());
        for (String bad:List.of("{time:'09:00'}","{source:'news'}","{source:'folder',time:'09:00'}","{source:'chats',time:'09:00'}","{source:'chats',chats:[],time:'09:00'}",
                "{source:'chats',chats:['c9'],time:'09:00'}","{source:'mail',time:'09:00'}","{source:'news',time:'09:00',name:'"+"a".repeat(61)+"'}",
                "{change:'pause'}","{change:'edit',source:'chats',name:'X'}"))
            assertThrows(bad,IllegalArgumentException.class,()->ask(bad));
    }

    @Test public void editKeepsWhatWasNotSaid() {
        Digest edit=ask("{change:'edit',name:'Новости'}");
        assertEquals("",edit.time);assertEquals("",edit.source);assertNull(edit.focus);
        assertEquals("07:30",ask("{change:'edit',name:'Новости',time:'07:30'}").time);
        assertEquals("курсы",ask("{change:'edit',name:'Новости',focus:'курсы'}").focus);
        assertEquals("delete",ask("{change:'delete',name:'Новости'}").change);
    }

    @Test public void savedBeforeSourcesOpensAsAFolderDigest() {
        Digest current=sample();
        current.addIssue(new Conversation.Turn("old issue"));
        JsonObject old=new Gson().toJsonTree(current).getAsJsonObject();
        old.remove("source");old.remove("name");
        Digest opened=new Gson().fromJson(old,Digest.class);
        assertTrue(opened.folders());assertEquals("folder",opened.source);assertEquals("",opened.name);
        assertEquals("Customers",opened.folder);assertEquals(Set.of(11L,12L),opened.allowed);
        assertEquals("20:00",opened.time);assertEquals(1,opened.issues.size());assertTrue(opened.enabled);
        assertEquals(current.next(at("2026-03-26T12:00:00Z"),UTC,PROVIDER),opened.next(at("2026-03-26T12:00:00Z"),UTC,PROVIDER));
        Digest news=new Gson().fromJson(new Gson().toJson(ask("{source:'news',name:'Утро',time:'09:00'}")),Digest.class);
        assertTrue(news.news());assertEquals("Утро",news.name);
    }

    @Test public void meantDigestIsFoundByNameThenByPlace() {
        java.util.function.Function<Digest,String> title=d->!d.name.isEmpty()?d.name:d.news()?"Новости":d.chosen()?"Выбранные чаты":d.folder;
        Digest folder=ask("{folder:'Работа',time:'19:00'}"),chats=ask("{chats:['c1','c2'],name:'Заказчики',time:'10:00'}"),news=ask("{source:'news',time:'09:00'}");
        List<Digest> saved=new ArrayList<>(List.of(folder,chats,news));
        assertSame(chats,Digest.find(saved,ask("{change:'pause',name:'заказчики'}"),title));
        assertSame(folder,Digest.find(saved,ask("{change:'pause',name:'Работа'}"),title));
        assertSame(folder,Digest.find(saved,ask("{change:'run_now',source:'folder',folder:'работа'}"),title));
        assertSame(news,Digest.find(saved,ask("{change:'delete',source:'news'}"),title));
        assertSame(chats,Digest.find(saved,ask("{change:'delete',chats:['c2','c1']}"),title));
        assertNull(Digest.find(saved,ask("{change:'delete',chats:['c1']}"),title));
        assertNull(Digest.find(saved,ask("{change:'pause',name:'Другая'}"),title));
        saved.add(ask("{source:'news',name:'Вечер',time:'21:00'}"));
        assertThrows(IllegalArgumentException.class,()->Digest.find(saved,ask("{change:'delete',source:'news'}"),title));
        assertSame(news,Digest.find(saved,ask("{change:'delete',source:'news',name:'Новости'}"),title));
    }

    @Test public void namesDoNotRepeat() {
        assertEquals("Новости",Digest.free("Новости",List.of("Работа")));
        assertEquals("Новости 3",Digest.free("Новости",List.of("новости","Новости 2")));
        assertTrue(Digest.contains(List.of("Работа"),"работа"));
    }

    @Test public void newsHasNoAnswersToGive() {
        DigestParts.Part part=new DigestParts.Part("c1","",new JsonArray());
        LinkedHashMap<String,List<DigestParts.Summary>> groups=new LinkedHashMap<>();
        groups.put("c1",List.of(new DigestParts.Summary(part,"Ставка сохранена [1]","Подпишитесь [1]",true)));
        assertFalse(DigestReader.render(groups,false).contains("Подпишитесь"));
        assertTrue(DigestReader.render(groups,false).contains("Ставка сохранена [1]"));
    }
}
