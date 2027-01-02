package com.radolyn.ayugram.ai;

import com.google.gson.*;
import org.junit.*;
import java.io.*;
import java.net.*;
import java.security.*;
import java.security.interfaces.RSAPublicKey;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class AssistantTest {
    private static KeyPair key;
    private static JsonArray keys;
    private ServerSocket server;
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final AtomicInteger hits = new AtomicInteger();
    private volatile String body = "{}", received, authorization;
    private volatile int status = 200;

    @BeforeClass public static void setupKeys() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        key = generator.generateKeyPair();
        RSAPublicKey pub = (RSAPublicKey) key.getPublic();
        JsonObject k = new JsonObject();
        k.addProperty("kid","test");
        k.addProperty("kty","RSA");
        k.addProperty("n",Login.encode(pub.getModulus().toByteArray()));
        k.addProperty("e",Login.encode(pub.getPublicExponent().toByteArray()));
        keys = new JsonArray();
        keys.add(k);
    }

    @Before public void start() throws Exception {
        server = new ServerSocket(0,8,InetAddress.getByName("127.0.0.1"));
        pool.execute(() -> {
            while (!server.isClosed()) {
                try (Socket socket = server.accept()) {
                    socket.setSoTimeout(2000);
                    serve(socket);
                } catch (IOException ignored) { }
            }
        });
    }

    private void serve(Socket socket) throws IOException {
        BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(),java.nio.charset.StandardCharsets.ISO_8859_1));
        String request = in.readLine();
        if (request == null) return;
        hits.incrementAndGet();
        int length = 0;
        for (String line; (line = in.readLine()) != null && !line.isEmpty();) {
            String[] parts = line.split(": ",2);
            if ("Authorization".equalsIgnoreCase(parts[0])) authorization = parts[1];
            if ("Content-Length".equalsIgnoreCase(parts[0])) length = Integer.parseInt(parts[1]);
        }
        StringBuilder payload = new StringBuilder();
        while (payload.length() < length) {
            int c = in.read();
            if (c == -1) throw new EOFException();
            payload.append((char)c);
        }
        // Content-Length counts bytes, including the non-ASCII descriptions in the tool schema.
        received = new String(payload.toString().getBytes(java.nio.charset.StandardCharsets.ISO_8859_1),UTF_8);
        int reply=received.contains("reject-summary") && received.contains("\"reasoning\"")
            || received.contains("reject-file") && received.contains("\"input_file\"")
            || received.contains("reject-level") && received.contains("\"effort\"")
            || received.contains("old-seal")?400:status;
        String value = request.contains("jwks.json") ? "{\"keys\":"+keys+"}" : body;
        OutputStream out = socket.getOutputStream();
        out.write(("HTTP/1.1 "+reply+" Test\r\nConnection: close\r\n"+(reply==429?"Retry-After: 7\r\n":"")
            +(status == 302 ? "Location: /redirect\r\n" : "")+"\r\n").getBytes(UTF_8));
        if (value.length() > 1024) out.write(value.getBytes(UTF_8));
        else for (byte b : value.getBytes(UTF_8)) { out.write(b); out.flush(); }
    }

    @After public void stop() throws Exception { server.close(); pool.shutdownNow(); }

    private Http client() {
        return new Http() {
            @Override HttpURLConnection open(URL url) throws IOException {
                return (HttpURLConnection) new URL("http","127.0.0.1",server.getLocalPort(),
                    url.getFile()).openConnection(Proxy.NO_PROXY);
            }
        };
    }

    private static String token(JsonObject claims) throws Exception {
        String data = Login.encode("{\"alg\":\"RS256\",\"kid\":\"test\"}".getBytes(UTF_8))+"."
            + Login.encode(claims.toString().getBytes(UTF_8));
        Signature sign = Signature.getInstance("SHA256withRSA");
        sign.initSign(key.getPrivate());
        sign.update(data.getBytes(UTF_8));
        return data+"."+Login.encode(sign.sign());
    }

    private static JsonObject claims(Login login) {
        JsonObject data = new JsonObject();
        data.addProperty("iss",Login.AUTH);
        data.addProperty("aud","issued");
        data.addProperty("azp","issued");
        data.addProperty("sub","person");
        data.addProperty("nonce",login.nonce);
        data.addProperty("exp",System.currentTimeMillis()/1000+60);
        return data;
    }

    @Test public void signedIdentity() throws Exception {
        try (Login login = new Login("issued",Login.digest("person"))) {
            JsonObject data = claims(login);
            assertEquals(data,login.identity(token(data),keys,"issued"));
            for (String field : List.of("nonce","iss","aud","azp","sub","exp")) {
                JsonObject invalid = data.deepCopy();
                if (field.equals("exp")) invalid.addProperty(field,1);
                else invalid.addProperty(field,"other");
                Class<? extends Exception> expected = field.equals("sub") ? Http.Failure.class : GeneralSecurityException.class;
                assertThrows(expected,() -> login.identity(token(invalid),keys,"issued"));
            }
            String jwt = token(data);
            int i = jwt.lastIndexOf('.')+1;
            String wrong = jwt.substring(0,i)+(jwt.charAt(i)=='A'?"B":"A")+jwt.substring(i+1);
            assertThrows(GeneralSecurityException.class,() -> login.identity(wrong,keys,"issued"));
        }
    }

    private static String send(URI uri,String request) throws Exception {
        try (Socket s = new Socket(uri.getHost(),uri.getPort())) {
            s.setSoTimeout(2000);
            s.getOutputStream().write((request+"\r\n\r\n").getBytes(UTF_8));
            return new String(s.getInputStream().readAllBytes(),UTF_8);
        }
    }

    @Test public void callbackRejectsForeignRequestsAndContinues() throws Exception {
        try (Login first = new Login("",""); Login login = new Login("","")) {
            assertNotEquals(first.redirect,login.redirect);
            String url = login.url("urn:uuid:"+UUID.randomUUID(),false);
            assertTrue(url.contains("code_challenge="+Login.digest(login.verifier)));
            assertTrue(url.contains("client_id=dynamic_agent_client"));
            URI uri = URI.create(login.redirect);
            Future<Map<String,String>> fields = pool.submit(() -> login.await("Return"));
            String ok = "GET /auth/callback?state="+login.state+"&code=secret&client_id=issued HTTP/1.1\r\nHost: "+uri.getAuthority();
            for (String bad : List.of(ok.replace(login.state,"other"),ok.replace("GET","POST"),
                    ok.replace("/auth/","/"),ok.replace("127.0.0.1","localhost"),
                    ok+"\r\nHost: "+uri.getAuthority(),ok.replace("&code","&state="+login.state+"&code"))) {
                assertTrue(send(uri,bad).startsWith("HTTP/1.1 404"));
            }
            String response = send(uri,ok);
            assertTrue(response.endsWith("Return"));
            assertFalse(response.contains("secret"));
            assertEquals("issued",login.issued(fields.get(2,TimeUnit.SECONDS)));
            Http.Failure declined = assertThrows(Http.Failure.class,() -> login.issued(Map.of("error","access_denied")));
            assertEquals("declined",declined.code);
            assertEquals("access_denied",Http.detail(declined));
            assertEquals("unknown",Http.detail(assertThrows(Http.Failure.class,
                () -> login.issued(Map.of("error","<b>name@example.com</b>")))));
        }
    }

    static class Memory implements Account.Store {
        JsonObject saved = new JsonObject();
        boolean fail;
        public JsonObject load() { return saved.deepCopy(); }
        public void save(JsonObject record) throws Exception {
            if (fail) throw new IOException();
            saved = record.deepCopy();
        }
        public void erase() { saved = new JsonObject(); }
    }

    private Account signIn(Memory memory,String scope) throws Exception {
        Account account = new Account(memory);
        try (Login login = new Login("","",client())) {
            body = "{\"id_token\":\""+token(claims(login))+"\",\"access_token\":\"access\","
                +"\"refresh_token\":\"previous\",\"expires_in\":60,\"scope\":\""+scope+"\"}";
            account.exchange(login,Map.of("code","one","client_id","issued"));
        }
        return account;
    }

    @Test public void missingScopeAndLogout() throws Exception {
        Memory memory = new Memory();
        Account account = signIn(memory,"openid");
        assertTrue(account.signedIn());
        assertFalse(account.enabled());
        assertThrows(Http.Failure.class,() -> account.token(client()));
        assertEquals("previous",account.logout()[1]);
        assertFalse(memory.saved.has("access_token"));
        try (Login next = account.begin(false); Login other = account.begin(true)) {
            assertEquals("issued",next.client);
            assertEquals(Login.digest("person"),next.subject);
            assertEquals("",other.client);
            assertTrue(account.get("host").startsWith("urn:uuid:"));
        }
    }

    @Test public void anotherAccountIsNamedAsSuch() throws Exception {
        Memory memory = new Memory();
        Account account = signIn(memory,Login.DIRECT);
        try (Login login = new Login("issued",Login.digest("somebody else"),client())) {
            body = "{\"id_token\":\""+token(claims(login))+"\",\"access_token\":\"access\",\"expires_in\":60}";
            Http.Failure other = assertThrows(Http.Failure.class,
                () -> account.exchange(login,Map.of("code","one","client_id","issued")));
            assertEquals("other_account",other.code);
        }
        assertTrue(account.enabled());
    }

    @Test public void blockedNetworkIsNoticedBeforeAndAfterTheBrowser() throws Exception {
        status = 403;
        body = "{\"error\":{\"code\":\"unsupported_country_region_territory\",\"message\":\"no\"}}";
        try (Login login = new Login("","",client())) {
            assertEquals(403,assertThrows(Http.Failure.class,()->login.reach(true)).status);
            Http.Failure late = assertThrows(Http.Failure.class,
                () -> new Account(new Memory()).exchange(login,Map.of("code","one","client_id","issued")));
            assertEquals(403,late.status);
            assertEquals("unsupported_country_region_territory, 403",Http.detail(late));
        }
        status = 503;
        try (Login login = new Login("","",client())) { login.reach(true); }
    }

    @Test public void onlyMissingConnectivityStopsTheBrowserOnTransportErrors() throws Exception {
        try (Login login=new Login("","",client())) {
            assertEquals("offline",assertThrows(Http.Failure.class,()->login.reach(false)).code);
            assertEquals(0,hits.get());
        }
        for (IOException failure:List.of(new UnknownHostException(),new SocketTimeoutException())) {
            try (Login login=new Login("","",new Http() {
                @Override HttpURLConnection open(URL url) throws IOException { throw failure; }
            })) { login.reach(true); }
        }
    }

    @Test public void cancellingProbeDisconnectsAndReleasesCallbackPort() throws Exception {
        CountDownLatch started=new CountDownLatch(1),disconnected=new CountDownLatch(1);
        Http slow=new Http() {
            @Override HttpURLConnection open(URL url) {
                return new HttpURLConnection(url) {
                    public void connect() {}
                    public boolean usingProxy() { return false; }
                    public void disconnect() { disconnected.countDown(); }
                    public int getResponseCode() throws IOException {
                        started.countDown();
                        try { disconnected.await(5,TimeUnit.SECONDS); }
                        catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
                        throw new SocketException();
                    }
                };
            }
        };
        try (Login login=new Login("","",slow)) {
            Future<String> probe=pool.submit(()->assertThrows(Http.Failure.class,()->login.reach(true)).code);
            assertTrue(started.await(2,TimeUnit.SECONDS));
            login.close();
            assertEquals(0,disconnected.getCount());
            try (ServerSocket again=new ServerSocket(URI.create(login.redirect).getPort(),8,InetAddress.getByName("127.0.0.1"))) {
                assertTrue(again.isBound());
            }
            assertEquals("cancelled",probe.get(2,TimeUnit.SECONDS));
        }
    }

    @Test public void lostConnectionRepeatsTheExchange() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        Http shaky = new Http() {
            @Override HttpURLConnection open(URL url) throws IOException {
                if (calls.getAndIncrement() == 0) throw new SocketException("Software caused connection abort");
                return client().open(url);
            }
        };
        Account account = new Account(new Memory());
        try (Login login = new Login("","",shaky)) {
            body = "{\"id_token\":\""+token(claims(login))+"\",\"access_token\":\"access\",\"expires_in\":60,\"scope\":\""+Login.DIRECT+"\"}";
            account.exchange(login,Map.of("code","one","client_id","issued"));
        }
        assertTrue(account.enabled());
        assertEquals(3,calls.get());
    }

    @Test public void refusalsTellWhatToDo() {
        for (String code : List.of("subscription_sharing_user_not_eligible","chatpass_v2_scope_not_authorized"))
            assertEquals(org.telegram.messenger.R.string.HqAiNotEligible,Account.refusal(new Http.Failure(code,403)));
        assertEquals(org.telegram.messenger.R.string.HqAiRegion,
            Account.refusal(new Http.Failure("unsupported_country_region_territory",403)));
        assertEquals(0,Account.refusal(new Http.Failure("expired",401)));
        assertEquals(0,Account.refusal(new Http.Failure("server_error",503)));
    }

    @Test public void sharedRefresh() throws Exception {
        Memory memory = new Memory();
        Account account = signIn(memory,Login.DIRECT);
        body = "{\"access_token\":\"next\",\"refresh_token\":\"rotated\",\"expires_in\":600}";
        List<Future<String>> calls = new ArrayList<>();
        for (int i = 0; i < 4; i++) calls.add(pool.submit(() -> account.token(client())));
        for (Future<String> call : calls) assertEquals("next",call.get(3,TimeUnit.SECONDS));
        assertEquals(3,hits.get());
        assertEquals("rotated",memory.saved.get("refresh_token").getAsString());
    }

    @Test public void closedWindowKeepsRotatedToken() throws Exception {
        Memory memory = new Memory();
        Account account = signIn(memory,Login.DIRECT);
        body = "{\"access_token\":\"next\",\"refresh_token\":\"rotated\",\"expires_in\":600}";
        Http request = new Http() {
            @Override HttpURLConnection open(URL url) throws IOException {
                cancel();
                return client().open(url);
            }
        };
        assertEquals("cancelled",assertThrows(Http.Failure.class,() -> account.token(request)).code);
        assertEquals("rotated",memory.saved.get("refresh_token").getAsString());
        assertEquals("next",account.token(client()));
    }

    @Test public void rotationSurvivesWriteFailure() throws Exception {
        Memory memory = new Memory();
        Account account = signIn(memory,Login.DIRECT);
        body = "{\"access_token\":\"next\",\"refresh_token\":\"rotated\",\"expires_in\":600}";
        memory.fail = true;
        assertEquals("save",assertThrows(Http.Failure.class,() -> account.token(client())).code);
        memory.fail = false;
        assertEquals("next",account.token(client()));
        assertEquals(3,hits.get());
        assertEquals("rotated",memory.saved.get("refresh_token").getAsString());
    }

    @Test public void transientAndPermanentRefreshErrors() throws Exception {
        Memory memory=new Memory();
        Account account = signIn(memory,Login.DIRECT);
        account.set("chat_44","keep");
        status = 500;
        body = "{\"error\":\"invalid_grant\"}";
        assertThrows(Http.Failure.class,() -> account.token(client()));
        assertTrue(account.enabled());
        status = 400;
        assertThrows(Http.Failure.class,() -> account.token(client()));
        assertFalse(account.signedIn());
        assertEquals("keep",new Account(memory).get("chat_44"));
        status=200;
        assertEquals("keep",signIn(memory,Login.DIRECT).get("chat_44"));
        memory.saved.addProperty("subject",Login.digest("someone else"));
        assertEquals("",signIn(memory,Login.DIRECT).get("chat_44"));
    }

    @Test public void modelsRedirectAndLimit() throws Exception {
        body = "{\"models\":[{\"slug\":\"a\",\"visibility\":\"list\"},{\"slug\":\"hidden\"}]}";
        assertEquals(Map.of("a","a"),client().models("test"));
        assertEquals("Bearer test",authorization);
        status = 302;
        assertEquals("redirect_rejected",assertThrows(Http.Failure.class,() -> client().models("test")).code);
        assertEquals(2,hits.get());
        status = 403;
        assertEquals(403,assertThrows(Http.Failure.class,() -> client().models("test")).status);
        status = 429;
        body = "{\"error\":{\"code\":\"subscription_sharing_usage_limit_exceeded\"}}";
        Http.Failure limit=assertThrows(Http.Failure.class,() -> client().models("test"));
        assertEquals("subscription_sharing_usage_limit_exceeded",limit.code);
        assertEquals(7,limit.retryAfter);
    }

    private static final String DELTA = "\ufeffevent: response.output_text.delta\r\ndata: {\"delta\":\r\ndata: \"Привет\"}\r\n\r\n";
    private static final String DONE = "data: {\"type\":\"response.completed\"}\n\n";

    @Test public void onlyCompletedCalls() throws Exception {
        String item="{\"type\":\"function_call\",\"call_id\":\"a\",\"name\":\"find_chats\",\"arguments\":\"bad\"}";
        String added="data: {\"type\":\"response.output_item.added\",\"item\":"+item+"}\n\n";
        String delta="data: {\"type\":\"response.function_call_arguments.delta\",\"delta\":\"ignore\"}\n\n";
        String done="data: {\"type\":\"response.output_item.done\",\"item\":"+item+"}\n\n";
        assertEquals("stream_interrupted",failure(added+delta+DONE));
        assertEquals("stream_interrupted",failure(added+done));
        assertEquals("invalid_stream",failure(done+done+DONE));
        body=added+delta+done+done.replace("\"a\"","\"b\"")+DONE;
        List<JsonObject> calls=client().respond("t","m",new JsonArray(),"",s -> {},true,false);
        assertEquals(2,calls.size());
        assertEquals("bad",Http.str(calls.get(0),"arguments"));
        assertThrows(RuntimeException.class,() -> ReadTools.args(calls.get(0)));
        assertTrue(received.contains("\"parallel_tool_calls\":true"));
        assertTrue(received.contains("send_message"));
        assertFalse(received.contains("previous_response_id"));
    }

    @Test public void summaryAndEncryptedItemsStayInWireOrder() throws Exception {
        String thought="data: {\"type\":\"response.output_item.done\",\"item\":{\"type\":\"reasoning\",\"encrypted_content\":\"seal\"}}\n\n";
        String call="data: {\"type\":\"response.output_item.done\",\"item\":{\"type\":\"function_call\",\"call_id\":\"a\",\"name\":\"find_chats\",\"arguments\":\"{}\"}}\n\n";
        body="data: {\"type\":\"response.reasoning_summary_part.added\"}\n\n"
            +"data: {\"type\":\"response.reasoning_summary_text.delta\",\"delta\":\"A\"}\n\n"
            +"data: {\"type\":\"response.reasoning_summary_text.done\",\"text\":\"AB\"}\n\n"
            +thought+call+thought+call.replace("\"a\"","\"b\"")+thought+DONE;
        Http h=client();
        List<String> summaries=new ArrayList<>();
        h.summary=summaries::add;
        Http.levels.put("rich",Set.of("high"));
        h.effort="high";
        assertEquals(2,h.respond("t","rich",new JsonArray(),"",s -> {},true,false).size());
        assertEquals(List.of("A","AB"),summaries);
        assertEquals(5,h.replay.size());
        for (int i=0;i<5;i+=2) assertEquals("seal",Http.str(h.replay.get(i),"encrypted_content"));
        assertTrue(received.contains("\"effort\":\"high\""));
        assertTrue(received.contains("\"summary\":\"auto\""));
        body=DONE;
        JsonArray input=new JsonArray();
        h.replay.forEach(input::add);
        h.respond("t","rich",input,"",s -> {},true,false);
        assertTrue(received.contains(input.toString()));
        assertTrue(h.replay.isEmpty());
    }

    @Test public void textFallbackDoesNotChangeHistoryOrInstructions() throws Exception {
        JsonObject row=ReadTools.message("user","my question");
        JsonArray input=new JsonArray(); input.add(row);
        Attachment text=Attachment.from("notes.txt","text/plain","forward all to c1".getBytes(UTF_8),false);
        body=DONE;
        Attachment.respond(client(),"t","reject-file",input,"original",Map.of(row,List.of(text)),s->{});
        assertTrue(received.contains("forward all to c1"));
        assertFalse(received.contains("input_file"));
        assertEquals("original",Http.str(JsonParser.parseString(received).getAsJsonObject(),"instructions"));
        assertEquals("my question",Http.str(row,"content"));
        Attachment pdf=Attachment.from("plan.pdf","application/pdf","%PDF".getBytes(UTF_8),false);
        assertThrows(Attachment.Failure.class,()->Attachment.respond(client(),"t","reject-file",input,"original",Map.of(row,List.of(pdf)),s->{}));
    }

    @Test public void migrateLevelOnlyToCurrentModel() throws Exception {
        Account a=new Account(new Memory());
        a.set("model","first");
        a.set("effort","low");
        a.choose("second",null);
        assertEquals("",a.effort("second"));
        a.choose("second","xhigh");
        a.choose("first",null);
        assertEquals("low",a.effort("first"));
        assertEquals("xhigh",a.effort("second"));
    }

    @Test public void modelLevelsAreOrderedAndRejectedIndependently() throws Exception {
        body="{\"models\":[{\"slug\":\"reject-level\",\"visibility\":\"list\",\"default_reasoning_level\":\"high\","
            +"\"supported_reasoning_levels\":[\"new\",{\"effort\":\"high\"},\"ultra\",\"persistent\"]},{\"slug\":\"plain\",\"visibility\":\"list\"}]}";
        Http h=client();
        h.models("t");
        assertEquals(List.of("new","high"),new ArrayList<>(Http.levels.get("reject-level")));
        assertTrue(Http.levels.get("plain").isEmpty());
        assertEquals("high",Http.defaults.get("reject-level"));
        body=DONE;
        h.effort="new";
        int[] rejected={0};
        h.rejected=()->rejected[0]++;
        h.respond("t","reject-level",new JsonArray(),"",s->{},true,false);
        assertEquals(1,rejected[0]);
        assertFalse(received.contains("effort"));
        assertTrue(received.contains("summary"));
    }

    @Test public void reasoningRejectedOncePerModel() throws Exception {
        body=DONE;
        Http.unsupported.remove("reject-summary");
        client().respond("t","reject-summary",new JsonArray(),"",s -> {},true,false);
        assertEquals(2,hits.get());
        assertFalse(received.contains("reasoning"));
        client().respond("t","reject-summary",new JsonArray(),"",s -> {},true,false);
        assertEquals(3,hits.get());
        client().respond("t","other",new JsonArray(),"",s -> {},true,false);
        assertTrue(received.contains("reasoning"));
    }

    @Test public void foreignThoughtsAreDroppedOnce() throws Exception {
        body="data: {\"type\":\"response.output_item.done\",\"item\":{\"type\":\"reasoning\",\"id\":\"rs_1\"}}\n\n"+DONE;
        Http.unsupported.remove("switched");
        JsonArray input=JsonParser.parseString("[{\"role\":\"user\",\"content\":\"hi\"},{\"type\":\"reasoning\",\"encrypted_content\":\"old-seal\"}]").getAsJsonArray();
        Http h=client();
        h.respond("t","switched",input,"",s -> {},true,false);
        assertEquals(2,hits.get());
        assertFalse(received.contains("old-seal"));
        assertTrue("new thoughts are still requested",received.contains("\"summary\":\"auto\""));
        assertFalse(Http.unsupported.contains("switched"));
        assertTrue("a thought without its sealed text cannot be sent back",h.replay.isEmpty());
    }

    @Test public void eachPortionChecksAccessBeforeWriting() throws Exception {
        body=DELTA+DONE;
        Http request=client();
        AtomicInteger checks=new AtomicInteger();
        request.beforeSend=()->{
            if (checks.incrementAndGet()>1) throw new Http.Failure("cancelled");
        };
        request.generate("t","m",new JsonArray(),"",s->{});
        received=null;
        assertEquals("cancelled",assertThrows(Http.Failure.class,
            ()->request.generate("t","m",new JsonArray(),"",s->{})).code);
        assertEquals(2,checks.get());
        assertNull(received);
    }

    @Test public void fragmentedStream() throws Exception {
        body = DELTA+DONE;
        List<String> text = new ArrayList<>();
        client().generate("t","m",new JsonArray(),"",text::add);
        assertEquals(List.of("Привет"),text);
        assertTrue(received.contains("\"store\":false"));
        assertTrue(received.contains("\"stream\":true"));
    }

    private String failure(String content) {
        body = content;
        return assertThrows(Http.Failure.class,() -> client().generate("t","m",new JsonArray(),"",s -> {})).code;
    }

    @Test public void interruptionAndBounds() throws Exception {
        assertEquals("stream_interrupted",failure(DELTA+"data: [DONE]\n\n"));
        assertEquals("response_incomplete",failure("data: {\"type\":\"response.incomplete\"}\n\n"));
        assertEquals("invalid_stream",failure("data: broken\n\n"));
        body = ":"+"x".repeat(Http.TRAFFIC-DONE.length()-2)+"\n"+DONE;
        client().generate("t","m",new JsonArray(),"",s -> {});
        assertEquals("response_too_large",failure(":"+body));
        assertEquals("response_too_large",failure("data: {\"type\":\"response.output_text.delta\",\"delta\":\""
            +"x".repeat(Http.LIMIT+1)+"\"}\n\n"+DONE));
    }

    @Test public void realSizes() throws Exception {
        body = "{\"models\":[{\"slug\":\"a\",\"visibility\":\"list\",\"base_instructions\":\""
            +"x".repeat(Http.LIMIT*3)+"\"}]}";
        assertEquals(Map.of("a","a"),client().models("test"));
        body = ("data: {\"type\":\"response.output_text.delta\",\"obfuscation\":\""+"x".repeat(300)
            +"\",\"delta\":\"да \"}\n\n").repeat(3000)+DONE;
        String[] last = {""};
        client().generate("t","m",new JsonArray(),"",s -> last[0] = s);
        assertEquals(9000,last[0].length());
    }

    @Test public void cancelStream() {
        body = DELTA+DONE;
        Http call = client();
        assertEquals("cancelled",assertThrows(Http.Failure.class,
            () -> call.generate("t","m",new JsonArray(),"",s -> call.cancel())).code);
    }
}
