package com.radolyn.ayugram.ai;

import com.google.gson.*;
import java.util.*;
import java.time.*;
import java.util.function.Consumer;
import org.telegram.messenger.*;
import org.telegram.tgnet.*;
import org.telegram.tlgen.*;
import org.telegram.ui.ActionBar.BaseFragment;
import static org.telegram.messenger.LocaleController.getString;
import static com.radolyn.ayugram.ai.Http.str;

class ChatTools {
    final BaseFragment host;
    final MessagesController mc;
    final int account;
    int request;
    private final Set<Integer> previewRequests=new HashSet<>();
    private final Map<String,List<TLRPC.Message>> recent=new HashMap<>();
    private Preview.Batch<Long,JsonObject> previewBatch;
    private int previewGeneration;
    final NewsReader news=new NewsReader(this);

    ChatTools(int account) {
        this.account=account;
        host=new BaseFragment() {};
        host.setCurrentAccount(account);
        mc=host.getMessagesController();
    }

    void prepare(List<Action> cards,Runnable done) {
        Set<Long> needed=new HashSet<>();
        for (Action x:cards) {
            if (x.kind.equals("msg_pin") || x.kind.equals("msg_unpin") || x.kind.equals("msg_react") && x.dialog<0)
                needed.add(x.dialog);
            if (x.kind.equals("clear_history") && x.everyone) for (long d:x.peers) if (d<0) needed.add(d);
        }
        needed.removeIf(d->!available(d) || (d<0?mc.getChatFull(-d)!=null:mc.getUserFull(d)!=null));
        if (needed.isEmpty()) { done.run(); return; }
        for (long d:needed) {
            if (d<0) mc.loadFullChat(-d,host.getClassGuid(),false);
            else mc.loadFullUser(mc.getUser(d),host.getClassGuid(),false);
        }
        long deadline=android.os.SystemClock.elapsedRealtime()+5000;
        AndroidUtilities.runOnUIThread(new Runnable() {
            @Override public void run() {
                needed.removeIf(d->d<0?mc.getChatFull(-d)!=null:mc.getUserFull(d)!=null);
                if (needed.isEmpty() || android.os.SystemClock.elapsedRealtime()>=deadline) done.run();
                else AndroidUtilities.runOnUIThread(this,100);
            }
        },100);
    }

    String check(Action x,boolean repeat) { return new TelegramActions(this).check(x,repeat); }

    void execute(Action x,java.util.function.BooleanSupplier live,Consumer<String> done) {
        new TelegramActions(this).execute(x,live,done);
    }

    void cancel() {
        ++previewGeneration;
        if (previewBatch!=null) previewBatch.cancel();
        previewBatch=null;
        news.cancel();
        for (int id:new ArrayList<>(previewRequests)) host.getConnectionsManager().cancelRequest(id,true);
        previewRequests.clear();
        if (request!=0) host.getConnectionsManager().cancelRequest(request,true);
        request=0;
    }

    boolean available(long id) {
        return id!=0 && ChatHistory.peer(host,id,id<0?mc.getChat(-id):null);
    }

    /** Closed by a password for now. Such a chat is never read, but it is not forgotten where the owner chose it. */
    boolean locked(long id) { return com.radolyn.ayugram.lock.ChatLocks.configured(account,id) || com.radolyn.ayugram.lock.ChatLocks.unavailable(account); }

    boolean channel(long id) { return id<0 && ChatObject.isChannelAndNotMegaGroup(mc.getChat(-id)); }

    /** News also has channels the owner does not follow: a public address is enough to read them. */
    boolean openChannel(long id) {
        if (!channel(id) || !available(id)) return false;
        String username=ChatObject.getPublicUsername(mc.getChat(-id));
        return username!=null && !username.isEmpty();
    }

    /** Known only from News. It can be read and opened, there is nothing else to do with it. */
    boolean outside(long id) {
        TLGen_Chat group=id<0?mc.getChat(-id):null;
        return group!=null && ChatObject.isNotInChat(group) && mc.getDialog(id)==null;
    }

    /** Channels met in News are not in the chat list: after a restart only the local storage knows them. */
    void recall(Collection<Long> dialogs,Runnable done) {
        ArrayList<Long> missing=new ArrayList<>();
        for (long id:dialogs) if (id<0 && mc.getChat(-id)==null) missing.add(-id);
        if (missing.isEmpty()) return;
        MessagesStorage storage=host.getMessagesStorage();
        storage.getStorageQueue().postRunnable(()->{
            ArrayList<TLGen_Chat> chats=storage.getChats(missing);
            AndroidUtilities.runOnUIThread(()->{
                mc.putChats(chats,true);
                done.run();
            });
        });
    }

    boolean publicChannel(long id) {
        TLGen_Chat group=id<0?mc.getChat(-id):null;
        String username=group==null?null:ChatObject.getPublicUsername(group);
        return group!=null && Preview.publicChannel(available(id),ChatObject.isChannelAndNotMegaGroup(group),
            group!=null && !ChatObject.isNotInChat(group),username!=null && !username.isEmpty());
    }

    String title(long id) {
        if (!available(id)) return "";
        String name;
        if (id<0) name=mc.getChat(-id).title;
        else {
            TLGen_User u=mc.getUser(id);
            name=(u.first_name==null?"":u.first_name)+" "+(u.last_name==null?"":u.last_name);
        }
        name=Conversation.safe(name);
        return name.isEmpty() || name.matches("[+0-9 ()…-]+")?getString(R.string.HqAiParticipant):name;
    }

    boolean complete;
    void ensure(Consumer<Boolean> callback) { DialogPages.ensure(account,callback); }

    static int date(String s,boolean day,boolean end) {
        if (s.isEmpty()) return 0;
        if (!s.matches(day?"[0-9]{4}-[0-9]{2}-[0-9]{2}":"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}"))
            throw new IllegalArgumentException();
        LocalDateTime t=day?LocalDate.parse(s).plusDays(end?1:0).atStartOfDay():LocalDateTime.parse(s);
        int seconds=Math.toIntExact(t.atZone(ZoneId.systemDefault()).toEpochSecond());
        if (seconds<=0) throw new IllegalArgumentException();
        return seconds;
    }

    private static final String NOTHING="{\"messages\":[],\"truncated\":false}";

    static final class Job {
        final JsonObject call;
        JsonObject args;
        Action card;
        boolean action;
        long dialog;
        int from,to,limit,before,skip;
        /** Length of the messages collected so far, with the frame around them. */
        int size=42;
        boolean paged,cut,full;
        int minimum,topic;
        String query,start,end,error;
        boolean state,find,search,preview,allowed,mine,unread,scheduled,sort,inside,news,added,overview,asked;
        long beforeChat;
        NewsReader.Feed feed;
        NewsPosts.Trail trail;
        String looking;
        final Set<Long> targets=new LinkedHashSet<>();
        /** Private channels met in News. When there are any, the question is about them and not about the tab. */
        final Set<Long> closed=new LinkedHashSet<>();
        /** Channels of the same reading that need no question. */
        int opened;
        /** The links of these messages are already known to the answer. */
        boolean linked;
        /** The mark in the question, it must survive a turn of the screen. */
        boolean remember,expanded;
        private Set<Long> checked;
        Set<Long> selection(Collection<Long> offered) {
            if (checked==null) checked=new LinkedHashSet<>(offered);
            else checked.retainAll(offered);
            return checked;
        }
        final List<Conversation.Step> steps=new ArrayList<>();
        final Set<Long> peers=new HashSet<>();
        final Map<Long,List<TLRPC.Message>> loaded=new HashMap<>();
        JsonObject output;
        Job(JsonObject call,Conversation chat) {
            this.call=call;
            action=Arrays.asList("send_message","forward_messages","remind","delete_messages","organize_chats","remove_chats","manage_folder","message_action","edit_message","save_draft","create_poll","create_group","cancel_scheduled","open_chat","arrange_folders","manage_digest","change_setting","open_screen").contains(str(call,"name"));
            try {
                args=ReadTools.args(call);
                state="app_state".equals(str(call,"name"));
                if (state) { query=""; find=true; allowed=true; return; }
                sort="sort_chats".equals(str(call,"name"));
                find=sort || "find_chats".equals(str(call,"name"));
                search="search_messages".equals(str(call,"name"));
                preview="preview_chats".equals(str(call,"name"));
                if (action) return;
                scheduled="scheduled_messages".equals(str(call,"name"));
                if (scheduled) {
                    dialog=Objects.requireNonNull(chat.chats.get(str(args,"chat")));
                    limit=100;
                    allowed=chat.scheduledGranted.contains(dialog);
                    return;
                }
                if (preview) {
                    limit=args.get("count").getAsInt();
                    for (JsonElement label:args.getAsJsonArray("chats"))
                        targets.add(Objects.requireNonNull(chat.chats.get(label.getAsString())));
                    if (targets.isEmpty() || targets.size()>100 || limit<1 || limit>5) throw new IllegalArgumentException();
                    return;
                }
                news="read_news".equals(str(call,"name"));
                if (news) {
                    added="added".equals(str(args,"feed"));
                    limit=args.get("limit").getAsInt();
                    query=Conversation.text(str(args,"query"));
                    if (!str(args,"query").isEmpty() && query.isEmpty() || query.length()>200) throw new IllegalArgumentException();
                    start=str(args,"from");
                    end=str(args,"to");
                    from=date(start,true,false);
                    to=date(end,true,true);
                    if (to!=0 && to<=from) throw new IllegalArgumentException();
                    if (!args.get("before").isJsonNull()) {
                        int n=args.get("before").getAsInt();
                        String key=Objects.requireNonNull(chat.messages.get(n)).split(":")[0];
                        beforeChat=chat.chats.get(key);
                        before=chat.before(key,n);
                    }
                    overview=query.isEmpty() && before==0;
                    if (overview) limit=NewsPosts.OVERVIEW;
                    return;
                }
                if (sort) {
                    inside=args.get("look_inside").getAsBoolean();
                    looking=Conversation.text(str(args,"looking_for"));
                    if (looking.isEmpty() || looking.length()>300) throw new IllegalArgumentException();
                    query="";limit=5000;unread=args.get("unread_only").getAsBoolean();
                    start=str(args,"active_since");end="";from=date(start,true,false);allowed=true;
                    return;
                }
                limit=args.get("limit").getAsInt();
                if (find) skip=args.has("skip")?args.get("skip").getAsInt():0;
                if (skip<0 || find && limit>200) throw new IllegalArgumentException();
                query=Conversation.text(str(args,"query"));
                if (search && query.isEmpty() || find && !str(args,"query").isEmpty() && query.isEmpty()) throw new IllegalArgumentException();
                mine=search && args.get("mine_only").getAsBoolean();
                unread=!search && args.get("unread_only").getAsBoolean();
                String key=str(args,"chat");
                if (!find && !args.get("chat").isJsonNull()) dialog=Objects.requireNonNull(chat.chats.get(key));
                topic=chat.topics.getOrDefault(dialog,0);
                if (!search && !find && !args.get("before").isJsonNull()) before=chat.before(key,args.get("before").getAsInt());
                start=str(args,find?"active_since":"from");
                end=str(args,"to");
                from=date(start,find||search,false);
                to=date(end,search,true);
                if (to!=0 && to<from) throw new IllegalArgumentException();
                allowed=find || chat.allows(dialog,search);
            } catch (RuntimeException bad) { error="Invalid arguments or unknown label."; }
        }
        private String pretty(String date) {
            LocalDate day=LocalDate.parse(date.substring(0,10));
            String pattern=day.getYear()==LocalDate.now().getYear()?"d MMM":"d MMM yyyy";
            String text=day.format(java.time.format.DateTimeFormatter.ofPattern(pattern,LocaleController.getInstance().getCurrentLocale()));
            return date.length()>10 && !date.endsWith("T00:00")?text+" "+date.substring(11):text;
        }
        String period() {
            String text=getString(R.string.HqAiAnyTime);
            if (from!=0 || to!=0) {
                if (from==0) text=LocaleController.formatString(R.string.HqAiUntil,pretty(end));
                else if (to==0) text=LocaleController.formatString(R.string.HqAiSince,pretty(start));
                else text=pretty(start)+" – "+pretty(end);
            }
            return (unread?getString(R.string.HqAiUnread)+" · ":"")+text;
        }
        String range() { return LocaleController.formatPluralString("HqAiReadDetails",limit,period()); }
    }

    boolean safe(Job job) {
        for (long d:job.peers) if (!available(d)) return false;
        for (Map.Entry<Long,List<TLRPC.Message>> e:job.loaded.entrySet()) {
            if (!ChatHistory.known(host,e.getKey())) return false;
            for (TLRPC.Message m:e.getValue()) if (!ChatHistory.valid(account,e.getKey(),m,false)) return false;
        }
        return true;
    }

    /** The connection of a hidden app falls asleep in half a minute. */
    private void awake() {
        if (ApplicationLoader.mainInterfacePaused) host.getConnectionsManager().resumeNetworkMaybe();
    }

    void send(TLMethod<?> query,Consumer<TLObject> done) {
        awake();
        int[] id={0};
        request=id[0]=host.getConnectionsManager().sendRequest(query,(data,error) -> AndroidUtilities.runOnUIThread(() -> {
            if (request!=id[0] || request==0) return;
            request=0;
            done.accept(error==null?data:null);
        }),ConnectionsManager.RequestFlagFailOnServerErrors);
    }

    private String kind(long id) {
        return id>0?mc.getUser(id).bot?"bot":"person":ChatObject.isChannelAndNotMegaGroup(mc.getChat(-id))?"channel":"group";
    }

    /** Whether the call asks for this chat. The name comes last, to clean it is the longest part. */
    private boolean fits(Job j,long id) {
        if (!available(id)) return false;
        TLGen_Dialog d=mc.getDialog(id);
        if (j.unread && (d==null || d.unread_count==0) || (d==null?0:d.last_message_date)<j.from) return false;
        if (!j.args.get("kinds").isJsonNull() && !j.args.getAsJsonArray("kinds").contains(new JsonPrimitive(kind(id)))) return false;
        return j.query.isEmpty() || title(id).toLowerCase(Locale.ROOT).contains(j.query.toLowerCase(Locale.ROOT));
    }

    JsonObject describe(Job j,long id) { return fits(j,id)?row(id):null; }

    private JsonObject row(long id) {
        TLGen_Dialog d=mc.getDialog(id);
        int time=d==null?0:d.last_message_date;
        JsonObject row=new JsonObject();
        row.addProperty("title",title(id));
        row.addProperty("kind",kind(id));
        row.addProperty("unread",d==null?0:d.unread_count);
        row.addProperty("muted",mc.isDialogMuted(id,0));
        row.addProperty("archived",d!=null && d.folder_id==1);
        JsonArray folders=new JsonArray();
        for (MessagesController.DialogFilter filter:mc.getDialogFilters()) {
            if (filter.id<=1 || filter.locked || !filter.includesDialog(AccountInstance.getInstance(account),id)) continue;
            String name=Conversation.safe(filter.name==null?"":filter.name);
            if (!name.isEmpty()) folders.add(name);
        }
        row.add("folders",folders);
        if (time>0) row.addProperty("time",Instant.ofEpochSecond(time).atZone(ZoneId.systemDefault()).toLocalDateTime().toString());
        List<MessageObject> last=ChatHistory.known(host,id)?mc.dialogMessage.get(id):null;
        if (last!=null && !last.isEmpty() && ChatHistory.valid(account,id,last.get(0).messageOwner,false))
            row.addProperty("author",last.get(0).isOutOwner()?"me":"other");
        return row;
    }

    /** The chats a call looks at, the newest first. */
    void candidates(Job j,Consumer<List<Long>> done) {
        MessagesController.DialogFilter place=j.args.get("folder").isJsonNull()?null:FolderBatch.find(this,str(j.args,"folder"));
        if (!j.args.get("folder").isJsonNull() && (place==null || place.locked)) throw new IllegalArgumentException();
        Set<Long> ids=new LinkedHashSet<>();
        for (TLGen_Dialog d:mc.getAllDialogs()) ids.add(d.id);
        for (TLGen_Contact c:ContactsController.getInstance(account).contacts) ids.add(c.user_id);
        int generation=previewGeneration;
        int[] open={0};
        List<long[]> found=new ArrayList<>();
        Slices.each(ids,()->generation==previewGeneration,id->{
            if (open[0]>=5000 || !available(id)) return;
            open[0]++;
            if (place!=null && !place.includesDialog(AccountInstance.getInstance(account),id)) return;
            TLGen_Dialog d=mc.getDialog(id);
            found.add(new long[]{id,d==null?0:d.last_message_date});
        },()->Aside.make(()->{
            found.sort(Comparator.comparingLong((long[] chat)->chat[1]).reversed());
            List<Long> sorted=new ArrayList<>(found.size());
            for (long[] chat:found) sorted.add(chat[0]);
            return sorted;
        },sorted->{ if (generation==previewGeneration) done.accept(sorted); }));
    }

    /** A cancelled call gets no answer. */
    private void write(JsonObject result,int generation,Consumer<String> done) {
        Aside.make(result::toString,text->{ if (generation==previewGeneration) done.accept(text==null?"Could not read.":text); });
    }

    void run(Job j,Conversation c,int budget,Consumer<String> done) {
        JsonArray rows=new JsonArray();
        int generation=previewGeneration;
        java.util.function.BooleanSupplier live=()->generation==previewGeneration;
        if (j.state) {
            FolderBatch.state(this,live,folders->{
                JsonObject state=new JsonObject();
                state.add("folders",folders);
                JsonArray digests=DigestManager.state(this,c);
                // A saved digest can name chats in old app_state results too.
                for (JsonElement digest:digests) {
                    JsonArray chats=digest.getAsJsonObject().getAsJsonArray("chats");
                    if (chats!=null) for (JsonElement item:chats)
                        j.peers.add(c.chats.get(str(item.getAsJsonObject(),"chat")));
                }
                state.add("digests",digests);
                state.add("news",NewsReader.state(this));
                state.add("settings",new SettingActions(this).state());
                write(state,generation,done);
            });
            return;
        }
        if (j.find) {
            Preview.Page page=new Preview.Page(j.skip,j.limit);
            try {
                candidates(j,ids->Slices.each(ids,live,id->{
                    if (fits(j,id)) page.add(()->{
                        JsonObject row=row(id);
                        row.addProperty("chat",c.label(id));
                        j.peers.add(id);
                        return row;
                    });
                },()->write(page.result(complete),generation,done)));
            } catch (RuntimeException unavailable) { done.accept("Unavailable."); }
            return;
        }
        if (j.preview) { preview(j,c,budget,done); return; }
        if (j.dialog!=0 && !available(j.dialog)) { done.accept("Unavailable."); return; }
        if (!ChatHistory.known(host,j.dialog)) {
            ChatHistory.prepareUsers(host,Collections.singleton(j.dialog),live,()->{
                if (ChatHistory.known(host,j.dialog)) run(j,c,budget,done);
                else done.accept("Unavailable.");
            });
            return;
        }
        if (j.scheduled) {
            var query=new TLMethod_messages_getScheduledHistory();
            query.peer=mc.getInputPeer(j.dialog);
            send(query,data->collect(j,c,budget,rows,data,done,()->answer(j,rows,done)));
            return;
        }
        if (j.search) {
            TLMethod<?> q;
            if (j.dialog==0) {
                TLMethod_messages_searchGlobal global=new TLMethod_messages_searchGlobal();
                global.q=j.query; global.min_date=j.from; global.max_date=j.to;
                global.offset_peer=new TLGen_InputPeer_inputPeerEmpty();
                global.filter=new TLGen_MessagesFilter_inputMessagesFilterEmpty(); global.limit=j.limit; q=global;
            } else {
                TLMethod_messages_search one=new TLMethod_messages_search();
                one.peer=mc.getInputPeer(j.dialog); one.q=j.query;
                if (j.topic>0) { one.flags|=2; one.top_msg_id=j.topic; }
                one.min_date=j.from; one.max_date=j.to; one.limit=j.limit;
                one.filter=new TLGen_MessagesFilter_inputMessagesFilterEmpty();
                if (j.mine) one.from_id=new TLGen_InputPeer_inputPeerSelf();
                q=one;
            }
            send(q,data -> collect(j,c,budget,rows,data,done,()->answer(j,rows,done)));
        } else {
            TLGen_Dialog d=mc.getDialog(j.dialog);
            if (j.unread && j.topic>0) {
                TLRPC.TL_forumTopic topic=mc.getTopicsController().findTopic(-j.dialog,j.topic);
                if (topic==null || topic.unread_count==0) { done.accept(NOTHING); return; }
                j.minimum=topic.read_inbox_max_id;
            } else if (j.unread) {
                if (d==null || d.unread_count==0 || mc.isForum(j.dialog)) { done.accept(NOTHING); return; }
                j.minimum=d.read_inbox_max_id;
            }
            page(j.before,j,c,budget,rows,done);
        }
    }

    /** Separate request slots let previews fetch up to four histories at a time. */
    void previewRequest(TLMethod<?> query,Consumer<TLObject> done) {
        sortRequest(query,(data,wait)->done.accept(data));
    }

    /** Sort histories share the same cancellation generation as ordinary previews. */
    void sortRequest(TLMethod<?> query,java.util.function.BiConsumer<TLObject,Integer> done) {
        awake();
        int generation=previewGeneration;
        long dialog=query instanceof TLMethod_messages_getHistory history?DialogObject.getPeerDialogId(history.peer):
            query instanceof TLMethod_messages_getReplies replies?DialogObject.getPeerDialogId(replies.peer):0;
        if (dialog>0 && !ChatHistory.known(host,dialog)) {
            ChatHistory.prepareUsers(host,Collections.singleton(dialog),()->generation==previewGeneration,()->{
                if (ChatHistory.known(host,dialog)) sortRequest(query,done);
                else done.accept(null,0);
            });
            return;
        }
        if (dialog>0 && !available(dialog)) { done.accept(null,0); return; }
        int[] id={0};
        id[0]=host.getConnectionsManager().sendRequest(query,(data,error)->AndroidUtilities.runOnUIThread(()->{
            if (generation!=previewGeneration || !previewRequests.remove(id[0])) return;
            int wait=0;
            if (error!=null && error.text!=null && error.text.matches("FLOOD_(PREMIUM_)?WAIT_[0-9]+")) {
                try { wait=Math.min(86400,Integer.parseInt(error.text.substring(error.text.lastIndexOf('_')+1))); }
                catch (NumberFormatException ignored) { wait=86400; }
            }
            done.accept(error==null && (dialog<=0 || ChatHistory.known(host,dialog) && available(dialog))?data:null,wait);
        }),ConnectionsManager.RequestFlagFailOnServerErrors);
        previewRequests.add(id[0]);
    }

    List<TLRPC.Message> cached(long dialog,int topic,int count) {
        if (!ChatHistory.known(host,dialog) || !available(dialog)) return new ArrayList<>();
        TLGen_Dialog peer=mc.getDialog(dialog);
        int top=peer==null?0:peer.top_message;
        if (topic!=0) {
            TLRPC.TL_forumTopic thread=dialog<0?mc.getTopicsController().findTopic(-dialog,topic):null;
            top=thread==null?0:thread.top_message;
        }
        List<TLRPC.Message> list=recent.get(dialog+"/"+topic);
        if (list!=null && !list.isEmpty() && (topic==0 && top==0 || top>0 && list.get(0).id==top))
            return new ArrayList<>(list.subList(0,Math.min(count,list.size())));
        ArrayList<TLRPC.Message> found=new ArrayList<>();
        List<MessageObject> local=topic==0?mc.dialogMessage.get(dialog):null;
        if (local!=null) for (MessageObject message:local) {
            TLRPC.Message m=message.messageOwner;
            if (m!=null && m.id>0 && MessageObject.getPeerId(m.peer_id)==dialog && (top==0 || m.id==top)) {
                found.add(m);
                break;
            }
        }
        return found;
    }

    private void preview(Job j,Conversation c,int budget,Consumer<String> done) {
        int generation=++previewGeneration;
        Map<Long,List<TLRPC.Message>> loaded=new HashMap<>();
        Preview.Batch<Long,JsonObject> batch=new Preview.Batch<>(j.targets,(dialog,callback)->{
            if (!available(dialog)) { callback.accept(null); return; }
            int topic=c.topics.getOrDefault(dialog,0);
            List<TLRPC.Message> messages=cached(dialog,topic,j.limit);
            if (messages.size()>=j.limit) {
                previewRows(c,dialog,messages,loaded,true,callback);
                return;
            }
            int offset=messages.isEmpty()?0:messages.get(messages.size()-1).id;
            TLMethod<?> q=ChatHistory.query(mc.getInputPeer(dialog),topic,offset,0,j.limit-messages.size());
            previewRequest(q,data->{
                if (generation!=previewGeneration) return;
                if (!(data instanceof TLGen_messages_Messages part) || !available(dialog)) {
                    previewRows(c,dialog,messages,loaded,false,callback);
                    return;
                }
                mc.putUsers(part.users,false);
                mc.putChats(part.chats,false);
                if (!available(dialog)) { callback.accept(null); return; }
                Set<Integer> ids=new HashSet<>();
                for (TLRPC.Message m:messages) ids.add(m.id);
                for (TLRPC.Message m:part.messages)
                    if (m.id>0 && MessageObject.getPeerId(m.peer_id)==dialog && ids.add(m.id)) messages.add(m);
                messages.sort(Comparator.comparingInt((TLRPC.Message m)->m.id).reversed());
                if (messages.size()>j.limit) messages.subList(j.limit,messages.size()).clear();
                recent.put(dialog+"/"+topic,new ArrayList<>(messages));
                previewRows(c,dialog,messages,loaded,true,callback);
            });
        },results->Aside.make(()->{
            Map<Long,Integer> sizes=new HashMap<>();
            results.forEach((dialog,row)->{ if (row!=null) sizes.put(dialog,row.toString().length()); });
            return sizes;
        },sizes->{
            if (generation!=previewGeneration) return;
            previewBatch=null;
            if (sizes==null) { done.accept("Could not read."); return; }
            JsonArray rows=new JsonArray();
            boolean all=true;
            int size=40;
            for (Map.Entry<Long,JsonObject> entry:results.entrySet()) {
                long dialog=entry.getKey();
                JsonObject row=entry.getValue();
                if (!available(dialog) || row==null) { all=false; continue; }
                if (size+sizes.get(dialog)+1>budget) { all=false; break; }
                List<TLRPC.Message> messages=loaded.getOrDefault(dialog,Collections.emptyList());
                if (messages.stream().anyMatch(m->!ChatHistory.valid(account,dialog,m,false))) { all=false; continue; }
                size+=sizes.get(dialog)+1;
                all&=row.get("complete").getAsBoolean();
                rows.add(row);
                j.peers.add(dialog);
                if (!messages.isEmpty()) {
                    j.loaded.put(dialog,messages);
                    Conversation.Step step=new Conversation.Step(dialog,title(dialog),getString(R.string.HqAiAnyTime));
                    step.count=messages.size();
                    j.steps.add(step);
                }
            }
            JsonObject result=new JsonObject();
            result.add("chats",rows);
            result.addProperty("complete",all);
            write(result,generation,done);
        }));
        previewBatch=batch;
        batch.start();
    }

    /** Names, dates and texts are made aside, the numbers and labels of the conversation belong to the UI thread. */
    private static final class Read {
        final TLRPC.Message message;
        final long dialog;
        final JsonObject row;
        final int length;
        Read(long dialog,TLRPC.Message message,JsonObject row) {
            this.dialog=dialog;
            this.message=message;
            this.row=row;
            length=row.toString().length();
        }
    }

    private void previewRows(Conversation c,long dialog,List<TLRPC.Message> messages,
                             Map<Long,List<TLRPC.Message>> loaded,boolean complete,Consumer<JsonObject> done) {
        if (!available(dialog)) { done.accept(null); return; }
        int generation=previewGeneration;
        boolean forum=mc.isForum(dialog);
        ChatHistory history=new ChatHistory(host,dialog,null,c.topics.getOrDefault(dialog,0));
        List<TLRPC.Message> source=new ArrayList<>(messages);
        Aside.make(()->{
            TLGen_messages_Messages_messages data=new TLGen_messages_Messages_messages();
            List<Read> made=new ArrayList<>();
            for (int i=source.size()-1;i>=0;i--) {
                JsonObject row=history.digestMessage(data,source.get(i),forum);
                if (row==null) continue;
                row.addProperty("text",Preview.text(str(row,"text")));
                row.addProperty("name",Conversation.safe(str(row,"name")));
                made.add(new Read(dialog,source.get(i),row));
            }
            return made;
        },made->{
            if (generation!=previewGeneration) return;
            if (made==null || !available(dialog)) { done.accept(null); return; }
            JsonArray rows=new JsonArray();
            List<TLRPC.Message> accepted=new ArrayList<>();
            for (Read read:made) {
                read.row.addProperty("number",c.number(dialog,read.message.id));
                read.row.addProperty("chat",c.label(dialog));
                rows.add(read.row);
                accepted.add(read.message);
            }
            loaded.put(dialog,accepted);
            JsonObject result=new JsonObject();
            result.addProperty("chat",c.label(dialog));
            result.addProperty("title",title(dialog));
            result.add("messages",rows);
            result.addProperty("complete",complete);
            done.accept(result);
        });
    }

    private void page(int offset,Job j,Conversation c,int budget,JsonArray rows,Consumer<String> done) {
        TLMethod<?> q=ChatHistory.query(mc.getInputPeer(j.dialog),j.topic,offset,j.minimum,
            j.paged?j.limit-100:Math.min(100,j.limit));
        if (offset==0) {
            if (q instanceof TLMethod_messages_getHistory h) h.offset_date=j.to;
            else if (q instanceof TLMethod_messages_getReplies replies) replies.offset_date=j.to;
        }
        send(q,data -> collect(j,c,budget,rows,data,done,() -> {
            if (data instanceof TLGen_messages_Messages part && j.cut && !j.full && j.limit>100 && !j.paged && available(j.dialog)) {
                j.paged=true;
                page(part.messages.get(part.messages.size()-1).id,j,c,budget,rows,done);
            } else answer(j,rows,done);
        }));
    }

    /** Adds what was read to rows, then goes on with ready. A failure ends the call at once. */
    private void collect(Job j,Conversation c,int budget,JsonArray rows,TLObject data,Consumer<String> done,Runnable ready) {
        if (!(data instanceof TLGen_messages_Messages part)) { done.accept("Could not read."); return; }
        Set<Long> restricted=new HashSet<>();
        for (TLGen_Chat group:part.chats) if (group.noforwards) restricted.add(-group.id);
        mc.putUsers(part.users,false);
        mc.putChats(part.chats,false);
        Set<Long> dialogs=new HashSet<>();
        if (j.dialog==0) for (TLRPC.Message m:part.messages) dialogs.add(MessageObject.getPeerId(m.peer_id));
        int generation=previewGeneration;
        ChatHistory.prepareUsers(host,dialogs,()->generation==previewGeneration,
            ()->collectRows(j,c,budget,rows,part,restricted,done,ready));
    }

    private void collectRows(Job j,Conversation c,int budget,JsonArray rows,TLGen_messages_Messages part,
                             Set<Long> restricted,Consumer<String> done,Runnable ready) {
        int asked=j.search || j.limit<100?j.limit:j.paged?j.limit-100:100;
        TLRPC.Message last=part.messages.isEmpty()?null:part.messages.get(part.messages.size()-1);
        j.cut=last!=null && part.messages.size()>=asked && last.date>=j.from && last.id>j.minimum;
        List<TLRPC.Message> accepted=new ArrayList<>();
        Map<Long,ChatHistory> histories=new HashMap<>();
        Map<Long,Boolean> forums=new HashMap<>();
        for (TLRPC.Message m:part.messages) {
            long id=MessageObject.getPeerId(m.peer_id);
            if (!ChatHistory.known(host,id) || m.id<=j.minimum || j.dialog!=0 && id!=j.dialog || restricted.contains(id) || !available(id) || m.date<j.from ||
                j.to>0 && m.date>=j.to || j.before>0 && m.id>=j.before || j.mine && !m.out || j.unread && m.out) continue;
            histories.computeIfAbsent(id,dialog->new ChatHistory(host,dialog,null));
            forums.computeIfAbsent(id,mc::isForum);
            accepted.add(m);
        }
        int generation=previewGeneration;
        Aside.make(()->{
            List<Read> made=new ArrayList<>();
            for (TLRPC.Message m:accepted) {
                long id=MessageObject.getPeerId(m.peer_id);
                JsonObject row=histories.get(id).digestMessage(part,m,forums.get(id));
                if (row==null) continue;
                row.addProperty("name",Conversation.safe(str(row,"name")));
                made.add(new Read(id,m,row));
            }
            return made;
        },made->{
            if (generation!=previewGeneration) return;
            if (made==null) { done.accept("Could not read."); return; }
            Map<Long,String> titles=new HashMap<>();
            Map<Long,Integer> extra=new HashMap<>();
            for (Read read:made) {
                if (rows.size()>=j.limit) break;
                long id=read.dialog;
                String label=c.label(id);
                String title=titles.computeIfAbsent(id,this::title);
                int length=read.length+extra.computeIfAbsent(id,dialog->
                    label.length()+(j.dialog==0?new JsonPrimitive(title).toString().length():0)+50);
                if (j.size+length>budget) { j.cut=j.full=true; break; }
                read.row.addProperty("chat",label);
                if (j.dialog==0) read.row.addProperty("title",title);
                read.row.addProperty("number",c.number(id,read.message.id,j.scheduled));
                j.size+=length;
                rows.add(read.row);
                if (j.peers.add(id)) j.steps.add(new Conversation.Step(id,title,j.period()));
                for (Conversation.Step step:j.steps) if (step.dialog==id) step.count++;
                j.loaded.computeIfAbsent(id,k -> new ArrayList<>()).add(read.message);
            }
            ready.run();
        });
    }

    private void answer(Job j,JsonArray rows,Consumer<String> done) {
        JsonArray ordered=new JsonArray();
        for (int i=rows.size()-1;i>=0;i--) ordered.add(rows.get(i));
        JsonObject result=new JsonObject();
        result.add("messages",ordered);
        result.addProperty("truncated",j.cut);
        write(result,previewGeneration,done);
    }
}
