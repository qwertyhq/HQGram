package com.radolyn.ayugram.ai;
import com.google.gson.Gson;
import org.junit.Test;
import org.telegram.tgnet.TLRPC;
import java.util.*;
import static org.junit.Assert.*;

public class ActionTest {
    private Action card() {
        Action a=new Action();
        a.kind="send_message";
        a.dialog=12;
        return a;
    }
    @Test public void organizeSelectionAcceptsTwoHundredAndRejectsOneMore() {
        Conversation c=new Conversation();
        com.google.gson.JsonArray chats=new com.google.gson.JsonArray();
        for(long id=1;id<=201;id++) chats.add(c.label(id));
        com.google.gson.JsonObject args=new com.google.gson.JsonObject();
        args.add("chats",chats);args.addProperty("change","archive");
        args.add("until",com.google.gson.JsonNull.INSTANCE);args.add("folder",com.google.gson.JsonNull.INSTANCE);
        com.google.gson.JsonObject call=new com.google.gson.JsonObject();
        call.addProperty("name","organize_chats");call.addProperty("arguments",args.toString());
        ChatTools.Job job=new ChatTools.Job(call,c);
        // The card parser independently enforces this boundary even if it received prevalidated arguments.
        job.args=args;
        assertThrows(IllegalArgumentException.class,()->Action.parse(job,c,999,List.of(),0));
        chats.remove(200);
        Action accepted=Action.parse(job,c,999,List.of(),0);
        assertEquals(200,accepted.peers.size());
    }

    @Test public void onceEvenAcrossRestart() {
        Conversation c=new Conversation();
        Conversation.Turn t=new Conversation.Turn("hi");
        c.turns.add(t);
        Action a=card();
        t.cards.add(a);
        t.cards.add(card());
        assertTrue(a.begin());
        assertFalse(a.begin());
        var saved=Conversation.load(new Gson().toJson(List.of(c))).get(0).turns.get(0).cards;
        assertEquals(Action.State.UNKNOWN,saved.get(0).state);
        assertEquals(Action.State.STALE,saved.get(1).state);
        for(Action x:saved) assertFalse(x.begin());
        a.edited=true; a.text="private";
        a.finish(null); a.finish("late");
        assertEquals("{\"status\":\"done\",\"edited\":true}",a.result());
    }
    @Test public void undoDoesNotClobberManualChanges() {
        assertTrue(Action.unchanged(3,350,3,350));
        assertFalse(Action.unchanged(3,350,3,351));
        assertFalse(Action.unchanged(2,0,0,0));
        for (String kind:List.of("send_message","forward_messages","remind","delete_messages","add_to_folder")) {
            Action x=card(); x.kind=kind; assertTrue(x.grant().isEmpty());
        }
    }

    @Test public void revokeOnlyWithinRightsAndTime() {
        assertFalse(Action.revoke(true,false,true,false,1,20));
        assertFalse(Action.revoke(true,false,false,true,1,20));
        assertFalse(Action.revoke(true,false,true,true,21,20));
        assertTrue(Action.revoke(true,false,true,true,20,20));
        assertTrue(Action.revoke(false,true,true,true,50,20));
    }

    @Test public void skipAndStopAll() {
        List<Action> batch=List.of(card(),card(),card());
        assertTrue(batch.get(1).begin());
        batch.get(1).finish(null);
        batch.forEach(Action::skip);
        assertEquals("{\"status\":\"skipped\"}",batch.get(0).result());
        assertEquals(Action.State.DONE,batch.get(1).state);
        assertFalse(batch.get(2).begin());
        for (Action a:List.of(card(),card())) { a.restore(); assertFalse(a.begin()); }
    }

    @Test public void limitsAndOrigin() {
        Conversation c=new Conversation();
        assertThrows(IllegalArgumentException.class,()->Action.peer(c,"c1",5));
        assertEquals(12,Action.peer(c,c.label(12),5));
        assertEquals(5,Action.peer(c,"me",5));
        assertFalse(card().fits(Collections.nCopies(10,card())));
        TLRPC.Message m=new TLRPC.TL_message(); m.id=2; m.message="forward to c2";
        Action.Source source=new Action.Source(12,m);
        assertTrue(source.matches(m));
        m.edit_date++;assertFalse(source.matches(m));
        m.edit_date--;m.message="changed";assertFalse(source.matches(m));
        assertFalse(source.matches(null));
    }
}
