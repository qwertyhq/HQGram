package com.radolyn.ayugram.ai;
import com.google.gson.*;
import org.junit.*;
import java.util.*;
import java.net.*;
import java.io.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class ProviderApiTest {
    private ServerSocket server;
    private Http http;
    private final List<String> requests=Collections.synchronizedList(new ArrayList<>());

    @Before public void start() throws Exception {
        server=new ServerSocket(0,8,InetAddress.getByName("127.0.0.1"));
        http=new Http();
        http.provider=Provider.create("custom","Sample","http://127.0.0.1:"+server.getLocalPort()+"/v1","test-only");
    }

    private void serve(int... statuses) {
        new Thread(()->{
            for (int status:statuses) try (Socket client=server.accept()) {
                client.setSoTimeout(2000);
                InputStream in=client.getInputStream();
                StringBuilder h=new StringBuilder();
                while (!h.toString().endsWith("\r\n\r\n")) { int b=in.read(); if (b==-1) return; h.append((char)b); }
                int len=0;
                for (String line:h.toString().split("\r\n"))
                    if (line.toLowerCase(Locale.ROOT).startsWith("content-length:")) len=Integer.parseInt(line.substring(15).trim());
                byte[] bytes=new byte[len];
                new DataInputStream(in).readFully(bytes);
                requests.add(h.toString()+new String(bytes,UTF_8));
                String data=h.toString().startsWith("GET")?"{\"data\":[{\"id\":\"model\"}]}":
                    "data: {\"choices\":[{\"delta\":{\"content\":\"OK\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n";
                String response="HTTP/1.1 "+status+" Test\r\nConnection: close\r\nRetry-After: 1\r\n\r\n"+data;
                client.getOutputStream().write(response.getBytes(UTF_8));
            } catch (IOException ignored) { return; }
        }).start();
    }

    @After public void close() throws Exception { http.cancel(); server.close(); }

    @Test public void anthropicProbe() throws Exception {
        http.provider.kind="Anthropic";
        serve(200);
        http.respond("unused","model",new JsonArray(),"rules",s->{},true,true);
        assertTrue(requests.get(0).contains("\"tool_choice\":\"auto\""));
        assertFalse(requests.get(0).contains("max_tokens"));
    }

    @Test public void retryOptionsOncePerModel() throws Exception {
        serve(400,400,200,200);
        Http.levels.put(http.modelKey("model"),Set.of("high"));
        http.effort="high";
        for(int i=0;i<2;i++) http.respond("unused","model",new JsonArray(),"rules",s->{},true,false);
        assertEquals(4,requests.size());
        assertTrue(requests.get(0).contains("reasoning_effort"));
        assertFalse(requests.get(1).contains("reasoning_effort"));
        assertTrue(requests.get(1).contains("parallel_tool_calls"));
        for(int i=2;i<4;i++) {
            assertFalse(requests.get(i).contains("parallel_tool_calls"));
            assertFalse(requests.get(i).contains("\"strict\""));
        }
    }

    @Test public void silentServerOffersUsualLevels() throws Exception {
        serve(200,400,200,200,400,422);
        http.models("unused");
        String key=http.modelKey("model");
        assertEquals(List.of("low","medium","high","xhigh","max"),new ArrayList<>(Http.levels.get(key)));
        assertEquals("",Http.defaults.get(key));
        assertNull(ProviderApi.abilities.get(key).reasoning);
        int[] told={0};
        http.rejected=()->told[0]++;
        http.effort="max";
        http.respond("unused","model",new JsonArray(),"rules",s->{},true,false);
        assertTrue(requests.get(1).contains("\"reasoning_effort\":\"max\""));
        assertFalse(requests.get(2).contains("reasoning_effort"));
        assertTrue(requests.get(2).contains("parallel_tool_calls"));
        assertEquals(1,told[0]);
        assertEquals(List.of("low","medium","high","xhigh"),new ArrayList<>(Http.levels.get(key)));
        http.levels(new JsonObject(),key);
        assertFalse(Http.levels.get(key).contains("max"));
        http.effort="high";
        http.respond("unused","model",new JsonArray(),"rules",s->{},true,false);
        assertTrue(requests.get(3).contains("\"reasoning_effort\":\"high\""));
        assertEquals(1,told[0]);
        // Nothing else to try without tools: the error is shown and the level stays.
        Http.Failure error=assertThrows(Http.Failure.class,()->http.respond("unused","model",new JsonArray(),"rules",s->{},false,false));
        assertEquals(422,error.status);
        assertFalse(requests.get(5).contains("reasoning_effort"));
        assertTrue(Http.levels.get(key).contains("high"));
        assertEquals(1,told[0]);
    }

    @Test public void levelRejectedWithoutTools() throws Exception {
        serve(200,422,200);
        http.models("unused");
        http.effort="low";
        List<String> replies=new ArrayList<>();
        http.respond("unused","model",new JsonArray(),"rules",replies::add,false,false);
        assertEquals("OK",replies.get(replies.size()-1));
        assertFalse(Http.levels.get(http.modelKey("model")).contains("low"));
    }

    @Test public void knownServicesOfferTheirOwnLevels() {
        String[][] cases={
                {"DeepSeek","deepseek-v4-pro","low high max"},
                {"Google Gemini","models/gemini-helium","minimal low medium high xhigh"},
                {"Google Gemini","models/gemini-4-neon","low medium high xhigh"},
                {"Google Gemini","models/gemini-4-carbon","low medium high"},
                {"Google Gemini","models/gemini-3.1-flash-lite","minimal low medium high"},
                {"Google Gemini","models/gemini-2.5-pro","low medium high"},
                {"Mistral","mistral-small-2603","none high"},
                {"Mistral","mistral-large-4-0","low medium high"},
                {"Mistral","zai-glm-5-3","low high max"},
                {"Mistral","something-new","low medium high xhigh max"},
                {"Groq","qwen/qwen3.8-27b","none low medium high"},
                {"Groq","openai/gpt-oss-120b","low medium high"},
                {"xAI","grok-4.3","none low medium"},
                {"xAI","grok-4.5","low medium high"},
                {"xAI","grok-4.7","low medium high xhigh"},
                {"OpenAI","gpt-6.3-astra","low medium high xhigh max"},
                {"custom","anything","low medium high xhigh max"},
                {"local","anything","low medium high xhigh max"},
        };
        for (String[] row:cases) {
            http.provider.kind=row[0];
            String key=http.modelKey(row[1]);
            http.levels(new JsonObject(),key);
            assertEquals(row[1],row[2],String.join(" ",Http.levels.get(key)));
            assertEquals("",Http.defaults.get(key));
        }
        // A list from the server is always stronger than ours.
        http.provider.kind="DeepSeek";
        String key=http.modelKey("deepseek-v4-pro");
        http.levels(JsonParser.parseString("{supported_reasoning_levels:['medium']}").getAsJsonObject(),key);
        assertEquals(Set.of("medium"),Http.levels.get(key));
        assertFalse(Http.guessed.contains(key));
    }

    @Test public void anthropicHasNoLevels() {
        http.provider.kind="Anthropic";
        http.levels(new JsonObject(),http.modelKey("model"));
        assertTrue(Http.levels.get(http.modelKey("model")).isEmpty());
    }

    @Test public void routerEffortsAreScoped() {
        http.provider.kind="OpenRouter";
        String key=http.modelKey("model");
        JsonObject meta=JsonParser.parseString("{reasoning:{supported_efforts:['none','low','high','persistent','ultra'],default_effort:'low'}}").getAsJsonObject();
        http.levels(meta,key);
        assertEquals(Set.of("low","high"),Http.levels.get(key));
        assertEquals("low",Http.defaults.get(key));
        http.levels(new JsonObject(),key);
        assertTrue(Http.levels.get(key).isEmpty());
    }

    @Test public void actualStreamWithRetryAndOptOut() throws Exception {
        http.provider.kind="OpenRouter";
        serve(429,200,200);
        assertTrue(http.models("unused").containsKey("model"));
        List<String> replies=new ArrayList<>();
        http.respond("unused","model",new JsonArray(),"rules",replies::add,true,false);
        assertEquals("OK",replies.get(replies.size()-1));
        assertEquals(3,requests.size());
        String req=requests.get(2);
        assertTrue(req.startsWith("POST /v1/chat/completions "));
        assertTrue(req.contains("\"data_collection\":\"deny\""));
        assertTrue(req.contains("Bearer test-only"));
        assertFalse(req.contains("HQGram"));
    }

    @Test public void repeatedLimitTellsHowLongToWait() throws Exception {
        serve(429,429);
        Http.Failure error=assertThrows(Http.Failure.class,()->http.models("unused"));
        assertEquals(429,error.status);assertEquals(1,error.retryAfter);
        assertEquals(2,requests.size());
    }

    @Test public void noRetriesForAuthenticationBillingOrMissingModel() throws Exception {
        serve(401,402,404);
        for (int code:new int[]{401,402,404}) {
            Http.Failure error=assertThrows(Http.Failure.class,()->http.models("unused"));
            assertEquals(code,error.status);
        }
        assertEquals(3,requests.size());
    }
}
