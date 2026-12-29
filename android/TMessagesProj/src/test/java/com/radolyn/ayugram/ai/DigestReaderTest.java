package com.radolyn.ayugram.ai;

import com.google.gson.*;
import java.util.*;
import org.junit.Test;
import org.telegram.messenger.R;
import static org.junit.Assert.*;

public class DigestReaderTest {
    private static JsonObject json(String value) { return JsonParser.parseString(value).getAsJsonObject(); }

    @Test public void newerChatsAndWaitingComeFirstWithoutReadingUnchanged() {
        List<DigestReader.Candidate> rows=new ArrayList<>();
        for (int i=1;i<=100;i++) rows.add(new DigestReader.Candidate(i,100+i,i%2==0));
        rows.add(new DigestReader.Candidate(101,50,true));
        Set<Long> allowed=new HashSet<>(); for(long i=1;i<=101;i++) allowed.add(i);
        DigestReader.Pick pick=DigestReader.pick(rows,100,false,allowed,id->id!=100,40);
        assertEquals(40,pick.chats.size());
        assertEquals(1,pick.unchanged);
        assertEquals(59,pick.omitted);
        assertEquals(98,pick.chats.get(0).id);
        assertTrue(pick.chats.stream().allMatch(c->c.waiting));
        assertFalse(pick.chats.stream().anyMatch(c->c.id==100 || c.id==101));
        assertTrue(DigestReader.pick(rows,300,true,Set.of(),id->true,40).chats.isEmpty());
        assertEquals(101,DigestReader.pick(rows,300,true,Set.of(),id->true,40).unchanged);
    }

    @Test public void futureConsentAndCurrentMembershipAreBothRequired() {
        var rows=List.of(new DigestReader.Candidate(1,20,false),new DigestReader.Candidate(2,30,true));
        assertEquals(1,DigestReader.pick(rows,10,false,Set.of(1L),id->true,40).chats.size());
        assertEquals(2,DigestReader.pick(rows,10,true,Set.of(1L),id->true,40).chats.size());
        assertTrue(DigestReader.pick(rows,10,true,Set.of(1L),id->false,40).chats.isEmpty());
    }

    @Test public void batchesPackSeveralChatsAndSplitLargeChatBySerializedSize() {
        JsonObject first=json("{chat:'c1',title:'One',messages:[{number:1,text:'hello'},{number:2,text:'world'}]}");
        JsonObject second=json("{chat:'c2',title:'Two',messages:[{number:3,text:'small'}]}");
        List<DigestParts.Batch> packed=DigestParts.batches(DigestParts.split(List.of(first,second),500),500,0,0);
        assertEquals(1,packed.size());assertEquals(2,packed.get(0).parts.size());
        JsonArray many=new JsonArray();for(int i=0;i<200;i++) many.add(json("{number:"+(i+1)+",text:'"+"a".repeat(80)+"'}"));
        first.add("messages",many);
        packed=DigestParts.batches(DigestParts.split(List.of(first),1200),1200,0,0);
        assertTrue(packed.size()>1);
        int count=0;
        for(DigestParts.Batch batch:packed) {
            assertTrue(batch.payload().toString().length()<=1200);
            for(DigestParts.Part part:batch.parts) count+=part.messages.size();
        }
        assertEquals(200,count);
        first.add("messages",json("{x:[{number:1,text:'"+"x".repeat(2000)+"'}]}").getAsJsonArray("x"));
        var pieces=DigestParts.split(List.of(first),1200);
        assertTrue(pieces.size()>1);
        assertTrue(pieces.stream().allMatch(part->part.references().equals(Set.of(1))));
    }

    @Test public void weakFormattingAndExtraCitationsAreCleanedPerChat() {
        Set<Integer> refs=Set.of(1,2);
        assertEquals("Ready [1]",DigestParts.clean("**Ready** [1] [99]",refs,"c1",4000));
        assertEquals("Ready [1]",DigestParts.clean("Ready [1, 99]",refs,"c1",4000));
        assertEquals("Plan [1]",DigestParts.clean("### Plan [1](https://unknown.invalid)",refs,"c1",4000));
        assertEquals("no source",DigestParts.clean("no source",refs,"c1",4000));
        assertEquals("Ready",DigestParts.clean("Ready [3] {{c3}}",refs,"c1",4000));
        assertThrows(IllegalArgumentException.class,()->DigestParts.clean("x".repeat(4001),refs,"c1",4000));
        assertThrows(IllegalArgumentException.class,()->DigestParts.clean("[99] {{c3}}",refs,"c1",4000));
    }

    @Test public void oneBadPartAndUnknownFieldsDoNotDiscardTheOtherChat() {
        List<DigestParts.Part> parts=DigestParts.split(List.of(json("{chat:'c1',messages:[{number:1,text:'a'}]}"),json("{chat:'c2',messages:[{number:2,text:'b'}]}")),4000);
        DigestParts.Batch batch=new DigestParts.Batch(parts,0,0);
        String reply="Before {parts:[{part:1,summary:'Plan [1] [99]',waiting:'Reply [1]',important:true,extra:'ignored'},"+
            "{part:2,summary:'',waiting:'',important:false},{part:3,summary:'wrong [1]'}],extra:2} after";
        Map<Integer,DigestParts.Summary> rows=DigestParts.parse(reply,batch,false);
        assertEquals(1,rows.size());
        assertEquals("Plan [1]",rows.get(1).summary);
        assertEquals(1,DigestParts.parse("{parts:[{part:2,summary:'Done [2]'}]}",batch,false).size());
        assertTrue(DigestParts.parse("unstructured",batch,false).isEmpty());
        assertTrue(DigestParts.parse("{parts:[{part:1,summary:'short answer'}]}",batch,false).isEmpty());
        assertEquals("short answer",DigestParts.parse("{parts:[{part:1,summary:'short answer'}]}",batch,true).get(1).summary);
    }

    @Test public void aClosedChatIsRemovedFromTheActualRequestAndFinalResult() {
        JsonObject closed=json("{chat:'c1',messages:[{number:1,text:'secret'}]}");
        JsonObject allowed=json("{chat:'c2',messages:[{number:2,text:'allowed'}]}");
        List<DigestParts.Part> parts=DigestParts.split(List.of(closed,allowed),4000);
        List<DigestParts.Batch> sent=new ArrayList<>();
        DigestParts.Backend backend=new DigestParts.Backend() {
            public boolean live(){return true;}
            public DigestParts.Part prune(DigestParts.Part part){return part.chat.equals("c2")?part:null;}
            public void cancel(){}
            public void reduced(int value){}
            public void request(DigestParts.Batch batch,java.util.function.Consumer<DigestParts.Reply> callback){sent.add(batch);callback.accept(DigestParts.Reply.ok("{parts:[{part:1,summary:'fine [2]'}]}"));}
        };
        List<DigestParts.Result> result=new ArrayList<>();
        new DigestParts(parts,4000,false,backend,(a,b)->{},result::add).start();
        assertEquals(1,sent.size());assertFalse(sent.get(0).payload().toString().contains("secret"));
        assertEquals(1,result.get(0).summaries.size());assertEquals(1,result.get(0).omitted.size());
        assertTrue(closed.toString().contains("secret"));
    }

    @Test public void firstSendReceiptIsOneShotAndAnExceptionStopsSending() {
        DigestReader.SendReceipt receipt=new DigestReader.SendReceipt();
        int[] calls={0};
        assertThrows(IllegalStateException.class,()->receipt.before(()->{calls[0]++;throw new IllegalStateException();}));
        assertFalse(receipt.sent);
        receipt.before(()->calls[0]++);
        receipt.before(()->calls[0]++);
        assertEquals(2,calls[0]);
        assertTrue(receipt.sent);
    }

    private static DigestParts.Summary summary(String chat,boolean channel,String text,String waiting,boolean important) {
        return new DigestParts.Summary(new DigestParts.Part(chat,"",channel,new JsonArray()),text,waiting,important);
    }
    private static LinkedHashMap<String,List<DigestParts.Summary>> groups(DigestParts.Summary... rows) {
        LinkedHashMap<String,List<DigestParts.Summary>> result=new LinkedHashMap<>();
        for(DigestParts.Summary row:rows)result.computeIfAbsent(row.part.chat,key->new ArrayList<>()).add(row);
        return result;
    }
    private static String title(int id) { return "### "+id+"\n\n"; }
    private static String render(LinkedHashMap<String,List<DigestParts.Summary>> groups,boolean answers) { return DigestReader.render(groups,answers,Integer::toString); }

    @Test public void channelsHaveTheirOwnBlockBetweenImportantChatsAndTheRest() {
        List<DigestParts.Summary> rows=new ArrayList<>();
        for(int i=1;i<=16;i++)rows.add(summary("c"+i,false,"Talk ["+i+"]",i==2?"Answer [2]":"",i==2));
        rows.add(summary("c17",true,"Small [17]","",false));
        rows.add(summary("c18",true,"Big [18]\n• Second [19]","",true));
        String text=render(groups(rows.toArray(new DigestParts.Summary[0])),true);
        String waiting=title(R.string.HqAiDigestWaiting)+"- {{c2}} · Answer [2]\n\n",important="### {{c2}}\n\n- Talk [2]\n\n";
        String channels=title(R.string.HqAiChannels)+"- {{c18}} · Big [18]  \n  Second [19]\n- {{c17}} · Small [17]\n\n";
        assertTrue(text,text.startsWith(waiting+important+channels+title(R.string.HqAiMissedRest)+"- {{c1}} · Talk [1]\n- {{c3}}"));
        assertEquals("every channel is told once",text.indexOf("{{c17}}"),text.lastIndexOf("{{c17}}"));
        assertEquals(text.indexOf("{{c18}}"),text.lastIndexOf("{{c18}}"));
        // Channels do not make few chats short: all of them keep their own headings.
        text=render(groups(summary("c1",false,"Talk [1]","",false),summary("c2",true,"News [2]","",false)),true);
        assertEquals("### {{c1}}\n\n- Talk [1]\n\n"+title(R.string.HqAiChannels)+"- {{c2}} · News [2]\n\n",text);
        assertEquals(title(R.string.HqAiChannels)+"- {{c2}} · News [2]\n\n",render(groups(summary("c2",true,"News [2]","",false)),true));
    }

    @Test public void withoutChannelsTheTextIsAsBefore() {
        assertEquals("### {{c2}}\n\n- B [2]\n\n### {{c1}}\n\n- A [1]\n- C [3]\n\n",
            render(groups(summary("c1",false,"A [1]\nC [3]","",false),summary("c2",false,"B [2]","",true)),true));
        // The news digest marks no channels: a heading for each of them, as it was.
        assertEquals("### {{c1}}\n\n- A [1]\n\n",render(groups(summary("c1",false,"A [1]","",false)),false));
    }

    @Test public void aChannelTakesThreeLinesAndOneWhenThereAreMany() {
        String long4="A [1]\nB [2]\nC [3]\nD [4]";
        assertTrue(render(groups(summary("c1",true,long4,"",false)),true).contains("- {{c1}} · A [1]  \n  B [2]  \n  C [3]\n"));
        // A busy channel comes in several parts: the important one first, then the newest, a line from each.
        String text=render(groups(summary("c1",true,"Old [1]\nOlder [2]","",false),summary("c1",true,"Main [3]\nMore [4]","",true),summary("c1",true,"New [5]","",false)),true);
        assertTrue(text,text.contains("- {{c1}} · Main [3]  \n  New [5]  \n  Old [1]\n"));
        for(int count:new int[]{30,31}) {
            List<DigestParts.Summary> rows=new ArrayList<>();
            for(int i=1;i<=count;i++)rows.add(summary("c"+i,true,long4,"",i==count));
            text=render(groups(rows.toArray(new DigestParts.Summary[0])),true);
            assertTrue(text.startsWith(title(R.string.HqAiChannels)+"- {{c"+count+"}} · A [1]  \n  B [2]  \n  C [3]\n- {{c1}} · A [1]"));
            assertEquals(count==30?90:33,text.lines().filter(line->line.contains("[")).count());
            assertFalse(text.contains("D [4]"));
        }
    }
}
