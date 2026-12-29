package com.radolyn.ayugram.ai;

import com.google.gson.Gson;
import java.util.*;
import org.junit.Test;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_iv;
import static org.junit.Assert.*;

public class MessageActionsTest {
    private static TLRPC.TL_message message(int id,boolean own) {
        TLRPC.TL_message m=new TLRPC.TL_message();
        m.id=id; m.out=own; m.message="original"; m.edit_date=2;
        m.peer_id=new TLRPC.TL_peerUser(); m.peer_id.user_id=15;
        return m;
    }

    @Test public void newestReactionReplacesLastAndLinkPreviewsSurvive() {
        List<String> single=new ArrayList<>(List.of("a"));
        MessageActions.replaceLast(single,"b",1);
        assertEquals(List.of("b"),single);
        List<String> many=new ArrayList<>(List.of("a","b"));
        MessageActions.replaceLast(many,"c",2);
        assertEquals(List.of("a","c"),many);
        assertFalse(MessageActions.edit(new TLRPC.TL_inputPeerSelf(),7,"link",false,true).no_webpage);
    }

    @Test public void editingRequiresOwnershipAsWellAsTelegramPermission() {
        assertTrue(MessageActions.editable(message(3,true),true));
        assertFalse(MessageActions.editable(message(3,false),true));
        assertFalse(MessageActions.editable(message(3,true),false));
        assertFalse(MessageActions.editable(null,true));
    }

    @Test public void sourceChangesAndMixedChatsNeverPass() {
        Action x=new Action(); x.dialog=15;
        TLRPC.TL_message m=message(3,true);
        x.sources.add(new Action.Source(15,m));
        assertNull(MessageActions.sourceError(x,20));
        m.edit_date++;
        assertEquals("changed",MessageActions.sourceError(x,20));
        m.edit_date--;
        m.message="different";
        assertEquals("changed",MessageActions.sourceError(x,20));
        m.message="original";
        x.sources.add(new Action.Source(16,message(4,true)));
        assertEquals("invalid messages",MessageActions.sourceError(x,20));
        x.sources.remove(1);
        x.sources.add(new Action.Source(15,m));
        assertEquals("invalid messages",MessageActions.sourceError(x,20));
        assertEquals("too many",MessageActions.sourceError(x,1));
    }

    @Test public void onlyOneEnabledOrdinaryEmojiAllowedByChat() {
        TLRPC.TL_availableReaction enabled=new TLRPC.TL_availableReaction();
        enabled.reaction="👍";
        Map<String,TLRPC.TL_availableReaction> all=Map.of("👍",enabled);
        TLRPC.TL_chatReactionsSome some=new TLRPC.TL_chatReactionsSome();
        TLRPC.TL_reactionEmoji thumb=new TLRPC.TL_reactionEmoji(); thumb.emoticon="👍";
        some.reactions.add(thumb);
        assertTrue(MessageActions.reactionAllowed("👍",all,some,false));
        assertFalse(MessageActions.reactionAllowed("👍👍",all,new TLRPC.TL_chatReactionsAll(),true));
        assertFalse(MessageActions.reactionAllowed("⭐",all,new TLRPC.TL_chatReactionsAll(),true));
        assertFalse(MessageActions.reactionAllowed("👍",all,new TLRPC.TL_chatReactionsNone(),true));
        assertFalse(MessageActions.reactionAllowed("👍",all,null,true));
        enabled.inactive=true;
        assertFalse(MessageActions.reactionAllowed("👍",all,some,true));
        enabled.inactive=false; enabled.premium=true;
        assertFalse(MessageActions.reactionAllowed("👍",all,some,false));
        assertTrue(MessageActions.reactionAllowed("👍",all,some,true));
    }

    @Test public void draftChangesIncludeReplyAndFormatting() {
        TLRPC.TL_draftMessage draft=new TLRPC.TL_draftMessage();
        draft.message="keep"; draft.date=20;
        String original=MessageActions.stamp(draft);
        assertEquals(original,MessageActions.stamp(new Gson().fromJson(new Gson().toJson(draft),TLRPC.TL_draftMessage.class)));
        draft.reply_to=new TLRPC.TL_inputReplyToMessage(); draft.reply_to.reply_to_msg_id=5;
        assertNotEquals(original,MessageActions.stamp(draft));
        String reply=MessageActions.stamp(draft);
        draft.no_webpage=true;
        assertNotEquals(reply,MessageActions.stamp(draft));
        assertNotEquals(MessageActions.stamp(null),MessageActions.stamp(draft));
    }

    @Test public void requestsDoNotNotifyUnlessOwnerAgreedAndUseExactMessage() {
        TLRPC.TL_inputPeerUser peer=new TLRPC.TL_inputPeerUser(); peer.user_id=15;
        TLRPC.TL_messages_updatePinnedMessage pin=MessageActions.pin(peer,3,false,false);
        assertEquals(3,pin.id); assertSame(peer,pin.peer); assertTrue(pin.silent); assertFalse(pin.unpin); assertFalse(pin.pm_oneside);
        assertFalse(MessageActions.pin(peer,3,false,true).silent);
        assertTrue(MessageActions.pin(peer,3,true,false).unpin);
        TLRPC.TL_messages_editMessage edit=MessageActions.edit(peer,3,"replacement");
        assertEquals(3,edit.id); assertEquals("replacement",edit.message); assertTrue(edit.no_webpage); assertTrue((edit.flags&2048)!=0);
        assertTrue(edit.entities.isEmpty());
        TLRPC.TL_messages_editMessage rich=MessageActions.edit(peer,3,"plain **text**",true);
        assertNotNull(rich.rich_message);
        assertTrue(rich.rich_message.noautolink);
        assertEquals("plain **text**",((TL_iv.textPlain)rich.rich_message.blocks.get(0).text).text);
        assertTrue(rich.rich_message.photos.isEmpty());
        assertTrue(rich.rich_message.documents.isEmpty());
        TLRPC.TL_messages_deleteScheduledMessages cancel=MessageActions.cancel(peer,List.of(3,4));
        assertSame(peer,cancel.peer); assertEquals(List.of(3,4),cancel.id);
    }
}
