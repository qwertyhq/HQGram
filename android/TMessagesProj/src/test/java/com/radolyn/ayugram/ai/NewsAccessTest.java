package com.radolyn.ayugram.ai;

import com.google.gson.Gson;
import java.util.*;
import org.junit.*;
import static org.junit.Assert.*;

public class NewsAccessTest {
    private final AssistantTest.Memory store=new AssistantTest.Memory();
    private final Account account=new Account(store);
    private final Conversation chat=new Conversation(),other=new Conversation();
    private Provider provider;

    @Before public void provider() throws Exception {
        provider=Provider.create("local","","http://192.168.1.10:11434","");
        account.selectProvider(provider);
    }

    private NewsAccess access(Conversation c) { return new NewsAccess(new Account(store),44,c); }
    /** open: a public channel, closed: a private one, single: a private one allowed on its own. */
    private void reads(Conversation c,boolean open,boolean closed) {
        assertEquals(open,access(c).reads(true,false));
        assertEquals(closed,access(c).reads(false,false));
        assertTrue(access(c).reads(false,true));
    }
    private void allow(Boolean tab,Boolean closed,boolean remember) throws Exception { new NewsAccess(account,44,chat).allow(tab,closed,remember); }

    @Test public void nothingIsReadBeforeTheAnswer() {
        assertFalse(access(chat).tab());
        assertNull(access(chat).closed());
        assertTrue(access(chat).both());
        reads(chat,false,false);
    }

    @Test public void questionAboutTheTabForThisConversation() throws Exception {
        allow(true,true,false);
        reads(chat,true,true);
        reads(other,false,false);
        assertNull(access(chat).remembered());
        allow(true,false,false);
        reads(chat,true,false);
        assertEquals(Boolean.FALSE,access(chat).closed());
        reads(other,false,false);
        assertNull(access(other).closed());
    }

    @Test public void questionAboutTheTabForGood() throws Exception {
        allow(true,true,true);
        reads(chat,true,true);
        reads(other,true,true);
        assertFalse("the question has only Allow and No now",access(chat).both());
        allow(true,false,true);
        reads(chat,true,false);
        reads(other,true,false);
        assertEquals("no",account.get("news_closed_44"));
        assertFalse(access(other).both());
        // Another account of the same phone is asked on its own.
        assertNull(new NewsAccess(account,55,other).closed());
        assertFalse(new NewsAccess(account,55,other).tab());
    }

    @Test public void allowKeepsTheEarlierAnswerAboutPrivateChannels() throws Exception {
        account.set("news_closed_44","no");
        allow(true,null,false);
        reads(chat,true,false);
        account.set("news_closed_44","yes");
        allow(true,null,true);
        reads(other,true,true);
    }

    @Test public void questionAboutPrivateChannels() throws Exception {
        account.set("news_44","yes");
        assertNull(access(chat).closed());
        reads(chat,true,false);
        allow(null,true,false);
        reads(chat,true,true);
        assertNull(access(other).closed());
        allow(null,false,false);
        reads(chat,true,false);
        assertNull(access(other).closed());
        allow(null,true,true);
        reads(chat,true,true);
        reads(other,true,true);
        allow(null,false,true);
        reads(chat,true,false);
        reads(other,true,false);
    }

    @Test public void answerAboutPrivateChannelsNeverAllowsTheTab() throws Exception {
        // The tab was revoked while the second question was open.
        allow(null,true,true);
        assertFalse(access(chat).tab());
        reads(chat,false,false);
        assertEquals("",account.get("news_44"));
    }

    @Test public void allPublicChannelsDoNotIncludePrivateOnes() throws Exception {
        account.set("channels_44","yes");
        assertTrue(access(chat).tab());
        reads(chat,true,false);
        assertNull(access(chat).closed());
    }

    @Test public void allChatsIncludePrivateChannels() throws Exception {
        allow(true,false,false);
        account.fullAccess(44,true);
        reads(chat,true,true);
        assertFalse(access(chat).both());
        account.fullAccess(44,false);
        reads(chat,true,false);
    }

    @Test public void switchInPermissionsAndItsRevocation() throws Exception {
        account.set("news_44","yes");
        chat.newsClosed=false;
        List<Conversation> history=List.of(chat,other);
        new NewsAccess(account,44,chat).closed(true,history);
        assertEquals("yes",account.get("news_closed_44"));
        reads(chat,true,true);
        reads(other,true,true);
        other.newsClosed=true;
        new NewsAccess(account,44,chat).closed(false,history);
        for (Conversation c:history) {
            reads(c,true,false);
            assertNull("asks again",access(c).closed());
        }
        // Turning off the tab closes everything, whatever was decided about private channels.
        new NewsAccess(account,44,chat).closed(true,history);
        account.set("news_44",null);
        reads(chat,false,false);
    }

    @Test public void anotherServiceAsksAgain() throws Exception {
        allow(true,true,true);
        account.selectProvider(null);
        assertEquals("",account.get("news_44"));
        assertEquals("",account.get("news_closed_44"));
        account.selectProvider(provider);
        reads(other,true,true);
        account.resetPermissions(44);
        assertNull(access(other).closed());
        allow(true,false,true);
        account.resetPermissions(0);
        assertNull(access(other).closed());
        allow(true,true,true);
        account.removeProvider(provider,false);
        account.selectProvider(provider);
        assertNull(access(other).closed());
    }

    @Test public void conversationSavedEarlierIsNotDecided() {
        Conversation old=Conversation.load("[{\"turns\":[],\"news\":true}]").get(0);
        assertTrue(old.news);
        assertNull(old.newsClosed);
        for (Boolean value:Arrays.asList(true,false,null)) {
            chat.newsClosed=value;
            assertEquals(value,Conversation.load("["+new Gson().toJson(chat)+"]").get(0).newsClosed);
        }
    }
}
