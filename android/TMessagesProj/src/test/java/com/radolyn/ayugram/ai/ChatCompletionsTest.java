package com.radolyn.ayugram.ai;

import com.google.gson.*;
import java.io.*;
import java.util.*;
import org.junit.Test;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class ChatCompletionsTest {
    private static JsonObject json(String value) { return JsonParser.parseString(value).getAsJsonObject(); }
    private static String event(JsonObject delta,String finish) {
        JsonObject choice=new JsonObject(); choice.addProperty("index",0); choice.add("delta",delta);
        if(finish!=null) choice.addProperty("finish_reason",finish);
        JsonArray choices=new JsonArray(); choices.add(choice);
        JsonObject chunk=new JsonObject(); chunk.add("choices",choices);
        return "data: "+chunk+"\r\n\r\n";
    }
    private static String delta(String text) { JsonObject delta=new JsonObject();delta.addProperty("content",text);return event(delta,null); }
    private static String end() { return event(new JsonObject(),"stop")+"data: [DONE]\n\n"; }
    private static ChatCompletions.Result stream(String value) throws Exception {
        return ChatCompletions.stream(new ByteArrayInputStream(value.getBytes(UTF_8)),s->{},s->{},new Http());
    }

    @Test public void instructionsToolsImagesAndResults() throws Exception {
        JsonObject input=json("{\"model\":\"model\",\"instructions\":\"rules\",\"stream\":true,\"store\":false,\"reasoning\":{\"summary\":\"auto\",\"effort\":\"high\"},\"tools\":[{\"type\":\"namespace\",\"name\":\"telegram\",\"tools\":[{\"type\":\"function\",\"name\":\"read_messages\",\"description\":\"Read\",\"parameters\":{\"type\":\"object\"},\"strict\":true}]}],\"input\":[{\"role\":\"user\",\"content\":[{\"type\":\"input_text\",\"text\":\"look\"},{\"type\":\"input_image\",\"image_url\":\"data:image/jpeg;base64,abc\"}]},{\"type\":\"function_call\",\"name\":\"read_messages\",\"namespace\":\"telegram\",\"call_id\":\"a\",\"arguments\":\"{}\"},{\"type\":\"function_call_output\",\"call_id\":\"a\",\"output\":\"data\"}]}");
        JsonObject copy=input.deepCopy();
        JsonObject output=ChatCompletions.request(input,false,false);
        assertEquals(copy,input);
        assertFalse(output.has("input"));assertFalse(output.has("store"));
        assertEquals("high",Http.str(output,"reasoning_effort"));
        assertEquals("read_messages",Http.str(output.getAsJsonArray("tools").get(0).getAsJsonObject().getAsJsonObject("function"),"name"));
        JsonArray messages=output.getAsJsonArray("messages");
        assertEquals("system",Http.str(messages.get(0).getAsJsonObject(),"role"));
        assertEquals("image_url",Http.str(messages.get(1).getAsJsonObject().getAsJsonArray("content").get(1).getAsJsonObject(),"type"));
        assertEquals("a",Http.str(messages.get(2).getAsJsonObject().getAsJsonArray("tool_calls").get(0).getAsJsonObject(),"id"));
        assertEquals("tool",Http.str(messages.get(3).getAsJsonObject(),"role"));
    }

    @Test public void reasoningReplayedOnlyWhenRequested() throws Exception {
        JsonObject input=json("{\"input\":[{\"role\":\"user\",\"content\":\"ask\"},{\"type\":\"reasoning\",\"reasoning_content\":\"private words\"},{\"type\":\"function_call\",\"name\":\"find_chats\",\"call_id\":\"a\",\"arguments\":\"{}\"},{\"type\":\"function_call\",\"name\":\"read_messages\",\"call_id\":\"b\",\"arguments\":\"{}\"},{\"type\":\"function_call_output\",\"call_id\":\"a\",\"output\":\"first\"},{\"type\":\"function_call_output\",\"call_id\":\"b\",\"output\":\"second\"}]}");
        JsonArray messages=ChatCompletions.request(input,true,false).getAsJsonArray("messages");
        assertEquals(4,messages.size());
        assertEquals("private words",Http.str(messages.get(1).getAsJsonObject(),"reasoning_content"));
        assertEquals(2,messages.get(1).getAsJsonObject().getAsJsonArray("tool_calls").size());
        assertFalse(ChatCompletions.request(input,false,false).toString().contains("private words"));
    }

    @Test public void oldAssistantGetsEmptyReasoningWhenProviderRequiresField() throws Exception {
        JsonObject source=json("{\"input\":[{\"role\":\"assistant\",\"content\":\"earlier reply\"},{\"role\":\"user\",\"content\":\"continue\"}]}");
        JsonObject old=ChatCompletions.request(source,true,false).getAsJsonArray("messages").get(0).getAsJsonObject();
        assertTrue(old.has("reasoning_content"));
        assertEquals("",Http.str(old,"reasoning_content"));
        assertFalse(source.toString().contains("reasoning_content"));
    }

    @Test public void filesRequireCapabilityAndTextUsesOrdinaryContent() throws Exception {
        JsonObject input=json("{\"input\":[{\"role\":\"user\",\"content\":[{\"type\":\"input_file\",\"filename\":\"work.pdf\",\"file_data\":\"data:application/pdf;base64,abc\"}]}]}");
        assertEquals("file_unsupported",assertThrows(Http.Failure.class,()->ChatCompletions.request(input,false,false)).code);
        JsonObject file=ChatCompletions.request(input,false,true).getAsJsonArray("messages").get(0).getAsJsonObject().getAsJsonArray("content").get(0).getAsJsonObject();
        assertEquals("file",Http.str(file,"type"));
        assertEquals("work.pdf",Http.str(file.getAsJsonObject("file"),"filename"));
    }

    @Test public void utf8CommentsCrLfAndCumulativeSnapshot() throws Exception {
        byte[] bytes=("\ufeff: keepalive\r\n\r\n"+delta("Прив")+delta("ет 👋")+end()).getBytes(UTF_8);
        InputStream broken=new FilterInputStream(new ByteArrayInputStream(bytes)) {
            public int read(byte[] b,int off,int len) throws IOException { return super.read(b,off,Math.min(1,len)); }
        };
        List<String> snapshots=new ArrayList<>();
        ChatCompletions.Result result=ChatCompletions.stream(broken,snapshots::add,s->{},new Http());
        assertEquals("Привет 👋",result.text);
        assertEquals(List.of("Прив","Привет 👋"),snapshots);
        assertTrue(result.calls.isEmpty());
    }

    @Test public void twoInterleavedCallsAssembleByIndex() throws Exception {
        String first=event(json("{\"tool_calls\":[{\"index\":1,\"id\":\"call_b\",\"type\":\"function\",\"function\":{\"name\":\"read_messages\",\"arguments\":\"{\\\"chat\\\":\"}},{\"index\":0,\"id\":\"call_a\",\"type\":\"function\",\"function\":{\"name\":\"find_chats\",\"arguments\":\"{\"}}]}"),null);
        String second=event(json("{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"}\"}},{\"index\":1,\"function\":{\"arguments\":\"\\\"c1\\\"}\"}}]}"),"tool_calls");
        ChatCompletions.Result result=stream(first+second+"data: [DONE]\n\n");
        assertEquals(2,result.calls.size());
        assertEquals("call_a",Http.str(result.calls.get(0),"call_id"));
        assertEquals("telegram",Http.str(result.calls.get(1),"namespace"));
        assertEquals("{\"chat\":\"c1\"}",Http.str(result.calls.get(1),"arguments"));
        assertEquals(result.calls,result.replay);
    }

    @Test public void reasoningFromDeepseekAndOpenrouter() throws Exception {
        List<String> summaries=new ArrayList<>();
        String raw=event(json("{\"reasoning_content\":\"First \"}"),null)+event(json("{\"reasoning\":\"then\"}"),null)+delta("answer")+end();
        ChatCompletions.Result result=ChatCompletions.stream(new ByteArrayInputStream(raw.getBytes(UTF_8)),s->{},summaries::add,new Http());
        assertEquals(List.of("First ","First then"),summaries);
        assertEquals("First then",result.reasoning);
        assertEquals("reasoning",Http.str(result.replay.get(0),"type"));
        assertEquals("First then",Http.str(result.replay.get(0),"reasoning_content"));
    }

    @Test public void openRouterUsageTail() throws Exception {
        String tail=event(json("{role:'assistant',content:'',reasoning:''}"),"stop");
        String raw=delta("OK")+event(new JsonObject(),"stop")+"data: {\"usage\":{},\"error\":null}\n\n"+tail;
        assertEquals("OK",stream(raw+"data: [DONE]\n\n").text);
        assertThrows(Http.Failure.class,()->stream(raw+delta("late")));
    }

    @Test public void geminiWithoutIndicesAndSignatureReplay() throws Exception {
        String raw=event(json("{tool_calls:[{id:'one',function:{name:'find_chats',arguments:'{'},"+
            "extra_content:{google:{thought_signature:'private'},extension:2}}]}"),null)
            +event(json("{tool_calls:[{id:'one',function:{name:'find_chats',arguments:'}'}},{function:{name:'open_chat',arguments:'{}'}}]}"),"stop");
        ChatCompletions.Result result=stream(raw);
        assertEquals(2,result.calls.size());
        assertEquals("find_chats",Http.str(result.calls.get(0),"name"));
        assertEquals("{}",Http.str(result.calls.get(0),"arguments"));
        assertFalse(Http.str(result.calls.get(1),"call_id").isEmpty());
        JsonObject source=json("{input:[]}");
        for(JsonObject call:result.calls) source.getAsJsonArray("input").add(call);
        assertFalse(ChatCompletions.request(source,false,false).toString().contains("extra_content"));
        JsonArray calls=ChatCompletions.request(source,false,false,true).getAsJsonArray("messages").get(0).getAsJsonObject().getAsJsonArray("tool_calls");
        assertEquals(json("{google:{thought_signature:'private'},extension:2}"),calls.get(0).getAsJsonObject().get("extra_content"));
        assertTrue(calls.get(1).toString().contains("skip_thought_signature_validator"));
    }

    @Test public void requiresFinish() throws Exception {
        assertEquals("stream_interrupted",assertThrows(Http.Failure.class,()->stream(delta("partial"))).code);
        assertEquals("partial",stream(delta("partial")+event(new JsonObject(),"stop")).text);
        assertEquals("stream_interrupted",assertThrows(Http.Failure.class,()->stream(delta("partial")+"data: [DONE]\n\n")).code);
        assertEquals("response_incomplete",assertThrows(Http.Failure.class,()->stream(event(new JsonObject(),"length")+"data: [DONE]\n\n")).code);
        assertEquals("response_refused",assertThrows(Http.Failure.class,()->stream(event(new JsonObject(),"content_filter")+"data: [DONE]\n\n")).code);
    }

    @Test public void midstreamErrorsDoNotExposeMessages() throws Exception {
        Http.Failure error=assertThrows(Http.Failure.class,()->stream(delta("partial")+"data: {\"error\":{\"code\":\"rate_limit_exceeded\",\"message\":\"secret text\"}}\n\n"));
        assertEquals("rate_limit_exceeded",error.code);assertFalse(error.toString().contains("secret text"));
        Http.Failure echo=assertThrows(Http.Failure.class,()->stream("data: {\"error\":{\"code\":\"secret012345\"}}\n\n"));
        assertEquals("unknown",Http.detail(echo));
    }

    private static final class Slow extends Http {
        long now;
        @Override long nanos() { return now; }
        InputStream chunks(String... parts) {
            return new InputStream() {
                int index;
                @Override public int read() { throw new AssertionError(); }
                @Override public int read(byte[] b,int off,int len) {
                    if (index==parts.length) return -1;
                    now+=java.util.concurrent.TimeUnit.MINUTES.toNanos(2);
                    byte[] data=parts[index++].getBytes(UTF_8);
                    System.arraycopy(data,0,b,off,data.length);
                    return data.length;
                }
            };
        }
    }

    @Test public void onlyDataKeepsEitherStreamAlive() throws Exception {
        Slow http=new Slow();
        String ping=": keep-alive\n\n",other="data: {}\n\n",done="data: {\"type\":\"response.completed\"}\n\n";
        assertEquals("stream_interrupted",assertThrows(Http.Failure.class,
            ()->http.stream(http.chunks(ping,ping,ping,done),s->{})).code);
        assertEquals("stream_interrupted",assertThrows(Http.Failure.class,
            ()->ChatCompletions.stream(http.chunks(ping,ping,ping,end()),s->{},s->{},http)).code);
        String thought="data: {\"type\":\"response.reasoning_summary_text.delta\",\"delta\":\"x\"}\n\n";
        http.stream(http.chunks(thought,thought,other,other,done),s->{});
        String reasoning=event(json("{\"reasoning_content\":\"x\"}"),null);
        assertEquals("ok",ChatCompletions.stream(http.chunks(reasoning,reasoning,other,other,delta("ok")+end()),s->{},s->{},http).text);
    }

    @Test public void malformedOrDuplicateToolsFailBeforeExecution() throws Exception {
        String bad=event(json("{\"tool_calls\":[{\"index\":0,\"id\":\"a\",\"function\":{\"name\":\"find_chats\",\"arguments\":\"{\"}}]}"),"tool_calls");
        assertEquals("{",Http.str(stream(bad+"data: [DONE]\n\n").calls.get(0),"arguments"));
        // Bad arguments are returned to the model by ChatSession, without executing anything.
        String duplicate=event(json("{\"tool_calls\":[{\"index\":0,\"id\":\"a\",\"function\":{\"name\":\"find_chats\",\"arguments\":\"{}\"}},{\"index\":1,\"id\":\"a\",\"function\":{\"name\":\"read_messages\",\"arguments\":\"{}\"}}]}"),"tool_calls");
        assertEquals("invalid_stream",assertThrows(Http.Failure.class,()->stream(duplicate+"data: [DONE]\n\n")).code);
        assertEquals("invalid_stream",assertThrows(Http.Failure.class,()->stream("data: {broken}\n\n")).code);
    }

    @Test public void cancellationAndTextLimit() throws Exception {
        Http cancelled=new Http();cancelled.cancel();
        assertEquals("cancelled",assertThrows(Http.Failure.class,()->ChatCompletions.stream(new ByteArrayInputStream(end().getBytes(UTF_8)),s->{},s->{},cancelled)).code);
        assertEquals("response_too_large",assertThrows(Http.Failure.class,()->stream(delta("a".repeat(Http.LIMIT+1))+end())).code);
    }
}
