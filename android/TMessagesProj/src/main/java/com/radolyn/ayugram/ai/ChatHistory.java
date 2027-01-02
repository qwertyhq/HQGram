package com.radolyn.ayugram.ai;

import com.google.gson.JsonObject;
import com.radolyn.ayugram.lock.ChatLocks;
import com.radolyn.ayugram.messages.AyuMessagesController;
import org.telegram.messenger.*;
import org.telegram.tgnet.*;
import org.telegram.tlgen.*;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Cells.ChatMessageCell;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import static org.telegram.messenger.LocaleController.getString;

final class ChatHistory {
    enum Range { UNREAD, LAST, TODAY, WEEK, REPLY, EXPLAIN, SCAM, COMMAND }
    final BaseFragment host;
    final ChatActivity chat;
    boolean flood;
    private int quoted;
    TLRPC.Photo photo;
    final int account, root, target;
    final long dialog, owner;
    final MessageObject selected;
    final String permission;
    private final String subject;
    private int request, minimum, since, offset;
    private Range range;
    private Selection result;
    private Consumer<Selection> done;
    private final SimpleDateFormat date = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss",Locale.US);

    ChatHistory(ChatActivity chat, MessageObject selected) {
        this((BaseFragment)chat,chat.getDialogId(),selected);
    }

    ChatHistory(BaseFragment host,long id,MessageObject selected) {
        this(host,id,selected,host instanceof ChatActivity c && c.getDialogId()==id?(int)c.getThreadId():0);
    }

    ChatHistory(BaseFragment host,long id,MessageObject selected,int thread) {
        this.host=host;
        this.chat=host instanceof ChatActivity c && c.getDialogId()==id && c.getThreadId()==thread ? c : null;
        this.selected = selected;
        account = host.getCurrentAccount();
        dialog = id;
        owner = host.getUserConfig().getClientUserId();
        root = thread;
        target = selected == null ? 0 : selected.getId();
        permission = "|" + owner + "/" + dialog + "|";
        subject = AiSettings.account.identity();
    }

    static boolean available(ChatActivity chat, boolean reply) {
        if (!AiSettings.account.enabled() || SignInService.busy() || chat.getChatMode()!=ChatActivity.MODE_DEFAULT) return false;
        long d = chat.getDialogId();
        TLGen_Chat group = chat.getCurrentChat();
        MessagesController controller = chat.getMessagesController();
        if (d < 0 && group == null || d > 0 && chat.getCurrentUser() == null) return false;
        if ((chat.isThreadChat() || chat.isTopic) && chat.getThreadId() <= 0) return false;
        if (reply && ChatObject.isChannelAndNotMegaGroup(group) && !ChatObject.isMonoForum(group)) return false;
        return peer(chat,d,group) && !controller.isUserNoForwards(chat.getCurrentUserInfo());
    }

    static boolean peer(BaseFragment host,long d,TLGen_Chat group) {
        return peer(host,d,group,host.getMessagesController().isPeerNoForwards(d) || group!=null && group.noforwards);
    }

    // Unknown private chats can be listed, but only UserFull tells us whether we may read them.
    static boolean known(BaseFragment host,long d) {
        return d<=0 || d==host.getUserConfig().getClientUserId() || host.getMessagesController().getUserFull(d)!=null;
    }

    static void prepareUsers(BaseFragment host,Collection<Long> dialogs,BooleanSupplier live,Runnable done) {
        MessagesController mc=host.getMessagesController();
        Set<Long> pending=new HashSet<>();
        for (long d:dialogs) if (!known(host,d) && peer(host,d,null) && pending.add(d))
            mc.loadFullUser(mc.getUser(d),host.getClassGuid(),false);
        if (pending.isEmpty()) { done.run(); return; }
        // A load already in flight may belong to another screen. Its result arrives in the same cache.
        long deadline=android.os.SystemClock.elapsedRealtime()+10000;
        AndroidUtilities.runOnUIThread(new Runnable() {
            @Override public void run() {
                if (!live.getAsBoolean()) return;
                pending.removeIf(d->known(host,d));
                if (pending.isEmpty() || android.os.SystemClock.elapsedRealtime()>=deadline) done.run();
                else AndroidUtilities.runOnUIThread(this,100);
            }
        },100);
    }

    /** Nothing but the ban on copying keeps the assistant away. A chat under a password never gets here: a number would give it away. */
    static boolean onlyCopying(BaseFragment host,long d,TLGen_Chat group) {
        return d<0 && !peer(host,d,group) && peer(host,d,group,false);
    }

    private static boolean peer(BaseFragment host,long d,TLGen_Chat group,boolean restricted) {
        int a=host.getCurrentAccount();
        MessagesController controller=host.getMessagesController();
        if (group!=null && group.id!=-d) return false;
        if (d<0 && group==null || d>0 && controller.getUser(d)==null || DialogObject.isFolderDialogId(d)) return false;
        return Selection.chat(d,DialogObject.isEncryptedDialog(d),ChatLocks.configured(a,d),ChatLocks.unavailable(a),restricted,
            ChatObject.isMonoForum(group) && ChatObject.canManageMonoForum(a,group));
    }

    static boolean valid(int a, long d, TLRPC.Message m, boolean old) {
        if (m == null || m.id <= 0) return false;
        TLRPC.MessageMedia media = m.media;
        return Selection.allowed(d,MessageObject.getPeerId(m.peer_id),m.noforwards,
            AyuMessagesController.isDeleted(a,d,m.id),old,
            m.ttl_period!=0 || m.ttl!=0 || m.destroyTime!=0 || m.destroyTimeMillis!=0 || media!=null && media.ttl_seconds!=0,
            m.paid_message_stars!=0 || m.paid_suggested_post_stars || m.paid_suggested_post_ton || media instanceof TLRPC.TL_messageMediaPaidMedia ||
                media!=null && media.extended_media!=null && !media.extended_media.isEmpty(),
            !(m instanceof TLRPC.TL_message) || m.action!=null && !(m.action instanceof TLGen_MessageAction_messageActionEmpty));
    }

    static boolean selectable(ChatActivity chat, MessageObject item) {
        return item!=null && item.currentAccount==chat.getCurrentAccount() && item.getDialogId()==chat.getDialogId()
            && !item.scheduled && !item.isSponsored() && !item.deleted && !item.isEditing()
            && valid(item.currentAccount,chat.getDialogId(),item.messageOwner,false);
    }

    boolean active() {
        if (owner==0 || owner!=host.getUserConfig().getClientUserId() || account!=host.getCurrentAccount()
                || !subject.equals(AiSettings.account.identity()) || !Assistant.enabled()) return false;
        if (chat==null) return peer(host,dialog,host.getMessagesController().getChat(-dialog));
        return dialog==chat.getDialogId()
            && root==chat.getThreadId()
            && available(chat,range==Range.REPLY) && (selected==null || selectable(chat,selected));
    }

    boolean stillAllowed() {
        if (!active() || !known(host,dialog)) return false;
        for (int id : result.ids()) {
            MessageObject local = chat==null?null:chat.assistantMessage(id);
            if (AyuMessagesController.isDeleted(account,dialog,id) || local!=null && !selectable(chat,local)) return false;
        }
        return true;
    }

    int unreadAfter() {
        if (root!=0) {
            if (chat!=null) return chat.assistantUnreadAfter();
            TLRPC.TL_forumTopic topic=host.getMessagesController().getTopicsController().findTopic(-dialog,root);
            return topic!=null && topic.unread_count>0?topic.read_inbox_max_id:-1;
        }
        // A group with topics counts unread messages inside each topic.
        if (host.getMessagesController().isForum(dialog)) return -1;
        TLGen_Dialog data = host.getMessagesController().getDialog(dialog);
        return data!=null && data.unread_count>0 ? data.read_inbox_max_id : -1;
    }

    void cancel() {
        done = null;
        if (request!=0) host.getConnectionsManager().cancelRequest(request,true);
        request = 0;
    }

    void load(Range period, Consumer<Selection> callback) {
        cancel();
        done = callback;
        range = period;
        result = new Selection();
        flood=false;
        minimum = period==Range.UNREAD ? unreadAfter() : 0;
        offset = target==0 ? 0 : target+1;
        since = 0;
        if (period==Range.WEEK || period==Range.TODAY) {
            Calendar now = Calendar.getInstance();
            if (period==Range.WEEK) now.add(Calendar.DAY_OF_MONTH,-7);
            else { now.set(Calendar.HOUR_OF_DAY,0); now.set(Calendar.MINUTE,0); now.set(Calendar.SECOND,0); }
            since = (int)(now.getTimeInMillis()/1000);
        }
        if (minimum<0 || !active()) callback.accept(null);
        else {
            Selection current=result;
            prepareUsers(host,Collections.singleton(dialog),()->done!=null && result==current,()->{
                if (known(host,dialog) && active()) page();
                else callback.accept(null);
            });
        }
    }

    static TLMethod<TLGen_messages_Messages> query(TLGen_InputPeer peer,int root,int offset,int minimum,int count) {
        if (root!=0) {
            TLMethod_messages_getReplies replies = new TLMethod_messages_getReplies();
            replies.peer=peer; replies.msg_id=root; replies.offset_id=offset; replies.limit=count; replies.min_id=minimum;
            return replies;
        }
        TLMethod_messages_getHistory history = new TLMethod_messages_getHistory();
        history.peer=peer; history.offset_id=offset; history.limit=count; history.min_id=minimum;
        return history;
    }

    private void page() {
        TLMethod<TLGen_messages_Messages> query;
        if (range==Range.EXPLAIN || range==Range.COMMAND) {
            ArrayList<TLGen_InputMessage> ids;
            if (ChatObject.isChannel(chat.getCurrentChat())) {
                TLMethod_channels_getMessages req=new TLMethod_channels_getMessages();
                req.channel=host.getMessagesController().getInputChannel(-dialog);
                query=req; ids=req.id;
            } else {
                TLMethod_messages_getMessages req=new TLMethod_messages_getMessages();
                query=req; ids=req.id;
            }
            ids.add(MessagesController.getInputMessage(target));
            TLRPC.Message m=selected.messageOwner;
            if ((range==Range.COMMAND || !(m.media instanceof TLRPC.TL_messageMediaPhoto)) && m.reply_to!=null &&
                    (m.reply_to.reply_to_peer_id==null || MessageObject.getPeerId(m.reply_to.reply_to_peer_id)==dialog) && m.reply_to.reply_to_msg_id>0 && m.reply_to.reply_to_msg_id<target) {
                quoted=m.reply_to.reply_to_msg_id;
                ids.add(MessagesController.getInputMessage(quoted));
            }
        } else query=query(host.getMessagesController().getInputPeer(dialog),root,offset,minimum,range==Range.SCAM?11:range==Range.REPLY?30:100);
        Selection current = result;
        request = host.getConnectionsManager().sendRequest(query,(response,error) -> AndroidUtilities.runOnUIThread(() -> {
            if (done==null || current!=result) return;
            request=0;
            if (error!=null || !(response instanceof TLGen_messages_Messages data) || !active() || !known(host,dialog)) {
                flood=error!=null && error.text!=null && error.text.startsWith("FLOOD_WAIT");
                done.accept(null);
                return;
            }
            boolean finished = range==Range.LAST || range==Range.REPLY || range==Range.EXPLAIN || range==Range.COMMAND || range==Range.SCAM;
            for (TLGen_Chat group : data.chats) if (group.id==-dialog && group.noforwards) {
                done.accept(null);
                return;
            }
            int next=0;
            for (TLRPC.Message m : data.messages) {
                if (m.id<=0 || offset!=0 && m.id>=offset) continue;
                if (next==0 || m.id<next) next=m.id;
                if (m.id<=minimum || m.date<since) { finished=true; continue; }
                if ((range==Range.EXPLAIN || range==Range.COMMAND) && m.id!=target && m.id!=quoted) continue;
                append(data,m);
            }
            if (!finished && next>0 && !result.dropped) {
                offset=next;
                page();
            } else if (target!=0 && !result.ids().contains(target)) done.accept(new Selection());
            else done.accept(result);
        }),ConnectionsManager.RequestFlagFailOnServerErrors);
    }

    // The caller owns this detached history and its page. Only the UI thread reads the forum cache.
    JsonObject digestMessage(TLGen_messages_Messages data,TLRPC.Message m,boolean forum) {
        if (chat!=null) throw new IllegalStateException();
        result=new Selection();
        result.whole=true;
        append(data,m,forum);
        return result.row(m.id);
    }

    private void append(TLGen_messages_Messages data, TLRPC.Message m) {
        append(data,m,host.getMessagesController().isForum(dialog));
    }

    private void append(TLGen_messages_Messages data, TLRPC.Message m,boolean forum) {
        if (range==Range.SCAM && (m.id>target || result.count()>=11)) return;
        MessageObject local = chat==null?null:chat.assistantMessage(m.id);
        if (!valid(account,dialog,m,local!=null && local.messageOwner.edit_date>m.edit_date)
            || local!=null && !selectable(chat,local)) return;
        if (!Selection.thread(root,m.id,m.reply_to==null?0:m.reply_to.reply_to_top_id,
                m.reply_to==null?0:m.reply_to.reply_to_msg_id,forum,
                m.reply_to!=null && m.reply_to.forum_topic)) return;
        StringBuilder text = new StringBuilder(m.message==null?"":m.message);
        if (!result.whole) for (TLRPC.MessageEntity e : m.entities) {
            if ((e instanceof TLRPC.TL_messageEntityPhone || e instanceof TLRPC.TL_messageEntityMention)
                && e.offset>=0 && e.length>0 && e.length<=text.length()-e.offset) {
                for (int i=e.offset;i<e.offset+e.length;i++) text.setCharAt(i,' ');
            }
        }
        com.google.gson.JsonArray links=null;
        if (range==Range.SCAM) {
            links=new com.google.gson.JsonArray();
            String visible=text.toString();
            for (TLRPC.MessageEntity e:m.entities) if (e instanceof TLRPC.TL_messageEntityTextUrl)
                Selection.link(links,visible,e.offset,e.length,e.url);
        }
        String label = media(m);
        if (range==Range.EXPLAIN || range==Range.COMMAND) {
            if (m.id==target && quoted!=0 && (m.reply_to==null || m.reply_to.reply_to_msg_id!=quoted
                || m.reply_to.reply_to_peer_id!=null && MessageObject.getPeerId(m.reply_to.reply_to_peer_id)!=dialog)) return;
            if (range==Range.EXPLAIN && m.id==target && m.media instanceof TLRPC.TL_messageMediaPhoto) {
                if (m.media.photo==null || selected.messageOwner.media==null || selected.messageOwner.media.photo==null
                    || m.media.photo.id!=selected.messageOwner.media.photo.id) return;
                photo=m.media.photo;
            } else label="";
        }
        if (!label.isEmpty()) text.insert(0,label+"\n");
        if (range!=Range.EXPLAIN && range!=Range.COMMAND && local!=null && local.messageOwner.voiceTranscriptionOpen && local.messageOwner.voiceTranscriptionFinal
            && local.messageOwner.voiceTranscription!=null && chat.findMessageCell(m.id,true) instanceof ChatMessageCell cell
            && cell.getMessageObject()==local) text.append('\n').append(local.messageOwner.voiceTranscription);
        long sender = m.from_id==null ? (m.out && !m.post ? owner : dialog) : MessageObject.getPeerId(m.from_id);
        boolean contact=false;
        String name = "";
        if (sender==owner) name=getString(R.string.HqAiMe);
        else if (sender>0) {
            for (TLGen_User user : data.users) if (user.id==sender) {
                contact=user.contact;
                name=(user.first_name==null?"":user.first_name)+" "+(user.last_name==null?"":user.last_name);
                break;
            }
        } else for (TLGen_Chat group : data.chats) if (group.id==-sender) { name=group.title; break; }
        name=Selection.clean(name);
        if (name.isEmpty() || name.matches("[+0-9 ()-]+")) name=getString(R.string.HqAiParticipant);
        if (sender!=owner && name.equals(getString(R.string.HqAiMe))) name=getString(R.string.HqAiParticipant);
        result.add(m.id,name,date.format(new Date(m.date*1000L)),text.toString(),sender==owner,links,
            range==Range.SCAM && m.id==target?contact:null);
    }

    private static String media(TLRPC.Message m) {
        TLRPC.MessageMedia media=m.media;
        if (media==null || media instanceof TLRPC.TL_messageMediaEmpty || media instanceof TLRPC.TL_messageMediaWebPage) return "";
        if (media instanceof TLRPC.TL_messageMediaPhoto) return getString(R.string.HqAiPhoto);
        if (media instanceof TLRPC.TL_messageMediaContact) return getString(R.string.HqAiContact);
        if (media instanceof TLRPC.TL_messageMediaInvoice) return getString(R.string.HqAiInvoice);
        if (media instanceof TLRPC.TL_messageMediaGeo || media instanceof TLRPC.TL_messageMediaGeoLive
            || media instanceof TLRPC.TL_messageMediaVenue) return getString(R.string.HqAiPlace);
        if (!(media instanceof TLRPC.TL_messageMediaDocument)) return getString(R.string.HqAiMedia);
        if (MessageObject.isVoiceMessage(m)) {
            int seconds=0;
            for (TLRPC.DocumentAttribute a : media.document.attributes)
                if (a instanceof TLRPC.TL_documentAttributeAudio) seconds=(int)a.duration;
            return String.format(Locale.US,getString(R.string.HqAiVoice),String.format(Locale.US,"%d:%02d",seconds/60,seconds%60));
        }
        if (MessageObject.isStickerMessage(m)) return getString(R.string.HqAiSticker);
        if (MessageObject.isMusicMessage(m)) return getString(R.string.HqAiAudio);
        return getString(MessageObject.isVideoMessage(m)?R.string.HqAiVideo:R.string.HqAiFile);
    }
}
