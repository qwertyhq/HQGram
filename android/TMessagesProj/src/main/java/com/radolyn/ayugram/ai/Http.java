package com.radolyn.ayugram.ai;

import com.google.gson.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.function.Consumer;
import static java.nio.charset.StandardCharsets.UTF_8;

class Http {
    static final int LIMIT = 256 * 1024;
    // The model list carries the instructions of every model,
    // and a stream spends a few hundred bytes on each word.
    static final int TRAFFIC = 8 * 1024 * 1024;
    private static final String TOKEN = "/api/accounts/oauth/token";
    private volatile HttpURLConnection active;
    private volatile boolean cancelled;

    static final class Failure extends IOException {
        final String code;
        final int status;
        int retryAfter;
        /** What the service itself called the trouble, when our own code says less. */
        String reason = "";
        Failure(String code) { this(code, 0); }
        Failure(String code, int status) { this.code = code; this.status = status; }
        Failure because(String why) { reason = why == null ? "" : why; return this; }
    }

    /** The transport of the own servers has its own failure with the same fields. */
    private static Exception common(Exception e) {
        if (!(e instanceof ProviderTransport.Failure)) return e;
        ProviderTransport.Failure from = (ProviderTransport.Failure)e;
        Failure f = new Failure(from.code,from.status);
        f.retryAfter = from.retryAfter;
        return f;
    }

    /** Milliseconds before the same request may go again, -1 when that would not help. The caller has already repeated it some times. */
    static int pause(Exception e,int repeated) {
        if (repeated>=2 || e instanceof Attachment.Failure) return -1;
        int wait = repeated==0 ? 1000 : 4000;
        e = common(e);
        if (!(e instanceof Failure)) return e instanceof IOException ? wait : -1;
        Failure f = (Failure)e;
        if (f.code.contains("usage_limit") || f.code.contains("quota")) return -1;
        if (f.retryAfter>20) return -1;
        boolean busy = f.status==429 || f.status>=500 || Arrays.asList("stream_interrupted","response_empty","network_error","cancelled","renew","server_error",
            "response_failed","response_error","rate_limit_exceeded","server_is_overloaded","slow_down").contains(f.code);
        return busy ? Math.max(wait,f.retryAfter*1000) : -1;
    }

    /** What the owner can send to us about a failure. Nothing of the conversation gets in here. */
    static String detail(Exception e) {
        e = common(e);
        if (!(e instanceof Failure)) return e.getClass().getSimpleName();
        Failure f = (Failure)e;
        String code = f.reason.isEmpty() ? f.code : f.reason;
        // A provider can echo a key even in a short, alphanumeric error code.
        switch (code) {
            case "busy", "cancelled", "network_error", "tls_error", "redirect_rejected", "endpoint_rejected",
                "request_rejected", "request_too_large", "invalid_address", "invalid_models", "no_models",
                "invalid_response", "invalid_stream", "stream_interrupted", "response_too_large", "response_empty",
                "response_incomplete", "response_refused", "response_failed", "response_error", "server_error",
                "server_is_overloaded", "slow_down", "rate_limit_exceeded", "context_length_exceeded", "provider",
                "model_unsupported", "file_unsupported", "insufficient_quota", "subscription_sharing_usage_limit_exceeded",
                "subscription_sharing_unsupported_capability", "unsupported_country_region_territory", "access_denied",
                "subscription_sharing_user_not_eligible", "subscription_sharing_route_not_supported", "subscription_sharing_invalid_user",
                "chatpass_v2_scope_not_authorized", "chatpass_v2_invalid_authorization_context",
                "invalid_grant", "invalid_request", "invalid_refresh_token", "sign_in_required", "other_account",
                "login", "declined", "save", "renew", "offline" -> {}
            default -> code="unknown";
        }
        return f.status==0 ? code : code+", "+f.status;
    }

    static String str(JsonObject data, String name) {
        JsonElement value = data.get(name);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
            ? value.getAsString() : "";
    }

    static JsonObject json(byte[] bytes) {
        return JsonParser.parseString(new String(bytes, UTF_8)).getAsJsonObject();
    }

    private static Failure error(JsonObject data, int status, String fallback) {
        String code = str(data, "error");
        if (code.isEmpty()) {
            if (data.has("error") && data.get("error").isJsonObject()) data = data.getAsJsonObject("error");
            code = str(data,"code");
        }
        return new Failure(code.isEmpty() ? fallback : code, status);
    }

    /** The same way to the network, but not stopped together with this request. */
    Http detached() {
        Http origin = this;
        return new Http() {
            @Override HttpURLConnection open(URL url) throws IOException { return origin.open(url); }
        };
    }

    void cancel() {
        cancelled = true;
        if (api!=null) api.connection.cancel();
        HttpURLConnection connection = active;
        if (connection != null) connection.disconnect();
    }

    interface BeforeSend { void verify() throws IOException; }
    BeforeSend beforeSend;
    void verifySend() throws IOException {
        check();
        if (beforeSend!=null) beforeSend.verify();
        check();
    }

    void check() throws Failure {
        if (cancelled) throw new Failure("cancelled");
    }

    HttpURLConnection open(URL url) throws IOException {
        // Use the system proxy just like HqUpdates. Never share a process cookie jar.
        if (CookieHandler.getDefault() != null) throw new Failure("network_error");
        return (HttpURLConnection) url.openConnection();
    }

    private JsonObject request(String endpoint, String token, String payload, Consumer<String> snapshot)
            throws IOException {
        check();
        URL url = new URL(endpoint);
        if (!"https".equals(url.getProtocol()) || url.getUserInfo() != null || url.getPort() != -1
                || !("auth.openai.com".equals(url.getHost()) || "api.openai.com".equals(url.getHost()))) {
            throw new Failure("redirect_rejected");
        }
        HttpURLConnection c = open(url);
        active = c;
        try {
            check();
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            c.setConnectTimeout(30000);
            c.setReadTimeout(snapshot != null ? 180000 : token == null ? 30000 : 60000);
            if (token != null) c.setRequestProperty("Authorization", "Bearer " + token);
            if (payload != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", snapshot == null ? "application/x-www-form-urlencoded" : "application/json");
                if (snapshot != null) c.setRequestProperty("Accept", "text/event-stream");
                byte[] bytes = payload.getBytes(UTF_8);
                c.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream out = c.getOutputStream()) {
                    if (snapshot!=null) verifySend();
                    out.write(bytes);
                }
            }
            int status = c.getResponseCode();
            if (status >= 300 && status < 400) throw new Failure("redirect_rejected", status);
            boolean ok = status >= 200 && status < 300;
            try (InputStream input = ok ? c.getInputStream() : c.getErrorStream()) {
                if (ok && snapshot != null) {
                    try { stream(input, snapshot); }
                    catch (Failure f) { throw f; }
                    catch (IOException e) { check(); throw new Failure("stream_interrupted"); }
                    return null;
                }
                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                byte[] chunk = new byte[8192];
                int n;
                while (input != null && (n = input.read(chunk)) != -1) {
                    check();
                    if (buffer.size()+n > (token == null ? LIMIT : TRAFFIC)) throw new Failure("response_too_large",status);
                    buffer.write(chunk,0,n);
                }
                check();
                JsonObject result = new JsonObject();
                if (buffer.size() > 0) {
                    try { result = json(buffer.toByteArray()); }
                    catch (RuntimeException invalid) {
                        if (ok) throw new Failure("invalid_response");
                    }
                }
                if (!ok && status==400 && ReadTools.contextError(new String(buffer.toByteArray(),UTF_8)))
                    throw new Failure("context_length_exceeded",status);
                if (!ok) {
                    Failure failure=error(result,status,"request_rejected");
                    failure.retryAfter=ProviderTransport.retryAfter(c.getHeaderField("Retry-After"),System.currentTimeMillis());
                    throw failure;
                }
                return result;
            }
        } finally {
            active = null;
            c.disconnect();
        }
    }

    JsonObject auth(String path, String... fields) throws IOException {
        return request(Login.AUTH + path, null, fields.length == 0 ? null : Login.form(fields), null);
    }

    JsonObject grant(String client, String... fields) throws IOException {
        String[] params = Arrays.copyOf(fields, fields.length+4);
        params[fields.length] = "client_id";
        params[fields.length+1] = client;
        params[fields.length+2] = "resource";
        params[fields.length+3] = Login.RESOURCE;
        return auth(TOKEN, params);
    }

    void revoke(String client, String refresh) throws IOException {
        String endpoint = str(auth("/.well-known/openid-configuration"), "revocation_endpoint");
        String path = new URL(endpoint).getPath();
        if (path.isEmpty() || !endpoint.equals(Login.AUTH + path)) throw new Failure("redirect_rejected");
        auth(path,"client_id",client,"token",refresh,"token_type_hint","refresh_token");
    }

    Provider provider;
    boolean noTools;
    String identity;
    private volatile ProviderApi api;
    ProviderApi api() throws IOException {
        if (api==null) api=new ProviderApi(this);
        check();
        return api;
    }
    String modelKey(String model) { return provider==null?model:provider.id+":"+model; }

    int inputLimit(String model,int overhead) throws IOException {
        boolean local=provider!=null && provider.local();
        String key=modelKey(model);
        int context=local?api().context(model):ProviderApi.abilities.getOrDefault(key,new ProviderApi.Ability()).context;
        String level=effort.isEmpty()?defaults.getOrDefault(key,""):effort;
        return ReadTools.inputLimit(context,local,level,overhead,key);
    }

    void levels(JsonObject m,String slug) {
            for (String name:List.of("context_window","context_length")) {
                if (m.has(name) && m.get(name).isJsonPrimitive() && m.getAsJsonPrimitive(name).isNumber()) {
                    ProviderApi.abilities.computeIfAbsent(slug,k->new ProviderApi.Ability()).context=m.get(name).getAsInt();
                    break;
                }
            }
            JsonElement supported=m.get("supported_reasoning_levels");
            String def=str(m,"default_reasoning_level");
            boolean router=provider!=null && "OpenRouter".equals(provider.kind);
            if (router) {
                JsonObject reasoning=m.has("reasoning") && m.get("reasoning").isJsonObject()?m.getAsJsonObject("reasoning"):new JsonObject();
                supported=reasoning.get("supported_efforts");
                def=str(reasoning,"default_effort");
            }
            if (provider!=null && "Anthropic".equals(provider.kind)) supported=null;
            if (supported!=null && supported.isJsonArray()) {
                Set<String> values=new LinkedHashSet<>();
                for (JsonElement level:supported.getAsJsonArray()) {
                    if (level.isJsonObject()) values.add(str(level.getAsJsonObject(),"effort"));
                    else if (level.isJsonPrimitive()) values.add(level.getAsString());
                }
                values.removeAll(Arrays.asList("","ultra","persistent"));
                if (router) values.remove("none");
                levels.put(slug,values);

                defaults.put(slug,values.contains(def)?def:"");
                guessed.remove(slug);
            } else if (provider!=null && !router && !"Anthropic".equals(provider.kind)) {
                // Most servers say nothing about levels. Offer the likely ones, a rejected one leaves the list.
                Set<String> values=new LinkedHashSet<>(provider.efforts(slug));
                values.removeIf(level->refused.contains(slug+" "+level));
                levels.put(slug,values);
                defaults.put(slug,"");
                guessed.add(slug);
            } else {
                guessed.remove(slug);
                levels.put(slug,Collections.emptySet());
                defaults.remove(slug);
            }
    }

    Map<String,String> models(String token) throws IOException {
        if (provider!=null) return api().models();
        JsonObject data = request(Login.RESOURCE+"/models",token,null,null);
        if (!data.has("models") || !data.get("models").isJsonArray()) throw new Failure("invalid_models");
        Map<String,String> result = new LinkedHashMap<>();
        for (JsonElement element : data.getAsJsonArray("models")) {
            if (!element.isJsonObject()) continue;
            JsonObject m = element.getAsJsonObject();
            String slug = str(m,"slug"), name = str(m,"display_name");
            levels(m,modelKey(slug));
            if (!slug.isEmpty() && "list".equals(str(m,"visibility"))) result.put(slug,name.isEmpty()?slug:name);
        }
        if (result.isEmpty()) throw new Failure("no_models");
        return result;
    }

    void generate(String token, String model, JsonArray input, String instructions, Consumer<String> snapshot)
            throws IOException {
        respond(token,model,input,instructions,snapshot,false,false);
    }

    private List<JsonObject> calls;
    final List<JsonObject> replay=new ArrayList<>();
    Consumer<String> summary;
    private static final Set<String> relaxed=java.util.concurrent.ConcurrentHashMap.newKeySet();
    String effort="";
    Runnable rejected;
    static final Map<String,String> defaults=new java.util.concurrent.ConcurrentHashMap<>();
    static final Map<String,Set<String>> levels=new java.util.concurrent.ConcurrentHashMap<>();
    static final Set<String> unsupported=java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** Models whose levels come from Provider.efforts, the server did not name any. */
    static final Set<String> guessed=java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final Set<String> refused=java.util.concurrent.ConcurrentHashMap.newKeySet();

    private void refuse(String key,String level) {
        if (guessed.contains(key)) {
            refused.add(key+" "+level);
            Set<String> rest=new LinkedHashSet<>(levels.getOrDefault(key,Collections.emptySet()));
            rest.remove(level);
            levels.put(key,rest);
        }
        if (rejected!=null) rejected.run();
    }

    List<JsonObject> respond(String token,String model,JsonArray input,String instructions,Consumer<String> snapshot,
                             boolean tools,boolean probe) throws IOException {
        replay.clear();
        calls=new ArrayList<>();
        JsonObject body = new JsonObject();
        if (tools) {
            body.add("tools",ReadTools.tools(probe));
            body.addProperty("parallel_tool_calls",true);
            if (probe) body.addProperty("tool_choice","required");
        }
        body.addProperty("model",model);
        body.add("input",input);
        body.addProperty("instructions",instructions);
        body.addProperty("store",false);
        body.addProperty("stream",true);
        if (!tools && !effort.isEmpty() && !unsupported.contains(modelKey(model))
                && levels.getOrDefault(modelKey(model),Collections.emptySet()).contains(effort)) {
            JsonObject reasoning=new JsonObject();
            reasoning.addProperty("effort",effort);
            body.add("reasoning",reasoning);
        }
        if (tools && !probe && !unsupported.contains(modelKey(model))) {
            JsonObject reasoning=new JsonObject();
            reasoning.addProperty("summary","auto");
            if (!effort.isEmpty() && levels.getOrDefault(modelKey(model),Collections.emptySet()).contains(effort))
                reasoning.addProperty("effort",effort);
            body.add("reasoning",reasoning);
            JsonArray fields=new JsonArray();
            fields.add("reasoning.encrypted_content");
            body.add("include",fields);
        }
        if (provider!=null && !provider.responses()) {
            String key=modelKey(model);
            boolean compatible=relaxed.contains(key);
            String without="";
            while (true) {
                if (compatible) {
                    body.remove("parallel_tool_calls");
                    if (tools) for (JsonElement f:body.getAsJsonArray("tools").get(0).getAsJsonObject().getAsJsonArray("tools"))
                        f.getAsJsonObject().remove("strict");
                }
                try {
                    List<JsonObject> result=api().chat(body,snapshot);
                    if (compatible) relaxed.add(key);
                    if (!without.isEmpty()) refuse(key,without);
                    return result;
                } catch (Failure e) {
                    if (ReadTools.tooLong(e) || e.status!=400 && e.status!=422) throw e;
                    if (body.has("reasoning") && body.getAsJsonObject("reasoning").remove("effort")!=null) {
                        without=effort;
                        effort="";
                    } else if (tools && !compatible) {
                        // It was not the level, or not only the level.
                        compatible=true;
                        without="";
                    } else throw e;
                }
            }
        }
        String without="";
        while (true) {
            try { postResponse(token,body,snapshot); break; }
            catch (Failure e) {
                if (ReadTools.tooLong(e) || e.status!=400 || !body.has("reasoning")) throw e;
            }
            if (body.getAsJsonObject("reasoning").remove("effort")!=null) {
                without=effort;
                effort="";
                continue;
            }
            without="";
            // Thoughts of another model or account cannot be read back: try without them first.
            JsonArray plain=new JsonArray();
            for (JsonElement item:body.getAsJsonArray("input"))
                if (!"reasoning".equals(str(item.getAsJsonObject(),"type"))) plain.add(item);
            if (plain.size()<body.getAsJsonArray("input").size()) { body.add("input",plain); continue; }
            body.remove("reasoning");
            body.remove("include");
            postResponse(token,body,snapshot);
            unsupported.add(modelKey(model));
            break;
        }
        if (!without.isEmpty()) refuse(modelKey(model),without);
        check();
        return calls;
    }

    private void postResponse(String token,JsonObject body,Consumer<String> snapshot) throws IOException {
        if (provider!=null) api().responses(body,snapshot);
        else request(Login.RESOURCE+"/responses",token,body.toString(),snapshot);
    }

    long nanos() { return System.nanoTime(); }

    // Socket timeouts alone cannot stop a proxy that keeps sending comments after the model went away.
    final class Events extends FilterInputStream {
        private long last=nanos();
        Events(InputStream in) { super(in); }
        void data() { last=nanos(); }
        @Override public int read(byte[] b,int off,int len) throws IOException {
            int n=super.read(b,off,len);
            if (nanos()-last>=java.util.concurrent.TimeUnit.MINUTES.toNanos(5)) throw new Failure("stream_interrupted");
            return n;
        }
    }

    void stream(InputStream input, Consumer<String> snapshot) throws IOException {
        Events events=new Events(input);
        BufferedInputStream in = new BufferedInputStream(events);
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        StringBuilder text = new StringBuilder(), data = new StringBuilder();
        StringBuilder thoughts=new StringBuilder();
        int part=0;
        boolean cr = false, first = true;
        Set<String> pending=new HashSet<>(), ids=new HashSet<>();
        String event = "";
        for (int count = 0; ; count++) {
            check();
            int b = in.read();
            if (b == -1) throw new Failure("stream_interrupted");
            if (count >= TRAFFIC) throw new Failure("response_too_large");
            if (cr && b == '\n') { cr = false; continue; }
            cr = b == '\r';
            if (!cr && b != '\n') { line.write(b); continue; }
            String s = line.toString("UTF-8");
            line.reset();
            if (first && s.startsWith("\ufeff")) s = s.substring(1);
            first = false;
            if (!s.isEmpty()) {
                int colon = s.indexOf(':');
                String field = colon < 0 ? s : s.substring(0,colon);
                String value = colon < 0 ? "" : s.substring(colon+1);
                if (value.startsWith(" ")) value = value.substring(1);
                if (field.equals("event")) event = value;
                if (field.equals("data")) {
                    events.data();
                    data.append(value).append('\n');
                }
                continue;
            }
            String fallback = event;
            event = "";
            if (data.length() == 0) continue;
            String value = data.substring(0,data.length()-1);
            data.setLength(0);
            if (value.equals("[DONE]")) continue;
            try {
                JsonObject obj = JsonParser.parseString(value).getAsJsonObject();
                String type = str(obj,"type");
                switch (type.isEmpty() ? fallback : type) {
                    case "response.reasoning_summary_part.added":
                        if (thoughts.length()>0) thoughts.append("\n");
                        part=thoughts.length();
                        break;
                    case "response.reasoning_summary_text.delta":
                    case "response.reasoning_summary_text.done":
                        if (obj.has("text")) thoughts.setLength(part);
                        thoughts.append(str(obj,obj.has("text")?"text":"delta"));
                        if (thoughts.length()>LIMIT) throw new Failure("response_too_large");
                        if (summary!=null) summary.accept(thoughts.toString());
                        break;
                    case "response.output_text.delta":
                        if (!obj.getAsJsonPrimitive("delta").isString()) throw new Failure("invalid_stream");
                        text.append(str(obj,"delta"));
                        if (text.length() > LIMIT) throw new Failure("response_too_large");
                        snapshot.accept(text.toString());
                        break;
                    case "response.output_item.added":
                    case "response.output_item.done": {
                        JsonObject item=obj.getAsJsonObject("item");
                        if ("reasoning".equals(str(item,"type")) && (type.isEmpty()?fallback:type).endsWith(".done")
                                && !str(item,"encrypted_content").isEmpty()) replay.add(item);
                        if (!"function_call".equals(str(item,"type"))) break;
                        String id=str(item,"call_id");
                        if (id.isEmpty() || id.length()>256) throw new Failure("invalid_stream");
                        if ((type.isEmpty()?fallback:type).endsWith(".added")) { pending.add(id); break; }
                        if (!ids.add(id) || ids.size()>50) throw new Failure("invalid_stream");
                        pending.remove(id);
                        JsonObject call=new JsonObject();
                        for (String key:new String[]{"type","name","call_id","arguments","namespace"})
                            call.addProperty(key,str(item,key));
                        if (str(call,"namespace").isEmpty()) call.addProperty("namespace","telegram");
                        calls.add(call);
                        replay.add(call);
                        break;
                    }
                    case "response.completed":
                        if (!pending.isEmpty()) throw new Failure("stream_interrupted");
                        return;
                    case "response.failed": throw error(obj.getAsJsonObject("response"),0,"response_failed");
                    case "response.incomplete": throw new Failure("response_incomplete");
                    case "error": throw error(obj,0,"response_error");
                }
            } catch (RuntimeException invalid) { throw new Failure("invalid_stream"); }
        }
    }
}
