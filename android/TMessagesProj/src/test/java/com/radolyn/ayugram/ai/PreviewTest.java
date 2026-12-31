package com.radolyn.ayugram.ai;

import com.google.gson.*;
import java.util.*;
import java.util.function.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class PreviewTest {
    private static JsonObject page(int chats,int skip,int limit,boolean complete) {
        Preview.Page page=new Preview.Page(skip,limit);
        for (int i=5;i<chats;i++) {
            int id=i;
            page.add(()->{ JsonObject row=new JsonObject(); row.addProperty("title","chat "+id); return row; });
        }
        return page.result(complete);
    }

    @Test public void aPageKeepsItsRowsAndCountsTheRest() {
        JsonObject first=page(355,0,200,true);
        assertEquals(350,first.get("total").getAsInt());
        assertEquals(200,first.getAsJsonArray("chats").size());
        assertEquals("chat 5",first.getAsJsonArray("chats").get(0).getAsJsonObject().get("title").getAsString());
        assertTrue(first.get("more").getAsBoolean());
        JsonObject end=page(355,200,200,false);
        assertEquals(150,end.getAsJsonArray("chats").size());
        assertEquals("chat 205",end.getAsJsonArray("chats").get(0).getAsJsonObject().get("title").getAsString());
        assertFalse(end.get("more").getAsBoolean());
        assertFalse(end.get("complete").getAsBoolean());
        assertEquals(0,page(0,0,200,true).get("total").getAsInt());
        assertThrows(IllegalArgumentException.class,()->new Preview.Page(0,201));
    }

    @Test public void rowsOutsideThePageAreNotMade() {
        Preview.Page page=new Preview.Page(1,1);
        int[] made={0};
        for (int i=0;i<10;i++) page.add(()->{ made[0]++; return new JsonObject(); });
        assertEquals(1,made[0]);
        assertEquals(10,page.result(true).get("total").getAsInt());
    }

    @Test public void clippingPreservesUnicodeAndRemovesInvisibleMarks() {
        String emoji="\ud83d\ude42";
        String text=Preview.text("\u202e"+emoji.repeat(201)+"\u0000");
        assertEquals(200,text.codePointCount(0,text.length()));
        assertEquals(emoji.repeat(200),text);
        assertEquals("@anna, mail@example.com",Preview.text("@anna, mail@example.com"));
    }

    @Test public void onlyJoinedPublicBroadcastChannelsQualify() {
        assertTrue(Preview.publicChannel(true,true,true,true));
        assertFalse(Preview.publicChannel(false,true,true,true));
        assertFalse(Preview.publicChannel(true,false,true,true));
        assertFalse(Preview.publicChannel(true,true,false,true));
        assertFalse(Preview.publicChannel(true,true,true,false));
    }

    @Test public void noMoreThanFourRequestsAndCancellationStopsTheQueue() {
        List<Integer> ids=new ArrayList<>();for(int i=0;i<50;i++)ids.add(i);
        Map<Integer,Consumer<String>> requests=new LinkedHashMap<>();
        List<Map<Integer,String>> finished=new ArrayList<>();
        Preview.Batch<Integer,String> batch=new Preview.Batch<>(ids,(id,callback)->requests.put(id,callback),finished::add);
        batch.start();
        assertEquals(4,requests.size());
        requests.remove(1).accept("first");
        assertEquals(4,requests.size());
        batch.cancel();
        for(Consumer<String> callback:new ArrayList<>(requests.values()))callback.accept("late");
        assertTrue(finished.isEmpty());
        assertEquals(4,requests.size());
    }

    @Test public void synchronousAndDuplicateCallbacksCompleteOnceInInputOrder() {
        List<Map<Integer,String>> finished=new ArrayList<>();
        Preview.Batch<Integer,String> batch=new Preview.Batch<>(Arrays.asList(3,1,2),(id,callback)->{
            callback.accept("v"+id);callback.accept("duplicate");
        },finished::add);
        batch.start();
        assertEquals(1,finished.size());
        assertEquals(Arrays.asList(3,1,2),new ArrayList<>(finished.get(0).keySet()));
        assertEquals("v3",finished.get(0).get(3));
    }
}
