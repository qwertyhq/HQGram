package com.radolyn.ayugram.ai;
import com.google.gson.*;
import java.util.*;
import java.io.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class ProviderTest {
    @Test public void unreadableVaultCannotBeOverwritten() throws Exception {
        boolean[] offline={true};
        AssistantTest.Memory store=new AssistantTest.Memory() {
            @Override public JsonObject load() { return offline[0]?null:super.load(); }
        };
        store.saved.addProperty("chat_44","keep");
        Account account=new Account(store);
        assertTrue(account.unreadable());
        assertFalse(account.retryLoad());
        assertThrows(Http.Failure.class,()->account.set("model","new"));
        assertThrows(Http.Failure.class,()->account.resetPermissions(0));
        offline[0]=false;
        assertTrue(account.retryLoad());
        assertFalse(account.unreadable());
        assertEquals("keep",account.get("chat_44"));
        account.set("model","new");
        assertEquals("keep",store.saved.get("chat_44").getAsString());
    }

    @Test public void keysAndConsentAreBoundToOneOrigin() throws Exception {
        Account account=new Account(new AssistantTest.Memory());
        Provider a=Provider.create("OpenRouter","","http://ignored","sample-12345");
        assertEquals("https://openrouter.ai/api/v1/",a.base);
        assertTrue(a.deny);
        assertFalse(a.masked().contains("12345"));
        assertTrue(a.masked().endsWith("2345"));
        account.set("permissions","subscription");
        account.set("chat_44","private");
        account.selectProvider(a);
        assertEquals("",account.get("permissions"));
        assertEquals("",account.get("chat_44"));
        account.set("permissions","first");
        account.set("chat_44","first story");
        account.choose("same","high");
        Http pending=account.request();
        assertEquals(a.key,account.token(pending));
        Provider b=Provider.create("local","","http://192.168.1.10:11434","never-used");
        assertEquals("",b.key);
        assertEquals("http://192.168.1.10:11434/v1/",b.base);
        account.selectProvider(b);
        assertThrows(Http.Failure.class,()->account.token(pending));
        assertEquals("",account.get("permissions"));
        assertEquals("",account.get("chat_44"));
        assertEquals("",account.effort("same"));
        account.selectProvider(a);
        assertEquals("first story",account.get("chat_44"));
        assertEquals("first",account.get("permissions"));
        a.base="https://elsewhere.invalid/";
        assertThrows(Http.Failure.class,()->account.selectProvider(a));
        account.removeProvider(a,true);
        assertEquals("private",account.get("chat_44"));
        assertEquals("subscription",account.get("permissions"));
        assertEquals(1,account.providers().size());
    }

    @Test public void fullAccessIsOptInAndClearedOnSwitchAndReset() throws Exception {
        AssistantTest.Memory store=new AssistantTest.Memory();
        Account account=new Account(store);
        Provider a=Provider.create("local","","http://192.168.1.10:11434","");
        account.selectProvider(a);
        assertFalse(account.fullAccess(44));
        account.fullAccess(44,true);
        assertTrue(new Account(store).fullAccess(44));
        assertFalse(account.fullAccess(55));
        account.set("permissions","|44/91||44/s-3||55/88||55/s-4|");
        account.set("news_44","yes");
        account.set("news_55","yes");
        account.resetPermissions(44);
        assertEquals("",account.get("news_44"));
        assertEquals("yes",account.get("news_55"));
        assertEquals("|55/88||55/s-4|",account.get("permissions"));
        assertFalse(account.fullAccess(44));
        account.fullAccess(44,true);
        account.selectProvider(null);
        account.selectProvider(a);
        assertFalse(account.fullAccess(44));
        account.fullAccess(55,true);
        account.resetPermissions(0);
        assertFalse(account.fullAccess(55));
        assertEquals("",account.get("permissions"));
        assertEquals("",account.get("news_55"));
        // Another provider is another recipient, so the question is asked again.
        account.set("news_44","yes");
        account.selectProvider(null);
        assertEquals("",account.get("news_44"));
    }

    @Test public void revokeAlsoClearsSavedConversationsAndAutomaticActionsOnlyForThatOwner() throws Exception {
        AssistantTest.Memory store=new AssistantTest.Memory();
        Account account=new Account(store);
        account.set("refresh_token","keep");
        account.set("access_token","active");
        account.set("subject","person");
        account.set("auto_44_mute","yes");
        account.selectProvider(Provider.create("local","","http://192.168.1.10:11434",""));
        Conversation chat=new Conversation();
        chat.global=chat.news=true;
        chat.newsClosed=true;
        chat.granted.add(17L);
        chat.scheduledGranted.add(18L);
        chat.attached.add(19L);
        chat.topics.put(19L,5);
        chat.turns.add(new Conversation.Turn("keep"));
        for (long owner:new long[]{44,441}) {
            account.set("auto_"+owner+"_mute","yes");
            account.set("channels_"+owner,"yes");
            account.set("chat_"+owner,new Gson().toJson(List.of(chat)));
        }
        account.fullAccess(441,true);
        account.resetPermissions(44);
        Account saved=new Account(store);
        assertTrue(saved.fullAccess(441));
        assertEquals("",saved.get("auto_44_mute"));
        assertEquals("",saved.get("channels_44"));
        Conversation reset=Conversation.load(saved.get("chat_44")).get(0);
        assertFalse(reset.allows(17,false));
        assertTrue(reset.scheduledGranted.isEmpty());
        assertFalse(reset.allows(19,false));
        assertTrue(reset.topics.isEmpty());
        assertFalse(reset.global || reset.news);
        assertNull(reset.newsClosed);
        assertEquals("keep",reset.turns.get(0).question);
        assertEquals("yes",saved.get("auto_441_mute"));
        assertEquals("yes",saved.get("channels_441"));
        assertTrue(Conversation.load(saved.get("chat_441")).get(0).allows(17,false));
        assertTrue(Conversation.load(saved.get("chat_441")).get(0).scheduledGranted.contains(18L));
        saved.resetPermissions(0);
        assertEquals("",saved.get("auto_441_mute"));
        assertEquals("",saved.get("channels_441"));
        assertFalse(Conversation.load(saved.get("chat_441")).get(0).allows(17,false));
        saved.selectProvider(null);
        assertTrue(saved.signedIn());
        assertEquals("person",saved.identity());
        assertEquals("yes",saved.get("auto_44_mute"));
        assertEquals("keep",saved.get("refresh_token"));
    }

    @Test public void noCredentialsInUrlOrHeader() {
        for (String base:List.of("ftp://a","https://user@a","https://a/?token=xx","http://a/#x","https://a/../../b"))
            assertThrows(IOException.class,()->Provider.create("custom","Test",base,"example"));
        assertThrows(IOException.class,()->Provider.create("OpenAI","","","abc\r\nAuthorization: other"));
    }
}
