package com.radolyn.ayugram.translator;

import org.junit.Test;
import org.telegram.tgnet.TLRPC;
import java.io.IOException;
import java.util.*;
import static org.junit.Assert.*;

public class TranslationBatchTest {
    private final List<List<String>> requests=new ArrayList<>();
    private TLRPC.TL_textWithEntities text(String value) {var text=new TLRPC.TL_textWithEntities();text.text=value;return text;}
    private TranslationText message(String... parts) {
        List<TLRPC.TL_textWithEntities> texts=new ArrayList<>();for(String part:parts)texts.add(text(part));return new TranslationText(texts);
    }
    private List<String> upper(List<String> input) {
        requests.add(input);List<String> out=new ArrayList<>();for(String text:input)out.add(text.toUpperCase(Locale.ROOT));return out;
    }
    private String result(TranslationBatch batch,int index) {
        var values=batch.result(index);if(values==null)return null;
        StringBuilder out=new StringBuilder();for(var value:values)out.append(value.text);return out.toString();
    }
    private String[] numbered(String name,int count) {String[] out=new String[count];for(int i=0;i<count;i++)out[i]=name+i;return out;}
    @Test public void manyPartsTakeSeveralRequests() throws Exception {
        TranslationBatch batch=new TranslationBatch(List.of(message(numbered("p",250)),message("end")));
        batch.run(100,5000,i->true,this::upper);
        assertEquals(List.of(100,100,51),requests.stream().map(List::size).toList());
        assertEquals(String.join("",numbered("P",250)),result(batch,0));assertEquals("END",result(batch,1));
    }
    @Test public void charactersLimitEachRequest() throws Exception {
        TranslationBatch batch=new TranslationBatch(List.of(message("word ".repeat(5000).strip()),message("end")));
        batch.run(100,5000,i->true,this::upper);
        for(List<String> request:requests)assertTrue(request.stream().mapToInt(String::length).sum()<=5000);
        assertEquals("WORD ".repeat(5000).strip(),result(batch,0));assertEquals("END",result(batch,1));
    }
    @Test public void oneRefusedMessageDoesNotFailTheOthers() throws Exception {
        List<TranslationText> plans=new ArrayList<>();for(int i=0;i<20;i++)plans.add(i==13?message("fine","bad"):message("m"+i));
        TranslationBatch batch=new TranslationBatch(plans);
        batch.run(100,5000,i->true,input->{if(input.contains("bad")) {requests.add(input);throw new TranslationBatch.Rejected();}return upper(input);});
        for(int i=0;i<20;i++) {assertEquals(i==13,batch.failed(i));assertEquals(i==13?null:"M"+i,result(batch,i));}
        assertTrue(requests.size()<=12);
    }
    @Test public void wrongNumberOfAnswersIsNeverAppliedToOtherMessages() throws Exception {
        TranslationBatch batch=new TranslationBatch(List.of(message("a"),message("b"),message("c")));
        batch.run(100,5000,i->true,input->{List<String> out=upper(input);if(input.size()>1)out.remove(0);return out;});
        assertEquals("A",result(batch,0));assertEquals("B",result(batch,1));assertEquals("C",result(batch,2));
    }
    @Test public void changedMessageDropsOutAlone() throws Exception {
        TranslationBatch batch=new TranslationBatch(List.of(message("a"),message(numbered("p",10)),message("c")));
        batch.run(4,5000,i->i!=1 || requests.isEmpty(),this::upper);
        assertEquals("A",result(batch,0));assertNull(result(batch,1));assertFalse(batch.failed(1));assertEquals("C",result(batch,2));
        for(int i=1;i<requests.size();i++)for(String text:requests.get(i))assertFalse(text.startsWith("p"));
    }
    @Test public void serviceFailureKeepsWhatIsFinished() {
        TranslationBatch batch=new TranslationBatch(List.of(message("a"),message("b")));
        assertThrows(IOException.class,()->batch.run(1,5000,i->true,input->{if(input.contains("b"))throw new IOException();return upper(input);}));
        assertEquals("A",result(batch,0));assertNull(result(batch,1));assertFalse(batch.failed(1));
    }
    @Test public void serviceThatAcceptsNothingIsAskedAFewTimes() throws Exception {
        TranslationBatch batch=new TranslationBatch(Collections.nCopies(20,message(numbered("p",12))));
        batch.run(100,5000,i->true,input->{requests.add(input);throw new TranslationBatch.Rejected();});
        assertEquals(5,requests.size());for(int i=0;i<20;i++)assertTrue(batch.failed(i));
    }
    @Test public void blankAnswerFailsOnlyItsMessage() throws Exception {
        TranslationBatch batch=new TranslationBatch(List.of(message("a"),message("b")));
        batch.run(100,5000,i->true,input->List.of("A"," "));
        assertEquals("A",result(batch,0));assertNull(result(batch,1));assertTrue(batch.failed(1));
    }
    @Test public void messageWithNothingToTranslateIsReady() {
        assertEquals("  ",result(new TranslationBatch(List.of(message("  "))),0));
    }
    @Test public void pausesGrowAndRespectTheServiceWithinReason() {
        assertEquals(30,TranslationBatch.pause(1,0));assertEquals(60,TranslationBatch.pause(2,0));
        assertEquals(300,TranslationBatch.pause(5,0));assertEquals(300,TranslationBatch.pause(1000,0));
        assertEquals(5,TranslationBatch.pause(1,1));assertEquals(45,TranslationBatch.pause(1,45));
        assertEquals(60,TranslationBatch.pause(2,1));assertEquals(900,TranslationBatch.pause(1,86400));
    }
}
