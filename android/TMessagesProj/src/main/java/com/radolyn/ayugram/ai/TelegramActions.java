package com.radolyn.ayugram.ai;

import java.util.*;
import java.util.function.*;
import org.telegram.messenger.*;
import org.telegram.tgnet.*;
import org.telegram.tlgen.*;
import static org.telegram.messenger.NotificationCenter.*;

/** One execution per instance. Source refreshes must not share the reading request slot. */
class TelegramActions {
    final ChatTools tools;
    final MessagesController mc;
    final long owner;
    final int slot;
    private MessageObject topic;
    TelegramActions(ChatTools t) {
        tools=t;
        mc=t.mc;
        slot=t.account;
        owner=t.host.getUserConfig().getClientUserId();
    }

    int now() { return tools.host.getConnectionsManager().getCurrentTime(); }

    String check(Action x,boolean repeat) {
        if (x.date!=0 && x.date<=now()) return "expired";
        if (!x.text.isEmpty() && (x.text.length()>4096 || Conversation.text(x.text).isEmpty())) return "invalid text";
        if (x.kind.equals("change_setting") || x.kind.equals("open_screen")) return new SettingActions(tools).validate(x,repeat);
        if (x.kind.equals("manage_digest")) return DigestManager.validate(x,slot,repeat);
        if (x.kind.equals("arrange_folders")) return new FolderBatch(tools).validate(x,repeat);
        if (x.kind.equals("create_group")) return new CreateActions(tools).validate(x,repeat);
        if (x.dialog==0) return new ChatChanges(tools).validate(x,repeat);
        if (!tools.available(x.dialog)) return "unavailable";
        for (Action.Source source:x.sources) {
            if (!tools.available(source.peer) || !source.matches(source.message)
                    || !ChatHistory.valid(slot,source.peer,source.message,false)) return "changed";
        }
        if (x.kind.equals("open_chat")) return null;
        if (tools.outside(x.dialog) || x.sources.stream().anyMatch(source->tools.outside(source.peer)))
            return "the owner does not follow this channel, only open_chat works";
        if (x.messageAction()) return new MessageActions(tools).validate(x,repeat);
        if (!x.sends()) {
            int local=0;
            for (Action.Source source:x.sources) {
                long id=source.peer;
                TLGen_Chat group=id<0?mc.getChat(-id):null;
                TLGen_User user=id>0?mc.getUser(id):null;
                TLRPC.Message m=source.message;
                if (!MessageObject.canDeleteMessage(slot,false,m,group)) return "cannot delete";
                boolean all=Action.revoke(x.everyone,ChatObject.isChannel(group),
                    id!=owner && (user==null || !user.bot || user.support),
                    m.out || (id>0?mc.canRevokePmInbox:ChatObject.hasAdminRights(group)),
                    now()-m.date,id>0?mc.revokeTimePmLimit:mc.revokeTimeLimit);
                if (repeat && all!=source.revoke) return "changed";
                source.revoke=all;
                if (!all) local++;
            }
            x.local=local;
            return null;
        }
        long d=x.dialog;
        topic=null;
        if (x.thread!=0) {
            if (d>=0 || !ChatObject.isForum(mc.getChat(-d))) return "unavailable";
            TLRPC.TL_forumTopic target=mc.getTopicsController().findTopic(-d,x.thread);
            if (target==null || target.closed || target.topicStartMessage==null || target.topicStartMessage.id!=x.thread
                    || target.title==null || repeat && !target.title.equals(x.topicTitle)) return "changed";
            if (!x.kind.equals("forward_messages")) for (Action.Source source:x.sources)
                if (MessageObject.getTopicId(slot,source.message,true)!=x.thread) return "changed";
            x.topicTitle=target.title;
            topic=new MessageObject(slot,target.topicStartMessage,false,false);
            topic.isTopicMainMessage=true;
            topic.replyToForumTopic=target;
        }
        if (mc.getSendPaidMessagesStars(d)>0) return "paid";
        long as=owner;
        if (d>0) {
            TLGen_User u=mc.getUser(d);
            if (u.deleted || d!=owner && mc.isUserContactBlocked(d,true)!=null) return "cannot send";
        } else {
            TLGen_Chat group=mc.getChat(-d);
            TLGen_ChatFull full=mc.getChatFull(-d);
            if (ChatObject.isNotInChat(group) || (ChatObject.isChannelAndNotMegaGroup(group)?
                    !ChatObject.canPost(group):!ChatObject.canSendMessages(group) || !ChatObject.canSendPlain(group))) return "cannot send";
            if (group.slowmode_enabled && !ChatObject.hasAdminRights(group)
                    && (full==null || full.slowmode_next_send_date>now() || x.count>1)) return "slow mode";
            as=ChatObject.getSendAsPeerId(group,full,true);
            if (as!=owner && !tools.available(as)) return "unknown sender";
        }
        if (repeat && x.as!=as) return "changed";
        x.as=as;
        if (x.kind.equals("create_poll") || !x.files.isEmpty()) return new CreateActions(tools).validate(x,repeat);
        return null;
    }

    void execute(Action x,BooleanSupplier live,Consumer<String> done) {
        Map<Long,List<Action.Source>> groups=new LinkedHashMap<>();
        for (Action.Source source:x.sources) groups.computeIfAbsent(source.peer,k->new ArrayList<>()).add(source);
        AndroidUtilities.runOnUIThread(() -> { if (live.getAsBoolean()) done.accept("unknown"); },x.files.isEmpty()?90000:360000);
        refresh(x,groups.values().iterator(),live,done);
    }

    private void refresh(Action x,Iterator<List<Action.Source>> groups,BooleanSupplier live,Consumer<String> done) {
        if (!live.getAsBoolean()) return;
        if (check(x,true)!=null) { done.accept("changed"); return; }
        if (!groups.hasNext()) { apply(x,done); return; }
        List<Action.Source> group=groups.next();
        long d=group.get(0).peer;
        ArrayList<Integer> ids=new ArrayList<>();
        for (Action.Source source:group) ids.add(source.id);
        TLMethod<TLGen_messages_Messages> query;
        if (x.kind.equals("cancel_scheduled")) {
            var req=new TLMethod_messages_getScheduledMessages();
            req.peer=mc.getInputPeer(d);
            req.id=ids;
            query=req;
        } else if (d<0 && ChatObject.isChannel(mc.getChat(-d))) {
            var req=new TLMethod_channels_getMessages();
            req.channel=mc.getInputChannel(-d);
            req.id=MessagesController.getInputMessages(ids);
            query=req;
        } else {
            var req=new TLMethod_messages_getMessages();
            req.id=MessagesController.getInputMessages(ids);
            query=req;
        }
        tools.host.getConnectionsManager().sendRequest(query,(data,error)->AndroidUtilities.runOnUIThread(()->{
            if (!live.getAsBoolean()) return;
            if (!(data instanceof TLGen_messages_Messages result)) { done.accept("unavailable"); return; }
            mc.putChats(result.chats,false);
            mc.putUsers(result.users,false);
            for (Action.Source source:group) {
                TLRPC.Message fresh=null;
                for (TLRPC.Message m:result.messages) if (source.matches(m)) fresh=m;
                if (!ChatHistory.valid(slot,d,fresh,false)) { done.accept("changed"); return; }
                source.message=fresh;
            }
            refresh(x,groups,live,done);
        }));
    }

    void apply(Action x,Consumer<String> done) {
        if (x.kind.equals("change_setting") || x.kind.equals("open_screen")) { new SettingActions(tools).perform(x,done); return; }
        if (x.kind.equals("manage_digest")) {
            // The owner could rename it on the card.
            x.folder=DigestManager.title(x.digest);
            DigestManager.apply(x.digest,done);
            return;
        }
        if (x.kind.equals("arrange_folders")) {
            FolderBatch batch=new FolderBatch(tools);
            if (x.progress!=null) batch.progress=x.progress;
            batch.perform(x,done);
            return;
        }
        if (x.kind.equals("open_chat")) { done.accept(null); return; }
        if (x.messageAction()) { new MessageActions(tools).perform(x,done); return; }
        if (x.kind.equals("create_group") || x.kind.equals("create_poll") || !x.files.isEmpty()) {
            new CreateActions(tools).perform(x,done);
            return;
        }
        if (x.dialog==0) { new ChatChanges(tools).change(x,done); return; }
        if (x.kind.equals("delete_messages")) {
            Map<Long,Map<Boolean,ArrayList<Integer>>> batches=new LinkedHashMap<>();
            for (Action.Source source:x.sources) batches.computeIfAbsent(source.peer,k->new HashMap<>())
                .computeIfAbsent(source.revoke,k->new ArrayList<>()).add(source.id);
            int[] remaining={batches.values().stream().mapToInt(Map::size).sum()};
            boolean[] failed={false};
            batches.forEach((peer,groups)->groups.forEach((all,ids)->
                mc.deleteMessages(com.radolyn.ayugram.messages.AyuDeletion.local(slot,peer,ids),null,null,peer,all,0,false,0,null,0,false,0,ok->{
                    if (!ok) failed[0]=true;
                    if (--remaining[0]==0) done.accept(failed[0]?"delete failed":null);
                })));
            return;
        }
        ArrayList<MessageObject> messages=new ArrayList<>();
        for (Action.Source source:x.sources) messages.add(new MessageObject(slot,source.message,false,false));
        Ack ack=new Ack(x.dialog,done);
        int before=tools.host.getUserConfig().lastSendMessageId;
        if (x.kind.equals("forward_messages")) {
            int result=tools.host.getSendMessagesHelper().sendMessage(messages,x.dialog,false,false,true,0,topic,-1,0L);
            if (result!=0) { done.accept("forward failed"); return; }
            ack.watch(before,tools.host.getUserConfig().lastSendMessageId,messages.size());
            return;
        }
        send(SendMessagesHelper.SendMessageParams.of(
            x.text,x.dialog,messages.isEmpty()?null:messages.get(0),null,null,false,null,null,null,true,x.date,0,null,false));
        ack.watch(before,tools.host.getUserConfig().lastSendMessageId,1);
    }

    void send(SendMessagesHelper.SendMessageParams params) {
        params.replyToTopMsg=topic;
        if (params.replyToMsg==null) params.replyToMsg=topic;
        tools.host.getSendMessagesHelper().sendMessage(params.keepDraft());
    }

    // SendMessagesHelper assigns decreasing local ids synchronously on the UI thread.
    private final class Ack implements NotificationCenterDelegate {
        final NotificationCenter center=NotificationCenter.getInstance(slot);
        final Set<Integer> ids=new HashSet<>();
        final long dialog;
        Consumer<String> callback;
        final Runnable timeout=()->finish("unknown");
        Ack(long d,Consumer<String> done) { dialog=d; callback=done; }
        void watch(int before,int after,int count) {
            if (before-after!=count) { callback.accept("unknown"); return; }
            for (int id=before;id>after;--id) ids.add(id);
            center.addObserver(this,messageReceivedByServer);
            center.addObserver(this,messageSendError);
            AndroidUtilities.runOnUIThread(timeout,60000);
        }
        @Override public void didReceivedNotification(int id,int account,Object... args) {
            if (account!=slot || !ids.contains(args[0])) return;
            if (id==messageSendError) { finish("send failed"); return; }
            if (args.length<4 || !Long.valueOf(dialog).equals(args[3])) return;
            ids.remove(args[0]);
            if (ids.isEmpty()) finish(null);
        }
        void finish(String reason) {
            if (callback==null) return;
            AndroidUtilities.cancelRunOnUIThread(timeout);
            center.removeObserver(this,messageReceivedByServer);
            center.removeObserver(this,messageSendError);
            callback.accept(reason);
            callback=null;
        }
    }
}
