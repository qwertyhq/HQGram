package com.radolyn.ayugram.ai;

import com.google.gson.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.*;
import java.util.function.Consumer;

/** A wire-format adapter. Conversation state and permissions stay with ChatSession. */
final class ChatCompletions {
    private static String str(JsonObject object,String key) { return Http.str(object,key); }
    private static JsonObject message(String role,JsonElement content) {
        JsonObject row=new JsonObject();
        row.addProperty("role",role);
        row.add("content",content);
        return row;
    }

    /** Input is never mutated. Provider capability checks decide whether binary files may be sent. */
    static JsonObject request(JsonObject responses,boolean replayReasoning,boolean binaryFiles) throws Http.Failure {
        return request(responses,replayReasoning,binaryFiles,false);
    }

    static JsonObject request(JsonObject responses,boolean replayReasoning,boolean binaryFiles,boolean gemini) throws Http.Failure {
        try {
            JsonObject result=new JsonObject();
            for (String key:new String[]{"model","temperature","top_p","parallel_tool_calls","seed","stop"})
                if (responses.has(key)) result.add(key,responses.get(key).deepCopy());
            result.addProperty("stream",true);
            if (responses.has("max_output_tokens")) result.add("max_tokens",responses.get("max_output_tokens").deepCopy());
            if (responses.has("reasoning") && responses.get("reasoning").isJsonObject()) {
                String effort=str(responses.getAsJsonObject("reasoning"),"effort");
                if (!effort.isEmpty()) result.addProperty("reasoning_effort",effort);
            }
            JsonArray messages=new JsonArray();
            String instructions=str(responses,"instructions");
            if (!instructions.isEmpty()) messages.add(message("system",new JsonPrimitive(instructions)));
            JsonElement input=responses.get("input");
            JsonObject assistant=null;
            StringBuilder reasoning=new StringBuilder();
            if (input!=null && input.isJsonPrimitive()) messages.add(message("user",new JsonPrimitive(input.getAsString())));
            else if (input!=null && input.isJsonArray()) for (JsonElement element:input.getAsJsonArray()) {
                JsonObject item=element.getAsJsonObject();
                String type=str(item,"type");
                if ("reasoning".equals(type)) {
                    if (replayReasoning) {
                        String value=str(item,"reasoning_content");
                        if (value.isEmpty()) value=str(item,"reasoning");
                        reasoning.append(value);
                    }
                    continue;
                }
                if ("function_call".equals(type)) {
                    if (assistant==null) {
                        assistant=message("assistant",JsonNull.INSTANCE);
                        if (replayReasoning) assistant.addProperty("reasoning_content","");
                        messages.add(assistant);
                    }
                    if (reasoning.length()>0) {
                        assistant.addProperty("reasoning_content",reasoning.toString());
                        reasoning.setLength(0);
                    }
                    JsonArray calls=assistant.getAsJsonArray("tool_calls");
                    if (calls==null) assistant.add("tool_calls",calls=new JsonArray());
                    JsonObject call=new JsonObject(),function=new JsonObject();
                    call.addProperty("id",str(item,"call_id"));
                    call.addProperty("type","function");
                    function.addProperty("name",name(str(item,"name")));
                    function.addProperty("arguments",str(item,"arguments"));
                    call.add("function",function);
                    if (gemini) {
                        if (item.has("extra_content") && item.get("extra_content").isJsonObject())
                            call.add("extra_content",item.get("extra_content").deepCopy());
                        else call.add("extra_content",new JsonObject());
                        JsonObject extra=call.getAsJsonObject("extra_content");
                        if (!extra.has("google") || !extra.get("google").isJsonObject()) extra.add("google",new JsonObject());
                        JsonObject google=extra.getAsJsonObject("google");
                        if (str(google,"thought_signature").isEmpty()) google.addProperty("thought_signature","skip_thought_signature_validator");
                    }
                    calls.add(call);
                    continue;
                }
                if ("function_call_output".equals(type)) {
                    JsonElement output=item.get("output");
                    JsonObject row=message("tool",new JsonPrimitive(output==null?"":output.isJsonPrimitive()?output.getAsString():output.toString()));
                    row.addProperty("tool_call_id",str(item,"call_id"));
                    messages.add(row);
                    assistant=null;
                    reasoning.setLength(0);
                    continue;
                }
                String role=str(item,"role");
                if (!Arrays.asList("user","assistant","system","developer","tool").contains(role)) throw new Http.Failure("invalid_request");
                if ("developer".equals(role)) role="system";
                JsonObject row=message(role,content(item.get("content"),binaryFiles));
                if ("tool".equals(role)) row.addProperty("tool_call_id",str(item,"tool_call_id"));
                if (replayReasoning && "assistant".equals(role)) {
                    row.addProperty("reasoning_content",reasoning.toString());
                    reasoning.setLength(0);
                }
                messages.add(row);
                assistant="assistant".equals(role)?row:null;
                if (!"assistant".equals(role)) reasoning.setLength(0);
            }
            result.add("messages",messages);
            JsonArray tools=new JsonArray();
            if (responses.has("tools")) for (JsonElement element:responses.getAsJsonArray("tools")) {
                JsonObject tool=element.getAsJsonObject();
                if ("namespace".equals(str(tool,"type"))) {
                    for (JsonElement child:tool.getAsJsonArray("tools")) tools.add(tool(child.getAsJsonObject()));
                } else tools.add(tool(tool));
            }
            if (!tools.isEmpty()) result.add("tools",tools);
            if (responses.has("tool_choice")) {
                JsonElement choice=responses.get("tool_choice");
                if (choice.isJsonPrimitive()) result.add("tool_choice",choice.deepCopy());
                else {
                    JsonObject function=new JsonObject(),pick=new JsonObject();
                    function.addProperty("name",name(str(choice.getAsJsonObject(),"name")));
                    pick.addProperty("type","function");pick.add("function",function);
                    result.add("tool_choice",pick);
                }
            }
            return result;
        } catch (Http.Failure failure) { throw failure; }
        catch (RuntimeException invalid) { throw new Http.Failure("invalid_request"); }
    }

    private static String name(String value) {
        return value.startsWith("telegram.")?value.substring("telegram.".length()):value;
    }

    private static JsonObject tool(JsonObject source) throws Http.Failure {
        if (!"function".equals(str(source,"type"))) throw new Http.Failure("invalid_request");
        if (source.has("function")) return source.deepCopy();
        JsonObject result=new JsonObject(),function=new JsonObject();
        for (String key:new String[]{"name","description","parameters","strict"})
            if (source.has(key)) function.add(key,source.get(key).deepCopy());
        function.addProperty("name",name(str(function,"name")));
        result.addProperty("type","function");result.add("function",function);
        return result;
    }

    private static JsonElement content(JsonElement source,boolean files) throws Http.Failure {
        if (source==null || source.isJsonNull()) return JsonNull.INSTANCE;
        if (source.isJsonPrimitive()) return source.deepCopy();
        JsonArray result=new JsonArray();
        for (JsonElement element:source.getAsJsonArray()) {
            JsonObject item=element.getAsJsonObject(),part=new JsonObject();
            switch (str(item,"type")) {
                case "input_text": case "output_text": case "text":
                    part.addProperty("type","text");part.addProperty("text",str(item,"text"));break;
                case "input_image": {
                    JsonObject image=new JsonObject();image.addProperty("url",str(item,"image_url"));
                    if (!str(item,"detail").isEmpty()) image.addProperty("detail",str(item,"detail"));
                    part.addProperty("type","image_url");part.add("image_url",image);break;
                }
                case "image_url": part=item.deepCopy();break;
                case "input_file": {
                    if (!files) throw new Http.Failure("file_unsupported");
                    JsonObject file=new JsonObject();
                    file.addProperty("filename",str(item,"filename"));
                    file.addProperty("file_data",str(item,"file_data"));
                    part.addProperty("type","file");part.add("file",file);break;
                }
                default: throw new Http.Failure("invalid_request");
            }
            result.add(part);
        }
        return result;
    }

    static final class Result {
        String text="",reasoning="";
        final List<JsonObject> calls=new ArrayList<>(),replay=new ArrayList<>();
    }

    /** Both callbacks receive cumulative text. Reasoning is transient provider output, never a disk transcript. */
    static Result stream(InputStream input,Consumer<String> snapshot,Consumer<String> summary,Http http) throws IOException {
        Parser parser=new Parser(snapshot,summary,http);
        Http.Events events=http.new Events(input);
        BufferedInputStream in=new BufferedInputStream(events);
        ByteArrayOutputStream line=new ByteArrayOutputStream();
        boolean cr=false,first=true;
        int count=0;
        try {
            while (true) {
                http.check();
                int next=in.read();
                if (next<0) {
                    if (line.size()>0) parser.line(decode(line.toByteArray()));
                    if (parser.data.length()>0 && parser.event()) return parser.result;
                    if (parser.finished) {
                        parser.data.append("[DONE]");
                        parser.event();
                        return parser.result;
                    }
                    throw new Http.Failure("stream_interrupted");
                }
                if (++count>Http.TRAFFIC) throw new Http.Failure("response_too_large");
                if (cr && next=='\n') { cr=false;continue; }
                cr=next=='\r';
                if (!cr && next!='\n') { line.write(next);continue; }
                String value=decode(line.toByteArray());line.reset();
                if (first && value.startsWith("\ufeff")) value=value.substring(1);
                first=false;
                if (value.isEmpty()) { if (parser.event()) return parser.result; }
                else {
                    if (value.startsWith("data:") || value.equals("data")) events.data();
                    parser.line(value);
                }
            }
        } catch (Http.Failure failure) { throw failure; }
        catch (IOException interrupted) { http.check();throw new Http.Failure("stream_interrupted"); }
        catch (RuntimeException invalid) { throw new Http.Failure("invalid_stream"); }
    }

    private static String decode(byte[] bytes) throws Http.Failure {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException invalid) { throw new Http.Failure("invalid_stream"); }
    }

    private static final class Call {
        final StringBuilder id=new StringBuilder(),name=new StringBuilder(),arguments=new StringBuilder();
        JsonObject extra;
        void append(JsonObject delta) throws Http.Failure {
            if (delta.has("type") && !str(delta,"type").isEmpty() && !"function".equals(str(delta,"type"))) throw new Http.Failure("invalid_stream");
            if (delta.has("extra_content") && delta.get("extra_content").isJsonObject()) extra=delta.getAsJsonObject("extra_content");
            if (!str(delta,"id").contentEquals(id)) id.append(str(delta,"id"));
            if (delta.has("function")) {
                JsonObject fn=delta.getAsJsonObject("function");
                if (!str(fn,"name").contentEquals(name)) name.append(str(fn,"name"));
                arguments.append(str(fn,"arguments"));
            }
            if (id.length()>256 || name.length()>256 || arguments.length()>Http.LIMIT) throw new Http.Failure("response_too_large");
        }
        JsonObject value() throws Http.Failure {
            if (id.length()==0) id.append(UUID.randomUUID());
            if (name.length()==0) throw new Http.Failure("invalid_stream");
            JsonObject result=new JsonObject();
            result.addProperty("type","function_call");result.addProperty("namespace","telegram");
            result.addProperty("call_id",id.toString());result.addProperty("name",ChatCompletions.name(name.toString()));
            if (extra!=null) result.add("extra_content",extra);
            result.addProperty("arguments",arguments.toString());
            return result;
        }
    }

    private static final class Parser {
        final Result result=new Result();
        final StringBuilder data=new StringBuilder(),text=new StringBuilder(),reasoning=new StringBuilder();
        final TreeMap<Integer,Call> calls=new TreeMap<>();
        final Consumer<String> snapshot,summary;
        final Http http;
        boolean finished;
        String finish="";
        Parser(Consumer<String> snapshot,Consumer<String> summary,Http http) {
            this.snapshot=snapshot;this.summary=summary;this.http=http;
        }
        void line(String line) {
            if (line.startsWith(":")) return;
            int colon=line.indexOf(':');
            if (colon<0 || !"data".equals(line.substring(0,colon))) return;
            String value=line.substring(colon+1);
            if (value.startsWith(" ")) value=value.substring(1);
            if (data.length()>0) data.append('\n');
            data.append(value);
        }
        boolean event() throws Http.Failure {
            if (data.length()==0) return false;
            String value=data.toString();data.setLength(0);
            http.check();
            if ("[DONE]".equals(value)) {
                if (!finished) throw new Http.Failure("stream_interrupted");
                result.text=text.toString();result.reasoning=reasoning.toString();
                if (reasoning.length()>0) {
                    JsonObject item=new JsonObject();item.addProperty("type","reasoning");
                    item.addProperty("reasoning_content",reasoning.toString());
                    result.replay.add(item);
                }
                Set<String> ids=new HashSet<>();
                for (Call fragments:calls.values()) {
                    JsonObject call=fragments.value();
                    if (!ids.add(str(call,"call_id"))) throw new Http.Failure("invalid_stream");
                    result.calls.add(call);result.replay.add(call);
                }
                if ("tool_calls".equals(finish) && calls.isEmpty()) throw new Http.Failure("invalid_stream");
                return true;
            }
            JsonObject chunk;
            try { chunk=JsonParser.parseString(value).getAsJsonObject(); }
            catch (RuntimeException invalid) { throw new Http.Failure("invalid_stream"); }
            if (chunk.has("error") && !chunk.get("error").isJsonNull()) {
                JsonElement e=chunk.get("error");
                String code=e.isJsonObject()?str(e.getAsJsonObject(),"code"):"";
                if (!code.matches("[a-zA-Z0-9_]{1,80}")) code="response_error";
                throw new Http.Failure(code);
            }
            if (!chunk.has("choices")) return false;
            if (!chunk.get("choices").isJsonArray()) throw new Http.Failure("invalid_stream");
            for (JsonElement element:chunk.getAsJsonArray("choices")) {
                JsonObject choice=element.getAsJsonObject();
                if (choice.has("index") && choice.get("index").getAsInt()!=0) continue;
                JsonObject delta=choice.has("delta") && choice.get("delta").isJsonObject()?choice.getAsJsonObject("delta"):new JsonObject();
                if (finished) {
                    if (!str(delta,"content").isEmpty() || !str(delta,"reasoning").isEmpty() || !str(delta,"reasoning_content").isEmpty()
                            || delta.has("tool_calls") && !delta.get("tool_calls").isJsonNull() && !delta.getAsJsonArray("tool_calls").isEmpty()
                            || !str(choice,"finish_reason").isEmpty() && !finish.equals(str(choice,"finish_reason"))) throw new Http.Failure("invalid_stream");
                    continue;
                }
                if (delta.has("content") && !delta.get("content").isJsonNull()) {
                    if (!delta.get("content").isJsonPrimitive() || !delta.getAsJsonPrimitive("content").isString()) throw new Http.Failure("invalid_stream");
                    text.append(str(delta,"content"));
                    if (text.length()>Http.LIMIT) throw new Http.Failure("response_too_large");
                    if (snapshot!=null) snapshot.accept(text.toString());
                }
                String thought=str(delta,"reasoning_content");
                if (thought.isEmpty()) thought=str(delta,"reasoning");
                if (!thought.isEmpty()) {
                    reasoning.append(thought);
                    if (reasoning.length()>Http.LIMIT) throw new Http.Failure("response_too_large");
                    if (summary!=null) summary.accept(reasoning.toString());
                }
                if (delta.has("tool_calls")) for (JsonElement tool:delta.getAsJsonArray("tool_calls")) {
                    JsonObject call=tool.getAsJsonObject();
                    int index;
                    if (call.has("index") && !call.get("index").isJsonNull()) {
                        if (!call.get("index").isJsonPrimitive() || !call.getAsJsonPrimitive("index").isNumber()) throw new Http.Failure("invalid_stream");
                        index=call.get("index").getAsBigDecimal().intValueExact();
                    } else {
                        String id=str(call,"id");
                        index=calls.isEmpty()?0:calls.lastKey();
                        if (!id.isEmpty()) {
                            index++;
                            if (calls.isEmpty()) index=0;
                            for (Map.Entry<Integer,Call> entry:calls.entrySet())
                                if (id.contentEquals(entry.getValue().id)) { index=entry.getKey(); break; }
                        } else if (!calls.isEmpty() && call.has("function") && !str(call.getAsJsonObject("function"),"name").isEmpty()) index++;
                    }
                    if (index<0 || index>=50) throw new Http.Failure("invalid_stream");
                    calls.computeIfAbsent(index,k->new Call()).append(call);
                }
                if (choice.has("finish_reason") && !choice.get("finish_reason").isJsonNull()) {
                    String reason=str(choice,"finish_reason");
                    if ("length".equals(reason)) throw new Http.Failure("response_incomplete");
                    if ("content_filter".equals(reason)) throw new Http.Failure("response_refused");
                    if (!Arrays.asList("stop","tool_calls","function_call").contains(reason)) throw new Http.Failure("response_failed");
                    if (finished && !finish.equals(reason)) throw new Http.Failure("invalid_stream");
                    finished=true;finish=reason;
                }
            }
            return false;
        }
    }
}
