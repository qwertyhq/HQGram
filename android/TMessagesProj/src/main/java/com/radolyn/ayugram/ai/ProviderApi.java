package com.radolyn.ayugram.ai;

import com.google.gson.*;
import java.util.*;
import java.io.*;
import java.util.function.Consumer;
import static com.radolyn.ayugram.ai.Http.str;

final class ProviderApi {
    final Http http;
    final Provider provider;
    final ProviderTransport connection;
    static final class Ability {
        int context;
        Boolean tools,image,files,reasoning;
    }
    static final Map<String,Ability> abilities=new java.util.concurrent.ConcurrentHashMap<>();

    ProviderApi(Http http) throws IOException {
        this.http=http;
        provider=http.provider;
        connection=new ProviderTransport(provider.base,provider.local());
        connection.beforeSend=http::verifySend;
    }

    private interface Body<T> { T read(InputStream input) throws IOException; }

    private <T> T call(String path,JsonObject body,Body<T> read) throws IOException {
        for (int attempt=0;;attempt++) {
            http.check();
            final int[] wait={0};
            try {
                return connection.execute(body==null?"GET":"POST",path,body==null?null:body.toString(),provider.key,(status,retry,input)->{
                    if (status<200 || status>=300) {
                        wait[0]=retry;
                        if (status==400) {
                            ByteArrayOutputStream error=new ByteArrayOutputStream();
                            byte[] chunk=new byte[1024];
                            for (int n;error.size()<8192 && (n=input.read(chunk))!=-1;) error.write(chunk,0,n);
                            if (ReadTools.contextError(error.toString("UTF-8")))
                                throw new Http.Failure("context_length_exceeded",status);
                        }
                        Http.Failure failure=new Http.Failure("provider",status);
                        failure.retryAfter=retry;
                        throw failure;
                    }
                    return read.read(input);
                });
            } catch (Http.Failure e) {
                if (attempt!=0 || e.status!=429 || wait[0]<1 || wait[0]>10) throw e;
                for (int i=0;i<wait[0]*10;i++) {
                    http.check();
                    try { Thread.sleep(100); } catch (InterruptedException stopped) { throw new Http.Failure("cancelled"); }
                }
            }
        }
    }

    JsonObject json(String path,JsonObject data) throws IOException {
        return call(path,data,in->{
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            byte[] chunk=new byte[8192];
            for (int n;(n=in.read(chunk))!=-1;) {
                http.check();
                if (bytes.size()+n>Http.TRAFFIC) throw new Http.Failure("response_too_large");
                bytes.write(chunk,0,n);
            }
            try { return Http.json(bytes.toByteArray()); }
            catch (RuntimeException bad) { throw new Http.Failure("invalid_response"); }
        });
    }

    Map<String,String> models() throws IOException {
        JsonArray rows=json("models",null).getAsJsonArray("data");
        Map<String,String> result=new LinkedHashMap<>();
        if (rows!=null) for (JsonElement element:rows) {
            if (!element.isJsonObject()) continue;
            JsonObject m=element.getAsJsonObject();
            String id=str(m,"id"),name=str(m,"name");
            if (id.isEmpty() || id.length()>256 || !id.equals(Conversation.text(id))) continue;
            result.put(id,name.isEmpty()?id:name);
            String key=http.modelKey(id);
            http.levels(m,key);
            Ability info=abilities.computeIfAbsent(key,k->new Ability());
            if (m.has("context_length") && m.get("context_length").isJsonPrimitive()) info.context=m.get("context_length").getAsInt();
            if (m.has("supported_parameters") && m.get("supported_parameters").isJsonArray()) {
                JsonArray values=m.getAsJsonArray("supported_parameters");
                info.tools=values.contains(new JsonPrimitive("tools"));
                info.reasoning=values.contains(new JsonPrimitive("reasoning"));
            }
            if (m.has("architecture") && m.get("architecture").isJsonObject()) {
                JsonArray types=m.getAsJsonObject("architecture").getAsJsonArray("input_modalities");
                if (types!=null) {
                    info.image=types.contains(new JsonPrimitive("image"));
                    info.files=types.contains(new JsonPrimitive("file"));
                }
            }
            if (provider.responses()) { info.files=true; info.image=true; }
            if ("Anthropic".equals(provider.kind)) { info.files=false; info.image=true; }
            if (!Http.levels.get(key).isEmpty() && !Http.guessed.contains(key)) info.reasoning=true;
        }
        if (result.isEmpty()) throw new Http.Failure("no_models");
        return result;
    }

    int context(String model) {
        Ability info=abilities.computeIfAbsent(http.modelKey(model),k->new Ability());
        if (!provider.local()) return info.context;
        if (info.context>0) return info.context;
        try {
            for (JsonElement item:json("/api/ps",null).getAsJsonArray("models")) {
                JsonObject m=item.getAsJsonObject();
                if (model.equals(str(m,"name")) || model.equals(str(m,"model")))
                    info.context=m.get("context_length").getAsInt();
            }
        } catch (IOException|RuntimeException ignored) {}
        if (info.context<=0) try {
            JsonObject request=new JsonObject(); request.addProperty("model",model);
            JsonObject fields=json("/api/show",request).getAsJsonObject("model_info");
            for (String key:fields.keySet()) if (key.endsWith(".context_length")) info.context=fields.get(key).getAsInt();
        } catch (IOException|RuntimeException ignored) {}
        if (info.context<=0) info.context=8000;
        return info.context;
    }

    List<JsonObject> chat(JsonObject body,Consumer<String> snapshot) throws IOException {
        boolean replay="DeepSeek".equals(provider.kind);
        Ability info=abilities.computeIfAbsent(http.modelKey(str(body,"model")),k->new Ability());
        JsonObject request=ChatCompletions.request(body,replay,Boolean.TRUE.equals(info.files),"Google Gemini".equals(provider.kind));
        if ("OpenRouter".equals(provider.kind) && provider.deny) {
            JsonObject privacy=new JsonObject();
            privacy.addProperty("data_collection","deny");
            request.add("provider",privacy);
        }
        if ("Anthropic".equals(provider.kind)) {
            request.remove("max_tokens");
            request.remove("reasoning_effort");
            if (request.has("tools")) request.addProperty("tool_choice","auto");
        }
        ChatCompletions.Result result=call("chat/completions",request,in->ChatCompletions.stream(in,snapshot,
                text->{ if (http.summary!=null) http.summary.accept(text); },http));
        http.replay.addAll(result.replay);
        return result.calls;
    }

    void responses(JsonObject body,Consumer<String> snapshot) throws IOException {
        call("responses",body,in->{ http.stream(in,snapshot); return null; });
    }
}
