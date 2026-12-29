package com.radolyn.ayugram.ai;

import com.google.gson.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Everything the description of a tool allows has to be accepted, or the model gets stuck on a correct call. */
public class ToolArgumentsTest {
    private static JsonElement sample(JsonObject field,boolean most) {
        String type=field.get("type").toString();
        if (!most && type.contains("null")) return JsonNull.INSTANCE;
        if (type.contains("array")) {
            JsonArray list=new JsonArray();
            int size=field.has("minItems")?field.get("minItems").getAsInt():0;
            if (most) size=Math.max(size,1);
            for (int i=0;i<size;i++) list.add(sample(field.getAsJsonObject("items"),most));
            return list;
        }
        if (type.contains("object")) {
            JsonObject row=new JsonObject(), fields=field.getAsJsonObject("properties");
            for (String key:fields.keySet()) row.add(key,sample(fields.getAsJsonObject(key),most));
            return row;
        }
        if (type.contains("boolean")) return new JsonPrimitive(most);
        if (type.contains("integer")) return new JsonPrimitive(field.has(most?"maximum":"minimum")?field.get(most?"maximum":"minimum").getAsInt():1);
        if (field.has("enum")) for (JsonElement value:field.getAsJsonArray("enum")) if (!value.isJsonNull()) return value;
        return new JsonPrimitive("a");
    }

    private static JsonObject call(String name,JsonObject args) {
        JsonObject call=new JsonObject();
        call.addProperty("namespace","telegram");
        call.addProperty("name",name);
        call.addProperty("arguments",args.toString());
        return call;
    }

    @Test public void describedLimitsAreAccepted() {
        int count=0;
        for (JsonElement tool:ReadTools.tools(false).get(0).getAsJsonObject().getAsJsonArray("tools")) {
            JsonObject f=tool.getAsJsonObject();
            for (boolean most:new boolean[]{false,true}) {
                JsonObject args=sample(f.getAsJsonObject("parameters"),most).getAsJsonObject();
                assertEquals(args,ReadTools.args(call(Http.str(f,"name"),args)));
            }
            count++;
        }
        assertTrue(count>15);
    }

    @Test public void firstPageOfChatsIsPageZero() {
        JsonObject args=JsonParser.parseString("{query:null,kinds:null,folder:null,unread_only:false,active_since:null,limit:200,skip:0}").getAsJsonObject();
        assertEquals(0,ReadTools.args(call("find_chats",args)).get("skip").getAsInt());
        for (String bad:new String[]{"skip:-1","limit:0","limit:201"}) {
            JsonObject copy=args.deepCopy();
            copy.addProperty(bad.split(":")[0],Integer.parseInt(bad.split(":")[1]));
            assertThrows(bad,IllegalArgumentException.class,()->ReadTools.args(call("find_chats",copy)));
        }
    }
}
