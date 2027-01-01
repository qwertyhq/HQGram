package com.radolyn.ayugram.ai;

import com.google.gson.Gson;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.function.Consumer;
import org.telegram.messenger.*;
import org.telegram.tgnet.*;
import org.telegram.tgnet.tl.TL_iv;
import org.telegram.tlgen.*;
import org.telegram.ui.Components.Reactions.ReactionsLayoutInBubble.VisibleReaction;
import static org.telegram.messenger.NotificationCenter.*;

/** Execution starts after the caller has journalled RUNNING and refreshed the selected sources. */
final class MessageActions extends TelegramActions {
    private boolean performed;

    MessageActions(ChatTools tools) { super(tools); }

    static boolean editable(TLRPC.Message message,boolean telegramAllows) {
        return message!=null && message.out && telegramAllows;
    }

    static String sourceError(Action x,int limit) {
        if (x.sources.isEmpty()) return "invalid messages";
        if (x.sources.size()>limit) return "too many";
        Set<Integer> ids=new HashSet<>();
        for (Action.Source source:x.sources) {
            if (source.peer!=x.dialog || source.id<=0 || !ids.add(source.id)) return "invalid messages";
            if (!source.matches(source.message)) return "changed";
        }
        return null;
    }

    /** Ordinary emoji must be in Telegram's enabled list and the chat's current allowlist. */
    static boolean reactionAllowed(String emoji,Map<String,TLGen_AvailableReaction> enabled,
                                   TLGen_ChatReactions reactions,boolean premium) {
        if (emoji==null || emoji.isEmpty() || enabled==null) return false;
        TLGen_AvailableReaction reaction=enabled.get(emoji);
        if (reaction==null || reaction.inactive || reaction.premium && !premium) return false;
        if (reactions instanceof TLGen_ChatReactions_chatReactionsAll) return true;
        if (reactions instanceof TLGen_ChatReactions_chatReactionsSome some) {
            for (TLRPC.Reaction item:some.reactions)
                if (item instanceof TLRPC.TL_reactionEmoji normal && emoji.equals(normal.emoticon)) return true;
        }
        return false;
    }

    /** Only this digest is retained with a pending card. It includes replies, entities and rich drafts. */
    static String stamp(TLGen_DraftMessage draft) {
        try {
            byte[] digest=MessageDigest.getInstance("SHA-256").digest(new Gson().toJson(draft).getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(digest);
        } catch (NoSuchAlgorithmException unavailable) { throw new IllegalStateException(unavailable); }
    }

    String validate(Action x,boolean repeat) {
        if (!tools.available(x.dialog)) return "unavailable";
        if (x.kind.equals("save_draft")) {
            if (x.thread<0 || x.text.isEmpty() || x.text.length()>4096 || Conversation.text(x.text).isEmpty()) return "invalid text";
            if (!writable(x.dialog)) return "cannot send";
            TLGen_DraftMessage draft=tools.host.getMediaDataController().getDraft(x.dialog,x.thread);
            String current=stamp(draft);
            if (repeat && !Objects.equals(x.previousStamp,current)) return "changed";
            if (!repeat) {
                x.previous=draft==null || draft.message==null?"":draft.message;
                x.previousStamp=current;
            }
            return null;
        }
        String sources=sourceError(x,x.kind.equals("edit_message")?1:20);
        if (sources!=null) return sources;
        TLGen_Chat group=x.dialog<0?mc.getChat(-x.dialog):null;
        TLGen_User user=x.dialog>0?mc.getUser(x.dialog):null;
        for (Action.Source source:x.sources) {
            TLRPC.Message message=source.message;
            if (!ChatHistory.valid(slot,x.dialog,message,false)) return "changed";
            if (message.send_state!=0) return "changed";
            switch (x.kind) {
                case "edit_message":
                    if (x.text.isEmpty() || x.text.length()>4096 || Conversation.text(x.text).isEmpty()) return "invalid text";
                    if (!editable(message,MessageObject.canEditMessage(slot,message,group,false))) return "cannot edit";
                    int length=message.rich_message!=null || MessageObject.isMediaEmpty(message)?4096:mc.getCaptionMaxLengthLimit();
                    if (x.text.length()>length) return "invalid text";
                    break;
                case "cancel_scheduled":
                    if (!MessageObject.canDeleteMessage(slot,true,message,group)) return "cannot delete";
                    break;
                case "msg_pin": case "msg_unpin":
                    if (group!=null) {
                        if (!ChatObject.canPinMessages(group) || ChatObject.isMonoForum(group)) return "cannot pin";
                    } else {
                        TLGen_UserFull full=user==null?null:mc.getUserFull(user.id);
                        if (user==null || user.deleted || full==null || !full.can_pin_message) return "cannot pin";
                    }
                    break;
                case "msg_react": case "msg_unreact":
                    MessageObject object=new MessageObject(slot,message,false,false);
                    if (!object.canSetReaction() || object.isSponsored() || object.isEphemeral()) return "cannot react";
                    if (x.kind.equals("msg_react")) {
                        if (group!=null && !ChatObject.isChannelAndNotMegaGroup(group)
                                && !ChatObject.canUserDoAction(group,ChatObject.ACTION_SEND_REACTIONS)) return "cannot react";
                        TLGen_ChatFull full=group==null?null:mc.getChatFull(group.id);
                        TLGen_ChatReactions reactions=group==null?new TLGen_ChatReactions_chatReactionsAll():full==null?null:full.available_reactions;
                        if (!reactionAllowed(x.emoji,tools.host.getMediaDataController().getReactionsMap(),reactions,
                                tools.host.getUserConfig().isPremium())) return "reaction unavailable";
                        if (x.dialog==owner && !tools.host.getUserConfig().isPremium()) return "reaction unavailable";
                        ArrayList<VisibleReaction> chosen=ordinaryChosen(object);
                        boolean exists=chosen.stream().anyMatch(r->r.documentId==0 && Objects.equals(r.emojicon,x.emoji));
                        if (!exists && mc.getMaxUserReactionsCount()<1) return "reaction limit";
                    }
                    break;
                case "msg_save":
                    if (!tools.available(owner) || mc.getSendPaidMessagesStars(owner)>0) return "unavailable";
                    break;
                default: return "unsupported action";
            }
        }
        return null;
    }

    private boolean writable(long dialog) {
        if (dialog>0) {
            TLGen_User user=mc.getUser(dialog);
            return user!=null && !user.deleted && (dialog==owner || mc.isUserContactBlocked(dialog,true)==null);
        }
        TLGen_Chat chat=mc.getChat(-dialog);
        return chat!=null && !ChatObject.isNotInChat(chat) && (ChatObject.isChannelAndNotMegaGroup(chat)
                ?ChatObject.canPost(chat):ChatObject.canSendMessages(chat) && ChatObject.canSendPlain(chat));
    }

    private static ArrayList<VisibleReaction> ordinaryChosen(MessageObject object) {
        ArrayList<VisibleReaction> result=new ArrayList<>();
        for (VisibleReaction reaction:object.getChoosenReactions()) if (!reaction.isStar) result.add(reaction);
        return result;
    }

    void perform(Action x,Consumer<String> done) {
        if (performed || x.state!=Action.State.RUNNING) return;
        performed=true;
        String failure=validate(x,true);
        if (failure!=null) { done.accept(failure); return; }
        if (x.kind.equals("save_draft")) {
            tools.host.getMediaDataController().saveDraft(x.dialog,x.thread,x.text,null,null,false,0);
            TLGen_DraftMessage draft=tools.host.getMediaDataController().getDraft(x.dialog,x.thread);
            done.accept(draft!=null && x.text.equals(draft.message)?null:"draft failed");
        } else if (x.kind.equals("msg_save")) save(x,done);
        else if (x.kind.equals("cancel_scheduled")) {
            List<Integer> ids=new ArrayList<>();
            for (Action.Source source:x.sources) ids.add(source.id);
            request(x,cancel(mc.getInputPeer(x.dialog),ids),null,done);
        } else applyNext(x,0,done);
    }

    static <T> void replaceLast(List<T> selected,T added,int limit) {
        if (limit<1) throw new IllegalArgumentException();
        while (selected.size()>=limit) selected.remove(selected.size()-1);
        selected.add(added);
    }

    private void applyNext(Action x,int index,Consumer<String> done) {
        if (x.state!=Action.State.RUNNING) return;
        if (index==x.sources.size()) { done.accept(null); return; }
        String failure=validate(x,true);
        if (failure!=null) { done.accept(failure); return; }
        Action.Source source=x.sources.get(index);
        Consumer<String> next=error->{
            if (x.state!=Action.State.RUNNING) return;
            if (error!=null) done.accept(error); else applyNext(x,index+1,done);
        };
        if (x.kind.equals("msg_react") || x.kind.equals("msg_unreact")) {
            MessageObject object=new MessageObject(slot,source.message,false,false);
            ArrayList<VisibleReaction> chosen=x.kind.equals("msg_unreact")?new ArrayList<>():ordinaryChosen(object);
            VisibleReaction added=null;
            if (x.kind.equals("msg_react")) {
                boolean exists=chosen.stream().anyMatch(r->r.documentId==0 && Objects.equals(r.emojicon,x.emoji));
                if (exists) { next.accept(null); return; }
                added=VisibleReaction.fromEmojicon(x.emoji);
                replaceLast(chosen,added,mc.getMaxUserReactionsCount());
            } else if (ordinaryChosen(object).isEmpty()) { next.accept(null); return; }
            // Native sendReaction registers AyuGhost, so the owner's reaction settings still apply.
            tools.host.getSendMessagesHelper().sendReaction(object,chosen,added,false,false,tools.host,()->next.accept(null));
            return;
        }
        if (x.kind.equals("edit_message")) {
            if (x.text.equals(source.message.message)) { next.accept(null); return; }
            request(x,edit(mc.getInputPeer(x.dialog),source.id,x.text,source.message.rich_message!=null,source.message.media instanceof TLRPC.TL_messageMediaWebPage),null,next);
            return;
        }
        boolean unpin=x.kind.equals("msg_unpin");
        request(x,pin(mc.getInputPeer(x.dialog),source.id,unpin,x.notify),()->
            tools.host.getMessagesStorage().updatePinnedMessages(x.dialog,new ArrayList<>(Collections.singletonList(source.id)),!unpin,-1,0,false,null),next);
    }

    static TLMethod_messages_updatePinnedMessage pin(TLGen_InputPeer peer,int message,boolean unpin,boolean notify) {
        TLMethod_messages_updatePinnedMessage request=new TLMethod_messages_updatePinnedMessage();
        request.peer=peer; request.id=message; request.unpin=unpin; request.silent=!notify; request.pm_oneside=false;
        return request;
    }

    static TLMethod_messages_editMessage edit(TLGen_InputPeer peer,int message,String text) {
        return edit(peer,message,text,false);
    }

    static TLMethod_messages_editMessage edit(TLGen_InputPeer peer,int message,String text,boolean rich) {
        return edit(peer,message,text,rich,false);
    }

    static TLMethod_messages_editMessage edit(TLGen_InputPeer peer,int message,String text,boolean rich,boolean preview) {
        TLMethod_messages_editMessage request=new TLMethod_messages_editMessage();
        request.peer=peer; request.id=message; request.no_webpage=!preview;
        if (rich) {
            TLGen_InputRichMessage_inputRichMessage content=new TLGen_InputRichMessage_inputRichMessage();
            content.noautolink=true;
            TL_iv.pageBlockParagraph paragraph=new TL_iv.pageBlockParagraph();
            TL_iv.textPlain plain=new TL_iv.textPlain(); plain.text=text;
            paragraph.text=plain;
            content.blocks.add(paragraph);
            request.rich_message=content;
            request.flags|=TLObject.FLAG_23;
        } else {
            request.message=text;
            request.flags|=2048|8;
        }
        return request;
    }

    static TLMethod_messages_deleteScheduledMessages cancel(TLGen_InputPeer peer,List<Integer> messages) {
        TLMethod_messages_deleteScheduledMessages request=new TLMethod_messages_deleteScheduledMessages();
        request.peer=peer; request.id=new ArrayList<>(messages);
        return request;
    }

    private void request(Action x,TLMethod<?> query,Runnable stored,Consumer<String> done) {
        tools.host.getConnectionsManager().sendRequest(query,(data,error)->{
            if (error==null && data instanceof TLGen_Updates updates) {
                mc.processUpdates(updates,false);
                if (stored!=null) stored.run();
                AndroidUtilities.runOnUIThread(()->{ if (x.state==Action.State.RUNNING) done.accept(null); });
            } else AndroidUtilities.runOnUIThread(()->{ if (x.state==Action.State.RUNNING) done.accept("action failed"); });
        });
    }

    private void save(Action x,Consumer<String> done) {
        ArrayList<MessageObject> list=new ArrayList<>();
        for (Action.Source source:x.sources) list.add(new MessageObject(slot,source.message,false,false));
        SaveAck ack=new SaveAck(owner,done);
        int before=tools.host.getUserConfig().lastSendMessageId;
        int error=tools.host.getSendMessagesHelper().sendMessage(list,owner,false,false,true,0,0L);
        if (error!=0) { done.accept("save failed"); return; }
        ack.watch(before,tools.host.getUserConfig().lastSendMessageId,list.size());
    }

    private final class SaveAck implements NotificationCenterDelegate {
        private final NotificationCenter events=NotificationCenter.getInstance(slot);
        private final Set<Integer> ids=new HashSet<>();
        private final long dialog;
        private Consumer<String> callback;
        private final Runnable timeout=()->finish("unknown");
        SaveAck(long dialog,Consumer<String> callback) { this.dialog=dialog; this.callback=callback; }
        void watch(int before,int after,int count) {
            if (count<=0 || before-after!=count) { finish("unknown"); return; }
            for (int id=before;id>after;--id) ids.add(id);
            events.addObserver(this,messageReceivedByServer);
            events.addObserver(this,messageSendError);
            AndroidUtilities.runOnUIThread(timeout,60000);
        }
        @Override public void didReceivedNotification(int id,int account,Object... args) {
            if (account!=slot || args.length==0 || !ids.contains(args[0])) return;
            if (id==messageSendError) { finish("save failed"); return; }
            if (args.length<4 || !Long.valueOf(dialog).equals(args[3])) return;
            ids.remove(args[0]);
            if (ids.isEmpty()) finish(null);
        }
        private void finish(String failure) {
            Consumer<String> done=callback;
            if (done==null) return;
            callback=null;
            AndroidUtilities.cancelRunOnUIThread(timeout);
            events.removeObserver(this,messageReceivedByServer);
            events.removeObserver(this,messageSendError);
            done.accept(failure);
        }
    }
}
