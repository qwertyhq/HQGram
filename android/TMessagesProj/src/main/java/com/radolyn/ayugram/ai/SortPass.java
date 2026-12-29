package com.radolyn.ayugram.ai;

import android.os.SystemClock;
import com.google.gson.*;
import java.util.*;
import java.util.function.*;
import org.telegram.messenger.*;
import org.telegram.tgnet.TLRPC;
import static com.radolyn.ayugram.ai.AiSettings.account;

/** Owns one sort call. Telegram state is read on the UI thread in short slices. */
final class SortPass implements ChatSort.Backend {
    private final ChatSession session;
    private final ChatTools tools;
    private final ChatTools.Job job;
    private final String model;
    private final ArrayList<ChatSort.Row> rows=new ArrayList<>();
    private final Set<Http> calls=new HashSet<>();
    private final Map<String,List<TLRPC.Message>> sources=new HashMap<>();
    private final Set<String> unavailable=new HashSet<>();
    private final ArrayDeque<Runnable> history=new ArrayDeque<>();
    private final Runnable resume=this::pump;
    private int pending;
    private long waitUntil;
    private boolean cancelled,automatic;
    private ChatSort engine;

    SortPass(ChatSession session,ChatTools.Job job,String model) {
        this.session=session;
        this.tools=session.tools;
        this.job=job;
        this.model=model;
    }

    void prepare(IntConsumer ready) {
        List<Long> ids=tools.candidates(job);
        collect(ids,0,ready);
    }

    private void collect(List<Long> ids,int index,IntConsumer ready) {
        if (!live()) return;
        long until=SystemClock.elapsedRealtime()+5;
        do {
            if (index==ids.size()) { ready.accept(rows.size()); return; }
            long id=ids.get(index++);
            JsonObject row=tools.describe(job,id);
            if (row==null) continue;
            TLRPC.ChatFull group=id<0?tools.mc.getChatFull(-id):null;
            if (group!=null && group.about!=null) row.addProperty("description",Conversation.safe(group.about));
            TLRPC.Dialog dialog=tools.mc.getDialog(id);
            if (dialog!=null) row.addProperty("last_message_date",dialog.last_message_date);
            ChatSort.Row candidate=new ChatSort.Row(session.chat.label(id),Http.str(row,"title"),Http.str(row,"kind"),row);
            if(job.inside)candidate.pendingCharacters=3*166+16;
            rows.add(candidate);
        } while (SystemClock.elapsedRealtime()<until);
        int next=index;
        AndroidUtilities.runOnUIThread(()->collect(ids,next,ready),1);
    }

    void start(boolean automatic,int context,BiConsumer<Integer,Integer> progress,Consumer<ChatSort.Result> done) {
        this.automatic=automatic;
        Provider provider=account.provider();
        Http request=account.request();
        String key=request.modelKey(model);
        String effort=ChatSort.lowest(Http.levels.getOrDefault(key,Collections.emptySet()));
        engine=new ChatSort(rows,job.looking,provider!=null && provider.local(),context,effort,
            ChatSort.Batch.instructions(job.looking).length(),key,tools.complete,this,progress,done);
        engine.start();
    }

    @Override public boolean live() {
        return !cancelled && session.valid() && session.running() && model.equals(account.get("model"));
    }

    @Override public boolean allowed(ChatSort.Row row) {
        Long id=session.chat.chats.get(row.label);
        if (id==null || unavailable.contains(row.label) || !tools.available(id)) return false;
        if (automatic && !account.fullAccess(session.owner)) return false;
        for (TLRPC.Message message:sources.getOrDefault(row.label,Collections.emptyList()))
            if (!ChatHistory.valid(tools.account,id,message,false)) return false;
        return true;
    }

    @Override public void classify(ChatSort.Batch batch,Consumer<ChatSort.Reply> done) {
        if (!job.inside) { authorize(batch,done); return; }
        int[] left={batch.rows.size()};
        for (ChatSort.Row row:batch.rows) history.add(()->load(row,()->{
            if (--left[0]==0) authorize(batch,done);
        }));
        pump();
    }

    private void pump() {
        if (!live() || history.isEmpty()) return;
        long delay=waitUntil-SystemClock.elapsedRealtime();
        AndroidUtilities.cancelRunOnUIThread(resume);
        if (delay>0) { AndroidUtilities.runOnUIThread(resume,delay); return; }
        long until=SystemClock.elapsedRealtime()+5;
        while (pending<4 && !history.isEmpty()) {
            history.remove().run();
            if (SystemClock.elapsedRealtime()>=until) { AndroidUtilities.runOnUIThread(resume,1); break; }
        }
    }

    private void load(ChatSort.Row row,Runnable done) {
        if (!allowed(row) || sources.containsKey(row.label)) { done.run(); return; }
        long id=session.chat.chats.get(row.label);
        int topic=session.chat.topics.getOrDefault(id,0);
        List<TLRPC.Message> cached=tools.cached(id,topic,3);
        if (cached.size()>=3) { attach(row,id,cached); done.run(); return; }
        int offset=cached.isEmpty()?0:cached.get(cached.size()-1).id;
        pending++;
        tools.sortRequest(ChatHistory.query(tools.mc.getInputPeer(id),topic,offset,0,3-cached.size()),(data,wait)->{
            if (!live()) return;
            pending--;
            if (wait>0) {
                waitUntil=Math.max(waitUntil,SystemClock.elapsedRealtime()+wait*1000L);
                history.addFirst(()->load(row,done));
            } else {
                if (data instanceof TLRPC.messages_Messages part && allowed(row)) {
                    tools.mc.putUsers(part.users,false);
                    tools.mc.putChats(part.chats,false);
                    cached.addAll(part.messages);
                    attach(row,id,cached);
                } else unavailable.add(row.label);
                done.run();
            }
            pump();
        });
    }

    private void attach(ChatSort.Row row,long id,List<TLRPC.Message> messages) {
        JsonArray text=new JsonArray();
        List<TLRPC.Message> used=new ArrayList<>();
        Set<Integer> seen=new HashSet<>();
        for (TLRPC.Message m:messages) {
            if (!ChatHistory.valid(tools.account,id,m,false) || !seen.add(m.id) || m.message==null) continue;
            String clean=Conversation.safe(m.message);
            if (clean.isEmpty()) continue;
            text.add(clean);
            used.add(m);
            if (used.size()==3) break;
        }
        sources.put(row.label,used);
        row.data.add("messages",text);
        row.pendingCharacters=0;
    }

    private void authorize(ChatSort.Batch batch,Consumer<ChatSort.Reply> done) {
        if (!live()) { done.accept(ChatSort.Reply.failed()); return; }
        Http request=account.request();
        request.effort=ChatSort.lowest(Http.levels.getOrDefault(request.modelKey(model),Collections.emptySet()));
        request.beforeSend=()->ChatSession.verifyOnUi(()->live() && calls.contains(request)
            && batch.rows.stream().allMatch(this::allowed));
        calls.add(request);
        new Thread(()->{
            try {
                String token=account.token(request);
                AndroidUtilities.runOnUIThread(()->{
                    if (!live() || !calls.contains(request)) return;
                    // Recheck after token refresh. The next attempt omits any newly closed chats.
                    if (!batch.rows.stream().allMatch(this::allowed)) {
                        calls.remove(request);
                        done.accept(ChatSort.Reply.failed());
                        return;
                    }
                    new Thread(()->send(request,token,batch,done),"Assistant sort").start();
                });
            } catch (Exception error) { finish(request,done,failure(error)); }
        },"Assistant sort authorization").start();
    }

    private void send(Http request,String token,ChatSort.Batch batch,Consumer<ChatSort.Reply> done) {
        JsonArray input=new JsonArray();
        input.add(ReadTools.message("user",batch.input().toString()));
        try {
            String[] answer={""};
            request.generate(token,model,input,batch.instructions(),text->answer[0]=text);
            finish(request,done,ChatSort.Reply.ok(answer[0]));
        } catch (Exception error) {
            if(ReadTools.tooLong(error))ReadTools.learn(request.modelKey(model),input.toString().length()+batch.instructions().length());
            finish(request,done,failure(error));
        }
    }

    private ChatSort.Reply failure(Exception e) {
        if(ReadTools.tooLong(e))return ChatSort.Reply.tooLong();
        return e instanceof Http.Failure f && ("subscription_sharing_usage_limit_exceeded".equals(f.code) || f.status==402)
            ?ChatSort.Reply.limited():ChatSort.Reply.failed();
    }

    private void finish(Http request,Consumer<ChatSort.Reply> done,ChatSort.Reply reply) {
        AndroidUtilities.runOnUIThread(()->{ if (calls.remove(request)) done.accept(reply); });
    }

    @Override public void cancel() {
        AndroidUtilities.cancelRunOnUIThread(resume);
        history.clear();
        for (Http request:calls) request.cancel();
        calls.clear();
        tools.cancel();
    }

    void partial() {
        if (engine!=null) engine.stop();
    }

    void stop() {
        cancelled=true;
        cancel();
    }
}
