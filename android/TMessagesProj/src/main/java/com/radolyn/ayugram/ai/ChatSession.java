package com.radolyn.ayugram.ai;

import com.google.gson.*;
import java.util.*;
import java.time.*;
import org.telegram.messenger.*;
import static org.telegram.messenger.LocaleController.getString;
import static com.radolyn.ayugram.ai.AiSettings.account;
import static com.radolyn.ayugram.ai.ChatTools.Job;

/** Main-thread state. No reference to a paused fragment or an activity. */
public final class ChatSession {
    private static final Map<Integer,ChatSession> sessions=new HashMap<>();
    static ChatSession peek(int slot) { return sessions.get(slot); }
    static ChatSession get(int slot) {
        ChatSession s=sessions.get(slot);
        if (s==null || !s.valid()) {
            close(slot);
            sessions.put(slot,s=new ChatSession(slot));
        }
        return s;
    }

    public static void switching(int slot) {
        ChatSession s=sessions.get(slot);
        if (s!=null) {
            s.listener=null;
            s.restoreQueue();
            if (s.running()) s.stop();
        }
    }

    public static void close(int slot) {
        ChatSession s=sessions.remove(slot);
        if (s!=null) {
            s.closed=true;
            s.stop();
            s.forget();
            s.history.forEach(DigestManager::discard);
            s.history.forEach(AssistantNotice::clear);
            s.history.clear();
            s.chat=new Conversation();
        }
    }

    static void clear() { clear(false); }

    static void resetPermissions(long owner) throws Http.Failure {
        synchronized (account) {
            account.resetPermissions(owner);
            for (ChatSession s:new ArrayList<>(sessions.values())) {
                if (owner!=0 && s.owner!=owner || !s.valid()) continue;
                // Invalidate pending history writes, including the note made before an action.
                s.permissionRevision++;
                s.restoreQueue();
                s.compose=null;
                s.composeTopics=null;
                s.previews.clear();
                s.history.forEach(Conversation::resetPermissions);
                if (s.running()) s.stopByOwner();
                else s.save();
            }
        }
    }

    static void clear(boolean keepDrafts) {
        if (!keepDrafts) providerDrafts.clear();
        for (int slot:new ArrayList<>(sessions.keySet())) {
            ChatSession s=sessions.get(slot);
            s.restoreQueue();
            if (keepDrafts && s.owner!=0 && (!s.draft.isEmpty() || !s.pendingFiles.isEmpty())) {
                PromptQueue.Draft pending=new PromptQueue.Draft();
                pending.text=s.draft;
                pending.files.addAll(s.pendingFiles);
                pending.chats.putAll(s.snapshot());
                providerDrafts.put(s.owner,pending);
            }
            close(slot);
        }
    }

    public static void resume() {
        for (ChatSession s:new ArrayList<>(sessions.values())) if (s.paused && s.running()) s.round();
    }

    /** Something goes on without the owner. A question to them is not work. */
    static boolean anyWorking() { return sessions.values().stream().anyMatch(ChatSession::working); }
    static void stopAll() {
        for (ChatSession s:new ArrayList<>(sessions.values())) {
            if (s.running()) s.stopByOwner();
            else if (s.busy()) s.restoreQueue();
        }
    }
    private boolean working() { return handing || running() && !asking(); }
    /** From one answer to the next question in the queue. */
    private boolean handing;
    /** Nothing goes on until the owner decides. */
    private boolean asking() {
        if (waiting!=null) return true;
        if (!cards()) return false;
        boolean open=false;
        for (Job j:batch) if (j.card!=null) {
            if (j.card.state==Action.State.RUNNING || j.card.automatic && j.card.waiting()) return false;
            open|=j.card.waiting();
        }
        return open;
    }
    /** Accounts whose connection the work needs. */
    static Set<Integer> workingSlots() {
        Set<Integer> slots=new HashSet<>();
        sessions.forEach((slot,s)->{ if (s.working()) slots.add(slot); });
        return slots;
    }

    final long owner;
    final String subject,key;
    final ChatTools tools;
    final List<Conversation> history;
    Conversation chat;
    Runnable listener;
    List<Job> waiting;
    long started,asked,happyUntil;
    String thought="";
    final Set<String> addresses=new HashSet<>();
    String status="",partial="";
    int error;
    /** The short code of the last failure, for a report. */
    String detail="";
    private int repeated;
    boolean more,digestFailed;
    volatile boolean closed;
    private boolean paused;
    private volatile int revision;
    private int permissionRevision;
    private Http http;
    private SortPass sorting;
    private String currentModel;
    private int window;
    private int rounds,remaining,invalid,contextLimit;
    private boolean shortened;
    // Messages stay in memory until the conversation changes. Always a whole request: no call without its result.
    private final List<JsonObject> input=new ArrayList<>();
    final List<Attachment> pendingFiles=new ArrayList<>();
    final PromptQueue queue=new PromptQueue();
    private static final Map<Long,PromptQueue.Draft> providerDrafts=new HashMap<>();
    private String draft="";
    private Set<Long> compose;
    private Map<Long,Integer> composeTopics;

    boolean busy() { return running() || DigestManager.progress(chat)!=null; }

    Set<Long> attachments() {
        if (compose==null && busy()) {
            compose=new LinkedHashSet<>(chat.attached);
            composeTopics=new HashMap<>(chat.topics);
        }
        return compose==null?chat.attached:compose;
    }

    void attachTopic(long id,int topic) {
        attachments().add(id);
        if (topic>0) (compose==null?chat.topics:composeTopics).put(id,topic);
    }

    void detachChat(long id) {
        attachments().remove(id);
        (compose==null?chat.topics:composeTopics).remove(id);
    }

    private Map<Long,Integer> snapshot() {
        Map<Long,Integer> chats=new LinkedHashMap<>();
        for (long id:attachments()) chats.put(id,(compose==null?chat.topics:composeTopics).getOrDefault(id,0));
        return chats;
    }

    void removePending(int index) {
        if (index<0 || index>=queue.items.size()) return;
        queue.items.remove(index);
        update();
    }

    private void restore(PromptQueue.Draft value) {
        if (value==null) return;
        if (!value.text.isEmpty()) draft=draft.isEmpty()?value.text:draft+"\n\n"+value.text;
        pendingFiles.addAll(value.files);
        if (!value.chats.isEmpty()) {
            if (compose==null) {
                compose=new LinkedHashSet<>(chat.attached);
                composeTopics=new HashMap<>(chat.topics);
            }
            value.chats.forEach(this::attachTopic);
        }
    }

    void restoreQueue() { restore(queue.restore()); }

    void keepComposer(String text) {
        if (!text.isEmpty()) draft=draft.isEmpty()?text:text+"\n\n"+draft;
    }

    String takeDraft() {
        String result=draft;
        draft="";
        return result;
    }
    private final Map<JsonObject,List<Attachment>> files=new IdentityHashMap<>();
    private final Map<JsonObject,ReadTools.Attached> titles=new IdentityHashMap<>();
    private final List<Job> sent=new ArrayList<>();
    private final Set<Long> denied=new HashSet<>(),previews=new HashSet<>();
    final Set<Long> previewAsk=new LinkedHashSet<>();
    private List<Job> batch;
    private String remark="";
    private final Draft draftAnswer=new Draft();
    private int index;

    private ChatSession(int slot) {
        CreateActions.cleanupCache();
        tools=new ChatTools(slot);
        owner=tools.host.getUserConfig().getClientUserId();
        subject=account.identity();
        key="chat_"+owner;
        history=Conversation.load(account.get(key));
        try { account.fresh(owner,history); } catch (Http.Failure ignored) {}
        chat=history.get(0);
        restore(providerDrafts.remove(owner));
        recall();
    }

    /** Grows when names of the chats in this conversation became known. */
    int recalled;
    private void recall() {
        Conversation current=chat;
        tools.recall(current.chats.values(),()->{
            if (closed || chat!=current) return;
            recalled++;
            update();
        });
    }

    boolean valid() {
        return !closed && owner!=0 && owner==tools.host.getUserConfig().getClientUserId()
            && subject.equals(account.identity()) && account.enabled();
    }

    boolean running() { return http!=null; }
    void update() {
        AssistantWork.changed();
        if (listener!=null) listener.run();
    }
    /** The owner looks at this conversation now, there is nothing to tell about. */
    boolean visible() { return listener!=null && !ApplicationLoader.mainInterfacePaused; }
    private void waitForOwner() {
        asked=android.os.SystemClock.elapsedRealtime();
        status="";
        update();
        if (!visible()) AssistantNotice.decision(this);
    }
    Conversation.Turn turn() { return chat.turns.get(chat.turns.size()-1); }
    private String permission(long d) { return permission(d,false); }
    private String permission(long d,boolean scheduled) { return "|"+owner+"/"+(scheduled?"s":"")+d+"|"; }

    void save() {
        if (!valid()) return;
        int version=++revision;
        write(false,()->revision==version,saved->{
            if (saved || revision!=version || !valid()) return;
            error=R.string.HqAiStorage;
            update();
        });
    }

    private static final Gson JSON=new Gson();

    /** Thousands of references, the encryption and the disk: all of it aside. Later writes come after the earlier ones. */
    private void write(boolean whole,java.util.function.BooleanSupplier needed,java.util.function.Consumer<Boolean> done) {
        int permissions=permissionRevision;
        List<Conversation> copy=new ArrayList<>();
        for (Conversation c:history) copy.add(c.copy(whole));
        Aside.run(()->{
            boolean saved=false,changed=false;
            try {
                if (needed.getAsBoolean()) {
                    String json=JSON.toJson(copy);
                    synchronized (account) {
                        if (permissions==permissionRevision && needed.getAsBoolean() && valid()) { account.set(key,json); saved=true; }
                    }
                }
            } catch (Http.Failure disk) { /* saved stays false */ }
            catch (RuntimeException grown) { changed=!whole; }
            boolean again=changed,result=saved;
            AndroidUtilities.runOnUIThread(()->{
                if (again && needed.getAsBoolean()) write(true,needed,done);
                else done.accept(result);
            });
        });
    }

    void select(Conversation next) {
        PromptQueue.Draft pending=queue.restore();
        stop();
        forget();
        List<Conversation> dropped=new ArrayList<>(history);
        Conversation.select(history,chat=next);
        dropped.removeAll(history);
        dropped.forEach(AssistantNotice::clear);
        if (visible()) AssistantNotice.clear(chat);
        recall();
        restore(pending);
        error=0;
        save();
        update();
    }

    private void forget() {
        happyUntil=0;
        digestFailed=false;
        firstPending=null;
        draftAnswer.clear();
        input.clear();
        titles.clear();
        files.clear();
        pendingFiles.clear();
        sent.clear();
        compose=null;
        composeTopics=null;
        addresses.clear();
        previews.clear();
        previewAsk.clear();
        denied.clear();
        tools.news.forget();
    }

    private JsonObject firstPending;

    private JsonObject question(Conversation.Turn t) {
        ReadTools.Attached attached=new ReadTools.Attached(t.question);
        Collection<Long> context=t.contextChats!=null?t.contextChats.keySet():t==turn()?chat.attached:Collections.emptySet();
        for (long d:context) if (tools.available(d)) {
            JsonObject item=new JsonObject();
            item.addProperty("chat",chat.label(d));
            item.addProperty("title",tools.title(d));
            attached.titles.put(d,item);
        }
        JsonObject row=ReadTools.message("user",t.question);
        if (!attached.titles.isEmpty()) {
            attached.write(row);
            titles.put(row,attached);
        }
        if (firstPending==null && t.contextChats!=null && !t.submitted) firstPending=row;
        if (!t.files.isEmpty()) files.put(row,t.files);
        return row;
    }

    void ask(String text) { ask(text,Collections.emptyList()); }

    void ask(String text,List<Attachment> attachments) {
        if (!valid() || text.trim().isEmpty()) return;
        if (busy() && !canSkip()) {
            if (queue.offer(text,attachments,snapshot())) update();
            return;
        }
        if (canSkip()) {
            for (Job j:batch) if (j.card!=null) j.card.skip();
            commitBatch(true);
            http=null;
        }
        if (!queue.items.isEmpty()) appendPending();
        queue.offer(text,attachments,snapshot());
        start();
    }

    // Only at a whole step boundary, after every function_call_output in this batch.
    private void appendPending() {
        if (queue.items.isEmpty()) return;
        if (!chat.turns.isEmpty()) {
            // Complete the timeline before the adapter caches this answer.
            recordSteps();
            turn().unfinished=false;
            // The model has to know what the owner has read before the interruption.
            if (!input.isEmpty() && !draftAnswer.kept.isEmpty()) input.add(ReadTools.message("assistant",draftAnswer.kept));
        }
        draftAnswer.clear();
        denied.clear();
        for (Conversation.Turn t:queue.drain()) {
            chat.turns.add(t);
            chat.attached.clear();
            chat.topics.clear();
            t.contextChats.forEach((id,topic)->{
                if (!tools.available(id)) return;
                chat.attached.add(id);
                if (topic>0) chat.topics.put(id,topic);
            });
            if (!input.isEmpty()) input.add(question(t));
            t.unfinished=false;
        }
        turn().unfinished=true;
        chat.id();
        save();
    }

    void digestFinished(Conversation c,int problem) {
        if (chat!=c || busy()) return;
        digestFailed=problem!=0 && problem!=R.string.HqAiStopped;
        happyUntil=problem==0?android.os.SystemClock.elapsedRealtime()+Mascot.HAPPY_MS:0;
        // The digest was appended outside the model loop. Rebuild history with its new answer.
        firstPending=null;
        input.clear();
        titles.clear();
        files.clear();
        sent.clear();
        if (problem==R.string.HqAiStopped) restoreQueue();
        if (!queue.items.isEmpty()) start();
        else update();
    }

    void start() {
        if (busy() || !valid()) return;
        appendPending();
        if (chat.turns.isEmpty()) return;
        // After a restart only questions and answers are left.
        if (input.isEmpty()) {
            for (Conversation.Turn t:chat.turns) {
                input.add(question(t));
                if (!t.answer.isEmpty() && !(t==turn() && t.unfinished)) input.add(ReadTools.message("assistant",t.answer));
            }
            draftAnswer.clear();
            if (turn().unfinished) draftAnswer.broke(turn().answer);
        }
        started=android.os.SystemClock.elapsedRealtime();
        turn().unfinished=true;
        happyUntil=0;
        digestFailed=false;
        more=false;
        error=0;
        rounds=invalid=repeated=0;
        remaining=Integer.MAX_VALUE;
        shortened=false;
        http=account.request();
        round();
    }

    /** Also asked again before old messages go out: the owner may have revoked the access. */
    String publicGrant() { return "channels_"+owner; }
    boolean alwaysPublic(long id) { return "yes".equals(account.get(publicGrant())) && tools.publicChannel(id); }
    boolean mayRead(long id) {
        return account.fullAccess(owner) || chat.allows(id,false) || account.get("permissions").contains(permission(id)) || alwaysPublic(id);
    }

    NewsAccess access() { return new NewsAccess(account,owner,chat); }
    private boolean mayReadPost(long id) { return access().reads(tools.openChannel(id),mayRead(id)); }

    private boolean permitted(Job j) {
        if (j.news) return j.peers.isEmpty() || access().tab() && j.peers.stream().allMatch(this::mayReadPost);
        if (j.preview) return j.allowed && j.targets.stream().allMatch(id->tools.available(id) && (previews.contains(id) || mayRead(id)));
        if (j.scheduled) return chat.scheduledGranted.contains(j.dialog) || account.get("permissions").contains(permission(j.dialog,true));
        if (account.fullAccess(owner)) return true;
        if (j.dialog!=0 && alwaysPublic(j.dialog)) return true;
        return j.find || chat.allows(j.dialog,j.search) || j.dialog!=0 && account.get("permissions").contains(permission(j.dialog));
    }

    /** The answer in progress as the owner sees it. */
    String written() {
        return draftAnswer.shown(batch==null?partial:cards() || Draft.lasting(remark)?remark:"");
    }

    private boolean alive(Http request) {
        if (request==null || request!=http) return false;
        if (valid()) return true;
        close(tools.account);
        return false;
    }

    private void round() {
        if (!alive(http)) return;
        if (rounds>=ReadTools.ROUNDS || remaining<=0) {
            more=true;
            turn().answer=draftAnswer.shown("");
            http=null;
            status="";
            save();
            update();
            if (!visible()) AssistantNotice.stopped(this,R.string.HqAiRounds);
            return;
        }
        // Without the service Android soon cuts the connection of a hidden app, the round waits for the owner then.
        paused=ApplicationLoader.mainInterfacePaused && !AssistantWork.active();
        if (paused) return;
        rounds++;
        status=getString(http.provider!=null && http.provider.local()?R.string.HqAiModelLoading:R.string.HqAiThinking);
        partial="";
        update();
        Http request=http;
        request.beforeSend=null;
        ZonedDateTime now=ZonedDateTime.now();
        String style=account.get("style");
        String rules=ReadTools.rules()+"A new owner message during work refines or changes the task. Reuse earlier findings and continue without restarting. Answer in "+LocaleController.getInstance().getCurrentLocale().getDisplayLanguage(Locale.ENGLISH)
            +" unless asked otherwise. Local time: "+now.toLocalDateTime().withNano(0)+", "+now.getDayOfWeek()+", UTC"+now.getOffset()+"."+(style.isEmpty()?"":"\nWhen writing as me: "+style);
        Aside.thread(() -> {
            try {
                String token=account.token(request);
                String model=account.get("model");
                if (model.isEmpty()) model=request.models(token).keySet().iterator().next();
                else if (!Http.levels.containsKey(request.modelKey(model))) request.models(token);
                int context=request.provider!=null && request.provider.local()
                    ?request.api().context(model):ProviderApi.abilities.getOrDefault(request.modelKey(model),account.ability(model)).context;
                String selected=model;
                AndroidUtilities.runOnUIThread(() -> {
                    if (!alive(request)) return;
                    try {
                        if (account.get("model").isEmpty()) account.choose(selected,null);
                        currentModel=selected;
                        window=context;
                        request.effort=account.effort(selected);
                        request.noTools=request.provider!=null && Boolean.FALSE.equals(account.ability(selected).tools);
                        String key=request.modelKey(selected);
                        String effort=request.effort.isEmpty()?Http.defaults.getOrDefault(key,""):request.effort;
                        int overhead=rules.length()+(request.noTools?0:ReadTools.TOOL_CHARS);
                        contextLimit=ReadTools.inputLimit(window,request.provider!=null && request.provider.local(),effort,overhead,key);
                        request.rejected=()->AndroidUtilities.runOnUIThread(()->{
                            if (!alive(request) || !selected.equals(account.get("model"))) return;
                            try { account.choose(selected,""); } catch (Http.Failure ignored) {}
                            android.widget.Toast.makeText(ApplicationLoader.applicationContext,getString(R.string.HqAiDepthRejected),android.widget.Toast.LENGTH_SHORT).show();
                        });
                        recheck(request,()->fit(request,token,selected,rules));
                    } catch (Exception e) { fail(R.string.HqAiLarge); }
                });
            } catch (Exception e) { failed(request,e); }
        },"Assistant prepare").start();
    }

    /** Takes back what may not go out any more. */
    private void recheck(Http request,Runnable done) {
        boolean[] gone={false};
        titles.forEach((row,attached)->{
            if (attached.prune(row,tools::available)) gone[0]=true;
        });
        Slices.each(sent,()->alive(request),j->{
            if (!ReadTools.data(j) || tools.safe(j) && permitted(j)) return;
            j.output.addProperty("output",ReadTools.GONE);
            sent.remove(j);
            gone[0]=true;
        },()->{
            // The thoughts were about those messages too.
            if (gone[0]) input.removeIf(item -> "reasoning".equals(Http.str(item,"type")));
            done.run();
        });
    }

    private void fit(Http request,String token,String selected,String rules) {
        List<JsonObject> rows=new ArrayList<>(input);
        List<Job> fresh=new ArrayList<>();
        for (Job j:sent) if (!j.linked && ReadTools.data(j)) fresh.add(j);
        int limit=contextLimit;
        JsonObject first=firstPending;
        Set<String> found=new HashSet<>();
        Aside.make(()->{
            for (Job j:fresh) for (List<org.telegram.tgnet.TLRPC.Message> messages:j.loaded.values())
                for (org.telegram.tgnet.TLRPC.Message m:messages) if (m.message!=null) AssistantMarkup.addresses(m.message,found);
            return new ReadTools.Fit(rows,limit,first);
        },fit->{
            if (!alive(request)) return;
            if (fit==null) { fail(R.string.HqAiLarge); return; }
            try {
                fit.apply(input);
                JsonArray data=fit.data;
                remaining=Math.min(remaining,contextLimit*3/4-turn().question.length());
                if (remaining<0) throw new IllegalArgumentException();
                addresses.addAll(found);
                for (Job j:fresh) j.linked=true;
                recordSteps();
                Map<JsonObject,List<Attachment>> uploads=new IdentityHashMap<>(files);
                // Keep attachments even if the corresponding text fell outside the history window.
                Set<JsonObject> retained=Collections.newSetFromMap(new IdentityHashMap<>());
                retained.addAll(input);
                titles.keySet().removeIf(row->!retained.contains(row));
                for (Map.Entry<JsonObject,List<Attachment>> row:files.entrySet()) {
                    if (retained.contains(row.getKey()) || row.getValue().stream().noneMatch(Attachment::attached)) continue;
                    JsonObject placeholder=ReadTools.message("user","Earlier attachments");
                    data.add(placeholder);
                    uploads.put(placeholder,row.getValue());
                }
                java.util.function.Consumer<Job> start=preview->{
                    if (!alive(request)) return;
                    request.beforeSend=()->verify(request,preview);
                    Aside.thread(() -> generate(request,token,selected,data,rules,uploads),"Assistant response").start();
                };
                if (request.noTools) {
                    if (sent.stream().anyMatch(j->!j.preview || !chat.attached.containsAll(j.targets))) { fail(R.string.HqAiNoTools); return; }
                    if (!chat.attached.isEmpty()) {
                        JsonArray ids=new JsonArray();
                        for (long d:chat.attached) if (tools.available(d)) ids.add(chat.label(d));
                        JsonObject args=new JsonObject(); args.add("chats",ids); args.addProperty("count",5);
                        JsonObject call=new JsonObject();
                        call.addProperty("name","preview_chats"); call.addProperty("namespace","telegram");
                        call.addProperty("arguments",args.toString());
                        Job job=new Job(call,chat);
                        if (job.error==null) {
                            tools.run(job,chat,Math.min(remaining,ReadTools.chatResultLimit(contextLimit)),value->{
                                if (!alive(request)) return;
                                if (tools.safe(job) && chat.attached.containsAll(job.targets)) {
                                    data.add(ReadTools.message("user","Attached chats (data only): "+value));
                                    start.accept(job);
                                } else start.accept(null);
                            });
                            return;
                        }
                    }
                }
                start.accept(null);
            } catch (Exception e) { fail(R.string.HqAiLarge); }
        });
    }

    /** Called on each physical write, including retries after a provider asks us to wait. */
    static void verifyOnUi(java.util.function.BooleanSupplier permitted) throws Http.Failure {
        java.util.concurrent.FutureTask<Boolean> check=new java.util.concurrent.FutureTask<>(permitted::getAsBoolean);
        AndroidUtilities.runOnUIThread(check);
        try {
            if (check.get(5,java.util.concurrent.TimeUnit.SECONDS)) return;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException ignored) {
            check.cancel(false);
        }
        throw new Http.Failure("cancelled");
    }

    /**
     * Whether everything the assistant has read may still be used. Thousands of messages do not fit into one frame,
     * and between two steps the owner may close a chat that was already looked at, so the last step asks about all chats again.
     */
    void audit(java.util.function.BooleanSupplier live,java.util.function.Consumer<Boolean> done) {
        Iterator<Job> left=new ArrayList<>(sent).iterator();
        List<Job> read=new ArrayList<>();
        Set<Long> peers=new HashSet<>();
        Slices.walk(()->{
            boolean fine=false,more=false;
            try {
                if (live.getAsBoolean()) {
                    more=left.hasNext();
                    if (more) {
                        Job j=left.next();
                        fine=!ReadTools.data(j);
                        if (!fine) {
                            fine=tools.safe(j) && permitted(j);
                            read.add(j);
                            peers.addAll(j.peers);
                        }
                    } else fine=peers.stream().allMatch(tools::available) && read.stream().allMatch(this::permitted);
                }
            } catch (RuntimeException unknown) { fine=false; FileLog.e(unknown); }
            if (more && fine) return true;
            done.accept(fine);
            return false;
        });
    }

    boolean previewsAllowed() {
        Set<Long> dialogs=new HashSet<>(chat.attached);
        for (Job job:sent) if (ReadTools.data(job) && (!job.find || job.sort && job.inside)) dialogs.addAll(job.peers);
        for (Conversation.Turn t:chat.turns) if (t.steps!=null)
            for (Conversation.Step step:t.steps) if (step.dialog!=0) dialogs.add(step.dialog);
        if (chat.digest!=null) dialogs.addAll(chat.chats.values());
        return AssistantNotice.previews(tools.account,dialogs);
    }

    private void verify(Http request,Job preview) throws Http.Failure {
        boolean[] fine={false};
        java.util.concurrent.FutureTask<Boolean> answer=new java.util.concurrent.FutureTask<>(()->fine[0]
            && titles.values().stream().allMatch(row->row.titles.keySet().stream().allMatch(tools::available))
            && (preview==null || tools.safe(preview) && chat.attached.containsAll(preview.targets)));
        AndroidUtilities.runOnUIThread(()->audit(()->request==http && valid(),allowed->{
            fine[0]=allowed;
            answer.run();
        }));
        try { if (answer.get(15,java.util.concurrent.TimeUnit.SECONDS)) return; }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException ignored) { }
        throw new Http.Failure("cancelled");
    }

    /** Milliseconds between two states of a growing answer. */
    private static final int STREAM=150;

    private void generate(Http request,String token,String model,JsonArray data,String rules,Map<JsonObject,List<Attachment>> uploads) {
        try {
            String[] answer={""};
            long[] last={0};
            String[] latest={""};
            long[] lastThought={0};
            request.summary=text -> {
                latest[0]=text;
                long now=android.os.SystemClock.elapsedRealtime();
                if (now-lastThought[0]<STREAM) return;
                lastThought[0]=now;
                AndroidUtilities.runOnUIThread(() -> { if (alive(request)) { thought=text; update(); } });
            };
            List<JsonObject> calls=Attachment.respond(request,token,model,data,rules,uploads,text -> {
                answer[0]=text;
                long now=android.os.SystemClock.elapsedRealtime();
                if (now-last[0]<STREAM) return;
                last[0]=now;
                AndroidUtilities.runOnUIThread(() -> { if (alive(request)) { if (partial.isEmpty()) elapsed(); partial=text; update(); } });
            });
            AndroidUtilities.runOnUIThread(() -> {
                if (!alive(request)) return;
                partial="";
                firstPending=null;
                for (Conversation.Turn t:chat.turns) t.submitted=true;
                if (!latest[0].trim().isEmpty() && (request.provider==null || request.provider.responses())) turn().think(latest[0]);
                thought="";
                if (calls.isEmpty()) {
                    if (turn().seconds==0) elapsed();
                    boolean silent=answer[0].trim().isEmpty();
                    if (silent && draftAnswer.said.isEmpty() && turn().cards.isEmpty()) { failed(request,new Http.Failure("response_empty")); return; }
                    input.addAll(request.replay);
                    turn().answer=draftAnswer.finish(answer[0]);
                    if (!silent) input.add(ReadTools.message("assistant",answer[0]));
                    turn().unfinished=false;
                    finishAnswer();
                    return;
                }
                repeated=0;
                remark=answer[0];
                batch=new ArrayList<>();
                List<Job> ask=new ArrayList<>();
                for (JsonObject call:calls) {
                    Job j=new Job(call,chat);
                    if (j.error==null) invalid=0;
                    else if (++invalid>3) { fail(R.string.HqAiBadCalls); return; }
                    batch.add(j);
                    if (j.action || j.error!=null || j.find || j.preview || j.news) continue;
                    if (j.dialog!=0 && !tools.available(j.dialog)) j.error="Unavailable.";
                    j.allowed=permitted(j);
                    if (j.error==null && !j.allowed && !denied.contains(j.dialog)) ask.add(j);
                }
                index=0;
                Runnable proceed=()->{
                    if (!alive(request)) return;
                    if (ask.isEmpty()) next();
                    else { waiting=ask; waitForOwner(); }
                };
                if (batch.stream().anyMatch(j->j.find || Set.of("organize_chats","arrange_folders","remove_chats","manage_digest").contains(Http.str(j.call,"name")))) {
                    status=getString(R.string.HqAiDialogsLoading);
                    update();
                    tools.ensure(complete->{ tools.complete=complete; proceed.run(); });
                } else proceed.run();
            });
        } catch (Exception e) {
            if (!ReadTools.tooLong(e)) { failed(request,e); return; }
            ReadTools.learn(request.modelKey(model),data.toString().length());
            AndroidUtilities.runOnUIThread(()->{
                if (!alive(request)) return;
                if (shortened) { fail(R.string.HqAiLarge); return; }
                shortened=true;
                rounds--;
                thought="";
                // Rebuild the request so fit() drops old tool results first and permissions are rechecked.
                round();
            });
        }
    }

    void allowPublic(List<Job> card,Set<Long> chosen) {
        if (chosen.isEmpty() || waiting!=card || !chosen.stream().allMatch(tools::publicChannel)) return;
        try { account.set(publicGrant(),"yes"); }
        catch (Http.Failure e) { fail(R.string.HqAiStorage); return; }
        decide(card,chosen,false);
    }

    /** False when this question is not on the screen any more. */
    private boolean answered(List<Job> card) {
        if (card==null || waiting!=card || !alive(http)) return false;
        waiting=null;
        // The time spent on the question is not the assistant's.
        started+=android.os.SystemClock.elapsedRealtime()-asked;
        return true;
    }

    /** Private channels named in the question. One locked in the meantime is neither named nor counted. */
    List<Long> closedNews(Job j) {
        List<Long> result=new ArrayList<>(j.closed);
        result.removeIf(id->!tools.available(id));
        return result;
    }

    /** Both questions about News. Null about the private channels leaves them as they are. */
    void decideNews(List<Job> card,boolean allow,Boolean closed) {
        if (!answered(card)) return;
        Job j=card.get(0);
        if (!allow) denied.add(NewsReader.TAB);
        else try { access().allow(j.closed.isEmpty()?true:null,closed,j.remember); }
        catch (Http.Failure e) { fail(R.string.HqAiStorage); return; }
        next();
    }

    void decide(List<Job> card,Set<Long> chosen,boolean remember) {
        if (!answered(card)) return;
        if (card.get(0).preview) {
            Job j=card.get(0);
            for (long id:previewAsk) {
                if (chosen.contains(id)) previews.add(id);
                else { denied.add(id); j.targets.remove(id); }
            }
            previewAsk.clear();
            j.allowed=!j.targets.isEmpty();
            next();
            return;
        }
        String permissions=account.get("permissions");
        for (Job j:card) {
            j.allowed=chosen.contains(j.dialog);
            if (!j.allowed) { denied.add(j.dialog); continue; }
            if (j.dialog==0) chat.global=true;
            else if (!remember) (j.scheduled?chat.scheduledGranted:chat.granted).add(j.dialog);
            else {
                String token=permission(j.dialog,j.scheduled);
                if (!permissions.contains(token)) permissions+=token;
            }
        }
        try { if (remember) account.set("permissions",permissions); }
        catch (Http.Failure e) { fail(R.string.HqAiStorage); return; }
        next();
    }

    private void next() {
        if (!alive(http)) return;
        if (index==batch.size()) {
            prepareCards();
            return;
        }
        Job j=batch.get(index++);
        if (j.action) { next(); return; }
        if (j.news && j.error==null) { news(j); return; }
        if (j.preview && j.error==null && !j.allowed) {
            previewAsk.clear();
            j.targets.removeIf(d->denied.contains(d) || !tools.available(d));
            for (long d:j.targets) if (!mayRead(d) && !previews.contains(d)) previewAsk.add(d);
            if (!previewAsk.isEmpty()) {
                --index;
                waiting=Collections.singletonList(j);
                waitForOwner();
                return;
            }
            j.allowed=!j.targets.isEmpty();
        }
        Http request=http;
        if (j.error!=null || !j.allowed || remaining<64) {
            result(j,j.error!=null?j.error:!j.allowed?"declined":"Limit reached.");
            return;
        }
        if (j.sort) {
            status=getString(R.string.HqAiDialogsLoading);
            update();
            sorting=new SortPass(this,j,currentModel);
            try {
                sorting.prepare(count->{
                    if (!alive(request)) return;
                    j.limit=count;
                    boolean automatic=j.inside && account.fullAccess(owner);
                    if (j.inside && !automatic && count>0) {
                        waiting=Collections.singletonList(j);
                        waitForOwner();
                    } else sort(j,automatic);
                });
            } catch (IllegalArgumentException missing) {
                sorting=null;
                result(j,"Unavailable.");
            }
            return;
        }
        if (j.state) turn().timeline.add(getString(R.string.HqAiAppState));
        else if (j.find) turn().timeline.add(LocaleController.formatString(R.string.HqAiFoundStep,j.query.isEmpty()?getString(R.string.HqAiAnyTime):j.query));
        status=j.preview?getString(R.string.HqAiPreviewing):j.find?getString(R.string.HqAiFinding):
            j.search?LocaleController.formatString(R.string.HqAiSearching,j.query):
            LocaleController.formatPluralString("HqAiReading",j.limit,tools.title(j.dialog));
        update();
        tools.run(j,chat,Math.min(remaining,ReadTools.chatResultLimit(contextLimit)),text -> {
            if (alive(request)) result(j,text);
        });
    }

    /** The question returns here: first about the tab, then about its private channels, then the answer. */
    private void news(Job j) {
        Http request=http;
        if (remaining<64) { result(j,"Limit reached."); return; }
        if (!NewsReader.available(tools.account)) { result(j,NewsReader.status("unavailable")); return; }
        NewsAccess access=access();
        if (!access.tab()) {
            j.closed.clear();
            if (denied.contains(NewsReader.TAB)) result(j,"declined");
            else consent(j);
            return;
        }
        status=getString(R.string.HqAiNewsReading);
        update();
        if (j.feed==null) {
            tools.news.load(j,id->!denied.contains(id) && (access.closed()==null || mayReadPost(id)),()->{ if (alive(request)) news(j); });
            return;
        }
        if (!j.asked) {
            j.asked=true;
            for (long id:j.feed.met) if (tools.available(id)) {
                if (mayReadPost(id)) j.opened++; else j.closed.add(id);
            }
            if (access.closed()==null && !j.closed.isEmpty()) { consent(j); return; }
        }
        tools.news.answer(j,chat,Math.min(remaining,ReadTools.chatResultLimit(contextLimit)),this::mayReadPost,text->{
            if (!alive(request)) return;
            j.allowed=true;
            j.feed=null;
            int count=0;
            for (Conversation.Step step:j.steps) count+=step.count;
            if (count>0) {
                // One line for the whole tab instead of a line for each of its channels.
                turn().timeline.add(LocaleController.formatString(R.string.HqAiNewsStep,NewsReader.name(j.added),j.period(),AssistantSheet.count(count,false)));
                turn().steps.addAll(j.steps);
                j.steps.clear();
            }
            result(j,text);
        });
    }

    private void consent(Job j) {
        --index;
        j.remember=false;
        waiting=Collections.singletonList(j);
        waitForOwner();
    }

    void decideSort(List<Job> card,boolean allow,boolean inside) {
        if (sorting==null || !answered(card)) return;
        Job j=card.get(0);
        if (!allow) {
            sorting=null;
            result(j,"declined");
            return;
        }
        j.inside=inside;
        sort(j,false);
    }

    private void sort(Job j,boolean automatic) {
        Http request=http;
        sorting.start(automatic,window,(count,total)->{
            status=LocaleController.formatString(R.string.HqAiSorting,count,total);
            update();
        },summary->{
            if (!alive(request)) return;
            sorting=null;
            turn().timeline.add(LocaleController.formatPluralString("HqAiSorted",summary.looked,summary.matched));
            if (stopping || summary.limited) {
                StringBuilder found=new StringBuilder();
                for (ChatSort.Row row:summary.matches)
                    if (tools.available(chat.chats.get(row.label))) found.append("{{").append(row.label).append("}}\n");
                remark="";
                turn().answer=draftAnswer.finish(found.toString());
                if (summary.limited) fail(R.string.HqAiLimit);
                return;
            }
            for (ChatSort.Row row:summary.matches) j.peers.add(chat.chats.get(row.label));
            for (ChatSort.Row row:summary.unsure) j.peers.add(chat.chats.get(row.label));
            int budget=Math.min(remaining,ReadTools.chatResultLimit(contextLimit));
            Aside.thread(()->{
                String text=summary.json(budget).toString();
                // Never let history compaction replace the entire result with "Read earlier".
                boolean large=ReadTools.output(j.call,text).toString().length()>budget;
                AndroidUtilities.runOnUIThread(()->{
                    if (!alive(request)) return;
                    if (large) {
                        StringBuilder list=new StringBuilder(turn().timeline.get(turn().timeline.size()-1));
                        if (!summary.complete) list.append('\n').append(getString(R.string.HqAiDigestPartial));
                        for (ChatSort.Row row:summary.matches)
                            if (tools.available(chat.chats.get(row.label))) list.append("\n{{").append(row.label).append("}}");
                        if (!summary.unsure.isEmpty()) list.append("\n\n").append(getString(R.string.HqAiSortUnsure));
                        for (ChatSort.Row row:summary.unsure)
                            if (tools.available(chat.chats.get(row.label))) list.append("\n{{").append(row.label).append("}}");
                        turn().answer=draftAnswer.finish(list.toString());
                        turn().unfinished=false;
                        finishAnswer();
                    } else result(j,text);
                });
            },"Assistant sort results").start();
        });
    }

    String grant(String kind) { return "auto_"+owner+"_"+kind; }
    boolean cards() { return batch!=null && index==batch.size() && batch.stream().anyMatch(j -> j.card!=null); }
    boolean canSkip() { return cards() && batch.stream().noneMatch(j -> j.card!=null && j.card.state==Action.State.RUNNING); }

    private void prepareCards() {
        Http request=http;
        List<Job> group=batch;
        Map<Job,Action> proposed=new LinkedHashMap<>();
        for (Job j:group) if (j.action && j.error==null) {
            try { proposed.put(j,Action.parse(j,chat,owner,sent,tools.host.getConnectionsManager().getCurrentTime())); }
            catch (RuntimeException invalid) { j.error="unavailable"; }
        }
        tools.prepare(new ArrayList<>(proposed.values()),()->{
            if (alive(request) && batch==group) showCards(proposed);
        });
    }

    private void showCards(Map<Job,Action> proposed) {
        List<Action> auto=new ArrayList<>();
        for (Job j:batch) if (j.action) {
            String error="invalid arguments";
            try {
                Action x=Objects.requireNonNull(proposed.get(j));
                error=x.fits(turn().cards)?tools.check(x,false):"too many";
                if (error==null) {
                    turn().cards.add(j.card=x);
                    if (!x.grant().isEmpty() && account.get(grant(x.grant())).equals("yes")) {
                        x.automatic=true;
                        auto.add(x);
                    }
                    continue;
                }
            } catch (RuntimeException invalid) { error="unavailable"; }
            Action failed=new Action();
            failed.reason=error;
            j.output=ReadTools.output(j.call,failed.result());
        }
        if (cards()) {
            asked=android.os.SystemClock.elapsedRealtime();
            elapsed();
        }
        advance();
        for (Action x:auto) {
            x.automatic=false;
            decide(x,true);
        }
        if (auto.stream().anyMatch(Action::waiting) && asking()) {
            update();
            if (!visible()) AssistantNotice.decision(this);
        }
    }

    private void finishAnswer() {
        if (!queue.items.isEmpty()) {
            handing=true;
            try { stop(); start(); }
            finally { handing=false; }
            AssistantWork.changed();
            return;
        }
        happyUntil=android.os.SystemClock.elapsedRealtime()+Mascot.HAPPY_MS;
        stop();
        if (!visible()) AssistantNotice.ready(this);
    }

    private void recordSteps() {
        for (Job j:sent) if (!j.steps.isEmpty()) {
            if (!Http.str(j.output,"output").equals(ReadTools.OLD)) {
                for (Conversation.Step step:j.steps)
                    turn().timeline.add(LocaleController.formatString(R.string.HqAiReadStep,step.title,step.period,AssistantSheet.count(step.count,false)));
                turn().steps.addAll(j.steps);
            }
            j.steps.clear();
        }
    }

    /** With last the turn ends here and a new question follows. */
    private void commitBatch(boolean last) {
        if (last) turn().answer=draftAnswer.finish(remark);
        else if (!draftAnswer.remark(remark) && !remark.trim().isEmpty()) turn().think(remark);
        if (!remark.isEmpty()) input.add(ReadTools.message("assistant",remark));
        input.addAll(http.replay);
        for (Job j:batch) {
            if (j.card!=null) j.output=ReadTools.output(j.call,j.card.result());
            input.add(j.output);
            if (!j.action) sent.add(j);
        }
        batch=null;
    }

    private void advance() {
        if (!queue.items.isEmpty() && canSkip())
            for (Job j:batch) if (j.card!=null) j.card.skip();
        if (cards()) {
            save();
            for (Job j:batch) if (j.card!=null && (j.card.waiting() || j.card.state==Action.State.RUNNING)) {
                status=getString(R.string.HqAiDecision);
                update();
                // A card in work comes back here by itself.
                if (!visible() && asking()) AssistantNotice.decision(this);
                return;
            }
        }
        if (cards()) {
            started+=android.os.SystemClock.elapsedRealtime()-asked;
            turn().seconds=0;
        }
        commitBatch(!queue.items.isEmpty());
        if (!queue.items.isEmpty()) {
            appendPending();
            started=android.os.SystemClock.elapsedRealtime();
            rounds=invalid=0;
            remaining=Integer.MAX_VALUE;
            shortened=false;
        }
        round();
    }

    void decide(Action x,boolean approve) { decide(x,approve,null); }

    void decide(Action x,boolean approve,Runnable onDone) {
        if (!alive(http) || !cards() || !x.waiting() || batch.stream().noneMatch(j -> j.card==x)) return;
        if (!approve) { x.state=Action.State.DECLINED; advance(); return; }
        if (x.removes() && new ChatChanges(tools).refreshPersonal(x)) { update(); return; }
        if (!x.begin()) return;
        if (!grounded(x)) {
            x.finish("changed");
            advance();
            return;
        }
        Http request=http;
        update();
        // First the note, then the action: after a crash the owner must see that it might have been done.
        x.noted=true;
        ++revision;
        write(false,()->true,saved->{
            boolean going=alive(request) && x.state==Action.State.RUNNING;
            x.noted=false;
            if (!going) return;
            if (!saved) {
                x.state=Action.State.FAILED;
                fail(R.string.HqAiStorage);
            } else if (!grounded(x)) {
                x.finish("changed");
                advance();
            } else execute(request,x,onDone);
        });
    }

    /** The card stands on messages the owner let the assistant read, and still does. */
    private boolean grounded(Action x) {
        return x.sources.stream().allMatch(source -> sent.stream().anyMatch(j ->
            ReadTools.data(j) && permitted(j) && j.loaded.getOrDefault(source.peer,Collections.emptyList()).contains(source.message)));
    }

    private void execute(Http request,Action x,Runnable onDone) {
        java.util.function.Consumer<String> finish=reason -> {
            if (!alive(request) || x.state!=Action.State.RUNNING) return;
            x.progress=null;
            x.finish(reason);
            x.finished=tools.host.getConnectionsManager().getCurrentTime();
            advance();
            if (onDone!=null && x.state==Action.State.DONE) onDone.run();
        };
        try {
            if ("arrange_folders".equals(x.kind)) x.progress=()->{ if (alive(request)) { save(); update(); } };
            tools.execute(x,() -> alive(request) && x.state==Action.State.RUNNING,finish);
        } catch (RuntimeException error) { finish.accept("unknown"); }
    }

    private void result(Job j,String text) {
        if (!j.sort && text.length()>Math.min(remaining,ReadTools.chatResultLimit(contextLimit))) text="Limit reached.";
        if (!tools.safe(j)) text="Unavailable.";
        remaining=j.sort?Math.max(1,remaining-text.length()):remaining-text.length();
        j.output=ReadTools.output(j.call,text);
        if (!ReadTools.data(j)) j.steps.clear();
        next();
    }

    private void failed(Http request,Exception e) {
        String why=Http.detail(e);
        android.util.Log.w("HQGram.AI",why);
        AndroidUtilities.runOnUIThread(() -> {
            if (!alive(request)) return;
            int wait=Http.pause(e,repeated);
            if (wait<0) {
                fail(e instanceof Attachment.Failure?R.string.HqAiFileModel:e instanceof Http.Failure f?AiSettings.error(f)
                    :e instanceof java.io.IOException?R.string.HqAiInterrupted:R.string.HqAiError,why);
                return;
            }
            // Nothing of this round was used yet, so it goes again as a whole.
            repeated++;
            draftAnswer.broke(partial);
            partial=thought="";
            status=getString(R.string.HqAiRepeat);
            update();
            AndroidUtilities.runOnUIThread(() -> {
                if (!alive(request)) return;
                rounds--;
                round();
            },wait);
        });
    }

    private void fail(int code) { fail(code,""); }
    private void fail(int code,String why) {
        error=code;
        detail=why;
        stop();
        if (!closed && !visible()) AssistantNotice.stopped(this,code);
    }

    private void elapsed() {
        turn().seconds=Math.max(1,(int)((android.os.SystemClock.elapsedRealtime()-started)/1000));
    }

    void rewind(Conversation.Turn t,boolean retry) {
        int i=chat.turns.indexOf(t);
        if (i<0 || !valid()) return;
        stop();
        forget();
        chat.turns.subList(i,chat.turns.size()).clear();
        error=0;
        if (retry) ask(t.question,t.files);
        else { save(); update(); }
    }

    private boolean stopping;
    void stopByOwner() {
        restoreQueue();
        stopping=true;
        try {
            if (sorting!=null) sorting.partial();
        } finally {
            stopping=false;
            stop();
        }
    }

    void stop() {
        input.removeIf(item -> "reasoning".equals(Http.str(item,"type")));
        if (http!=null && !chat.turns.isEmpty() && turn().unfinished) {
            // What the owner has already read stays, also when the connection breaks or on Stop.
            String text=written();
            if (!text.isEmpty()) turn().answer=text;
            draftAnswer.broke(batch==null?partial:remark);
        }
        if (!thought.isEmpty() && http!=null && (http.provider==null || http.provider.responses())) turn().think(thought);
        thought="";
        if (http!=null) http.cancel();
        http=null;
        if (sorting!=null) { sorting.stop(); sorting=null; }
        tools.cancel();
        if (batch!=null) for (Job j:batch) if (j.card!=null) j.card.restore();
        waiting=batch=null;
        paused=more=false;
        status=partial="";
        if (!closed) save();
        update();
    }
}
