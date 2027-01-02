package com.radolyn.ayugram.ai;

import android.app.*;
import android.content.*;
import androidx.core.app.NotificationCompat;
import com.google.gson.*;
import com.radolyn.ayugram.notifications.AyuNotificationIcons;
import org.telegram.messenger.*;
import org.telegram.messenger.simbinding.SimBindController;
import org.telegram.ui.LaunchActivity;
import org.telegram.ui.ActionBar.BaseFragment;
import java.time.*;
import java.util.*;
import java.util.function.Consumer;
import static org.telegram.messenger.LocaleController.getString;
import static org.telegram.messenger.LocaleController.formatString;
import static com.radolyn.ayugram.ai.AiSettings.account;

/** UI thread owns scheduling decisions. Every claim is durably written before any network I/O. */
public final class DigestManager {
    private static final String KEY="digests",ACTION="com.radolyn.ayugram.ai.DIGEST.";
    private static final Gson gson=new Gson();
    private static final Map<String,DigestReader> live=new HashMap<>();
    private static final List<Runnable> jobs=new ArrayList<>();
    private static final Map<String,String> progress=new HashMap<>();
    private static final Map<String,Runnable> deadlines=new HashMap<>();
    private static String pendingOpen;
    private static int pendingSlot;

    static String progress(Conversation c) { return progress.get(c.digest); }

    private static void update(Digest d,String message) {
        update(d,message,0);
    }

    private static void update(Digest d,String message,int problem) {
        if (message==null) progress.remove(d.conversationId);
        else progress.put(d.conversationId,message);
        ChatSession view=ChatSession.peek(d.slot);
        if (view==null || !view.valid() || view.running() || !d.conversationId.equals(view.chat.digest)) return;
        if (message==null) {
            if (!d.issues.isEmpty()) sync(view,d);
            view.digestFinished(view.chat,problem);
        } else view.update();
    }

    // One-shot unread runs belong to their conversation, never to the alarm or saved folder list.
    private static final Map<String,DigestReader> unread=new HashMap<>();

    static void missed(BaseFragment host,List<Long> selected) {
        if (selected.isEmpty() || !Assistant.enabled()) return;
        ChatSession session=ChatSession.get(host.getCurrentAccount());
        if (session.running() || session.history.stream().anyMatch(c->unread.containsKey(c.digest))) {
            android.widget.Toast.makeText(host.getContext(),getString(R.string.HqAiDigestBusy),android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        Digest d=Digest.once(getString(R.string.HqAiMissed),account.identity());
        d.slot=host.getCurrentAccount();
        d.owner=session.owner;
        d.conversationId=d.id="missed-"+d.id;
        Conversation c=new Conversation();
        c.digest=d.id;
        Conversation.Turn turn=new Conversation.Turn(d.folder);
        turn.issue=true;
        turn.unfinished=false;
        c.turns.add(turn);
        DigestReader reader=new DigestReader(new ChatTools(d.slot),d,d.links,
            ()->unread.containsKey(d.id) && session.valid() && session.history.contains(c),selected);
        unread.put(d.id,reader);
        progress.put(d.id,getString(R.string.HqAiDialogsLoading));
        session.select(c);
        if (!(host instanceof AssistantChat)) AssistantChat.open(host,0);
        reader.beforeSend=()->d.disclosed=true;
        reader.progress=(read,total)->{
            if (unread.get(d.id)==reader) update(d,formatString(R.string.HqAiDigestProgress,read,total));
        };
        reader.analyzing=(part,total)->{
            if (unread.get(d.id)==reader) update(d,formatString(R.string.HqAiDigestAnalyzing,part,total));
        };
        java.util.function.BiConsumer<String,Integer> done=(text,number)->{
            if (!unread.remove(d.id,reader)) return;
            progress.remove(d.id);
            if (!session.valid() || !session.history.contains(c)) { AssistantWork.changed(); return; }
            turn.answer=text==null?getString(number>0?number:R.string.HqAiDigestFailed):remap(text,d.links,c);
            if (text!=null && reader.partialError!=0) turn.answer+="\n\n"+getString(reader.partialError);
            session.save();
            session.digestFinished(c,text==null?number:reader.partialError);
            boolean visible=session.chat==c && !ApplicationLoader.mainInterfacePaused && session.listener!=null;
            if (!visible && number!=R.string.HqAiStopped && reader.partialError!=R.string.HqAiStopped)
                notifyReady(d,text!=null,number,reader);
            // Only now: a question that waited for this digest may already be at work.
            AssistantWork.changed();
        };
        try { reader.start(done); }
        catch (RuntimeException error) { done.accept(null,R.string.HqAiError); }
    }

    /** Reading that goes on by the owner's own tap or by schedule. */
    static boolean working() { return !unread.isEmpty() || !live.isEmpty() || next; }
    /** The next one or another try starts in a moment. */
    private static boolean next;
    static Set<Integer> workingSlots() {
        Set<Integer> slots=new HashSet<>();
        for (DigestReader reader:unread.values()) slots.add(reader.tools.account);
        for (DigestReader reader:live.values()) slots.add(reader.tools.account);
        return slots;
    }
    static void stopAll() {
        for (DigestReader reader:new ArrayList<>(unread.values())) reader.stopWithPartial();
        for (DigestReader reader:new ArrayList<>(live.values())) reader.stopWithPartial();
    }

    static void discard(Conversation c) {
        DigestReader reader=unread.remove(c.digest);
        if (reader!=null) {
            progress.remove(c.digest);
            reader.cancel();
            AssistantWork.changed();
        }
    }

    static void stop(Conversation conversation) {
        DigestReader current=unread.get(conversation.digest);
        if (current!=null) { current.stopWithPartial(); return; }
        for (Digest d:all()) if (d.conversationId.equals(conversation.digest)) {
            DigestReader reader=live.get(d.id);
            if (reader!=null) { reader.stopWithPartial(); return; }
            clearDeadline(d.id);
            d.running=false;
            d.manual="";
            try { replace(d); } catch (IllegalStateException unavailable) { restore(); }
            update(d,null,R.string.HqAiStopped);
            break;
        }
    }

    private static void clearDeadline(String key) {
        Runnable timeout=deadlines.remove(key);
        if (timeout!=null) AndroidUtilities.cancelRunOnUIThread(timeout);
    }

    private static void replace(Digest d) {
        List<Digest> items=all();
        for (int i=0;i<items.size();i++) if (items.get(i).id.equals(d.id) && items.get(i).revision==d.revision) {
            items.set(i,d);
            try { save(items); return; } catch (Http.Failure failure) { throw new IllegalStateException(); }
        }
        throw new IllegalStateException();
    }
    private static long now() { return System.currentTimeMillis()/1000; }
    private static boolean owns(Digest d) {
        return d.slot>=0 && d.slot<UserConfig.MAX_ACCOUNT_COUNT && d.owner!=0 && UserConfig.getInstance(d.slot).getClientUserId()==d.owner;
    }

    private static List<Digest> all() {
        String data=account.get(KEY);
        if (data.isEmpty()) return new ArrayList<>();
        return new ArrayList<>(Arrays.asList(gson.fromJson(data,Digest[].class)));
    }
    private static void save(List<Digest> items) throws Http.Failure {
        account.set(KEY,items.isEmpty()?null:gson.toJson(items));
    }
    static List<Digest> list(int slot) {
        List<Digest> result=all();
        result.removeIf(d->d.slot!=slot || !owns(d));
        for (Digest d:result) if (d.folders()) {
            MessagesController mc=MessagesController.getInstance(slot);
            if (!d.sameFolder(mc.folderGeneration(d.folderId)) || mc.dialogFiltersLoaded && mc.dialogFiltersById.get(d.folderId)==null) {
                d.folderId=-1;
                d.enabled=false;
                continue;
            }
            var filter=mc.dialogFiltersById.get(d.folderId);
            if (filter!=null && filter.name!=null) d.folder=filter.name;
        }
        return result;
    }
    /** The name the owner sees and uses. Without their own one it is the place the digest looks at. */
    static String title(Digest d) {
        if (d.name!=null && !d.name.isEmpty()) return d.name;
        return d.news()?getString(R.string.HqAiDigestNews):d.chosen()?getString(R.string.HqAiDigestChats):d.folder;
    }
    private static List<String> titles(int slot,Digest except) {
        List<String> result=new ArrayList<>();
        for (Digest d:list(slot)) if (!d.id.equals(except.id)) result.add(title(d));
        return result;
    }

    static JsonArray state(ChatTools tools,Conversation conversation) {
        JsonArray rows=new JsonArray();
        for (Digest d:list(tools.account)) {
            if (!account.identity().equals(d.provider)) continue;
            JsonObject row=new JsonObject();
            row.addProperty("name",Conversation.safe(title(d)));
            row.addProperty("source",d.news()?"news":d.chosen()?"chats":"folder");
            if (d.folders()) row.addProperty("folder",Conversation.safe(d.folder));
            if (d.chosen()) {
                JsonArray chats=new JsonArray();
                for (long id:d.allowed) if (tools.available(id)) {
                    JsonObject chat=new JsonObject();
                    chat.addProperty("chat",conversation.label(id));
                    chat.addProperty("title",tools.title(id));
                    chats.add(chat);
                }
                row.add("chats",chats);
            }
            row.addProperty("focus",d.focus==null?"":d.focus);
            row.addProperty("enabled",d.enabled && d.scheduled);
            row.addProperty("time",d.time);
            row.add("days",gson.toJsonTree(d.days));
            rows.add(row);
        }
        return rows;
    }
    static String recipient() {
        Provider provider=account.provider();
        return provider==null?"OpenAI":provider.recipient();
    }
    /** Null means the source itself is gone. A closed or deleted chat is only left out. */
    private static Set<Long> members(Digest d) {
        ChatTools tools=new ChatTools(d.slot);
        if (d.news()) return NewsReader.available(d.slot)?new LinkedHashSet<>():null;
        if (d.chosen()) {
            Set<Long> result=new LinkedHashSet<>(d.allowed);
            result.removeIf(id->!tools.available(id));
            return result.isEmpty()?null:result;
        }
        if (!d.sameFolder(tools.mc.folderGeneration(d.folderId))) return null;
        MessagesController.DialogFilter filter=tools.mc.dialogFiltersById.get(d.folderId);
        if (filter==null || filter.locked || filter.id<=1 || !d.folder.equals(filter.name)) return null;
        Set<Long> result=new LinkedHashSet<>();
        for (var dialog:tools.mc.getAllDialogs())
            if (tools.available(dialog.id) && filter.includesDialog(tools.host.getAccountInstance(),dialog.id,dialog))
                result.add(dialog.id);
        return result;
    }
    static int memberCount(Digest d) {
        Set<Long> values=members(d);
        return values==null?0:values.size();
    }
    static Digest prepare(int slot,String folder) {
        if (!Assistant.enabled()) return null;
        MessagesController.DialogFilter f;
        try { f=FolderBatch.find(new ChatTools(slot),folder); }
        catch (RuntimeException bad) { return null; }
        if (f==null || f.locked || f.id<=1) return null;
        for (Digest d:list(slot)) if (d.folders() && d.folderId==f.id) { d.folder=f.name; return d; }
        Digest d=blank(slot,"folder");
        d.folderId=f.id; d.folder=f.name;
        d.folderGeneration=MessagesController.getInstance(slot).folderGeneration(f.id);
        d.name=vacant(slot,d);
        return d;
    }
    private static Digest blank(int slot,String source) {
        Digest d=new Digest();
        d.slot=slot; d.owner=UserConfig.getInstance(slot).getClientUserId();
        d.source=source;
        d.provider=account.identity();
        return d;
    }
    /** A new digest made by hand: of the chosen chats, or of the News tab when there are none. */
    static Digest fresh(int slot,Collection<Long> chats) {
        Digest d=blank(slot,chats.isEmpty()?"news":"chats");
        d.allowed.addAll(chats);
        d.name=vacant(slot,d);
        return d;
    }
    /** An empty name while the usual title is not taken by another digest. */
    private static String vacant(int slot,Digest d) {
        Digest unnamed=blank(slot,d.source);
        unnamed.folder=d.folder;
        String usual=title(unnamed),free=Digest.free(usual,titles(slot,d));
        return free.equals(usual)?"":free;
    }
    static boolean taken(Digest d) { return Digest.contains(titles(d.slot,d),title(d)); }
    static String validate(Action x,int slot,boolean repeat) {
        if (repeat) return valid(x.digest) && (!Set.of("create","edit").contains(x.digest.change) || !taken(x.digest))?null:"changed";
        Digest requested=x.digest,d;
        if (!Assistant.enabled()) return "unavailable";
        boolean create="create".equals(requested.change),edit="edit".equals(requested.change);
        List<Digest> saved=list(slot);
        try { d=create?null:Digest.find(saved,requested,DigestManager::title); }
        catch (IllegalArgumentException several) { return "several digests fit, name one as in app_state"; }
        ChatTools tools=new ChatTools(slot);
        if ((create || edit) && !requested.allowed.stream().allMatch(id->tools.available(id) && tools.mc.getDialog(id)!=null)) return "unavailable chat";
        if (d==null) {
            // Only a folder can be summarized at once without a saved digest. For the rest the assistant reads and answers.
            if (!create && !("run_now".equals(requested.change) && "folder".equals(requested.source))) return "unavailable";
            d=requested.folders()?prepare(slot,requested.folder):blank(slot,requested.source);
            if (d==null) return "unavailable";
        }
        String id=d.id;
        boolean existing=saved.stream().anyMatch(old->old.id.equals(id));
        if (create) {
            if (existing && d.scheduled) return "already scheduled";
            if (!existing && saved.size()>=Digest.MAX_COUNT) return "digest limit";
        }
        if (d.running) return "busy";
        d.change=requested.change;
        // In an edit the current name only points at the digest, any other one is a new name.
        String name=edit && ChatChangePolicy.matches(title(d),requested.name)?"":requested.name;
        Set<Long> chats=new LinkedHashSet<>(requested.allowed);
        // The assistant does not see closed chats of this digest, so it could not name them.
        if (edit && d.chosen()) for (long chat:d.allowed) if (chats.size()<Digest.MAX_CHATS && tools.locked(chat)) chats.add(chat);
        if (edit && !requested.source.isEmpty()) {
            d.source=requested.source;
            if (d.folders()) {
                Digest place=prepare(slot,requested.folder);
                if (place==null) return "unavailable";
                if (saved.stream().anyMatch(old->!old.id.equals(id) && old.folders() && old.folderId==place.folderId)) return "already scheduled";
                d.folderId=place.folderId; d.folder=place.folder; d.folderGeneration=place.folderGeneration;
            }
        }
        if ((create || edit) && requested.chosen()) d.allowed=chats;
        if (create || edit) {
            if (!requested.time.isEmpty()) d.time=requested.time;
            if (requested.focus!=null) d.focus=requested.focus;
            d.days=requested.days;
            if (create) d.scheduled=true;
            if (!name.isEmpty()) {
                d.name="";
                if (!ChatChangePolicy.matches(title(d),name)) d.name=name;
            } else if (create) d.name=vacant(slot,d);
            if (taken(d)) return "another digest has this name";
        }
        if (!existing && "run_now".equals(d.change)) d.scheduled=false;
        if (!Set.of("pause","delete").contains(d.change) && members(d)==null) return "unavailable";
        x.digest=d;
        x.folder=title(d);
        return null;
    }
    private static boolean valid(Digest d) {
        return d!=null && owns(d) && Assistant.enabled() && ("delete".equals(d.change) || "pause".equals(d.change) || members(d)!=null);
    }

    static void apply(Digest d,Consumer<String> done) {
        if (!valid(d)) { done.accept("changed"); return; }
        List<Digest> items=all();
        Digest old=items.stream().filter(v->v.id.equals(d.id)).findFirst().orElse(null);
        if (old!=null && (old.running || old.owner!=d.owner || old.revision!=d.revision)
                || old==null && (!Set.of("create","run_now").contains(d.change) || d.revision!=0)
                || d.folders() && d.folderId>1 && items.stream().anyMatch(v->!v.id.equals(d.id) && v.owner==d.owner
                    && v.folders() && v.folderId==d.folderId && v.folderGeneration==d.folderGeneration)) {
            done.accept("changed"); return;
        }
        items.remove(old);
        boolean manual="run_now".equals(d.change);
        if (!"delete".equals(d.change)) {
            if (items.stream().filter(v->v.owner==d.owner).count()>=Digest.MAX_COUNT) { done.accept("digest limit"); return; }
            if ("pause".equals(d.change)) d.enabled=false;
            else {
                if (old!=null && !account.identity().equals(old.provider)) {
                    d.lastSuccess=0;
                    d.issues.clear(); d.links=new Conversation(); d.conversationId=UUID.randomUUID().toString();
                }
                if (!manual || old==null || !old.provider.equals(account.identity()))
                    // A chosen chat under a password stays in the choice: it returns when the password is removed.
                    d.activate(now(),ZoneId.systemDefault(),account.identity(),d.chosen()?d.allowed:members(d));
                d.confirmSchedule(old);
            }
            d.revision++;
            items.add(d);
        }
        try { save(items); }
        catch (Http.Failure failed) { done.accept("save"); return; }
        if (manual) {
            progress.put(d.conversationId,getString(R.string.HqAiDialogsLoading));
            if (live.isEmpty()) runNext();
        } else if (items.isEmpty()) DigestAlarm.cancel(); else restore();
        done.accept(null);
    }

    public static void restore() {
        if (pendingOpen!=null) deliver();
        if (account.get(KEY).isEmpty()) { if (!live.isEmpty()) stopped(); return; }
        if (!account.enabled()) { DigestAlarm.cancel(); return; }
        List<Digest> items=all();
        String identity=account.identity();
        boolean dirty=false,due=false;
        long next=Long.MAX_VALUE,now=now();
        ZoneId zone=ZoneId.systemDefault();
        for (Digest d:items) {
            if (!owns(d) || !identity.equals(d.provider)) {
                if (d.enabled || !d.manual.isEmpty()) { d.enabled=false; d.manual=""; dirty=true; }
                continue;
            }
            if (d.running && !live.containsKey(d.id)) {
                d.compact();
                if (!d.retry(now)) {
                    d.complete(now,false);
                    notifyReady(d,false,R.string.HqAiDigestFailed,null);
                }
                dirty=true;
            }
            if (!d.manual.isEmpty() && d.retried && d.retryUntil<now) {
                d.manual="";
                dirty=true;
                notifyReady(d,false,R.string.HqAiDigestFailed,null);
            }
            if (d.due(now,zone,identity)>0 || !d.manual.isEmpty()) due=true;
            long time=d.next(now,zone,identity);
            if (time>0) next=Math.min(next,time);
        }
        if (dirty) try { save(items); } catch (Http.Failure failed) { return; }
        if (next!=Long.MAX_VALUE) DigestAlarm.schedule(next);
        else if (!due && live.isEmpty() && jobs.isEmpty()) DigestAlarm.cancel();
        if (due && live.isEmpty()) DigestAlarm.enqueue();
    }

    static void stopped() {
        for (DigestReader reader:live.values()) reader.cancel();
        for (String id:new ArrayList<>(deadlines.keySet())) clearDeadline(id);
        progress.keySet().retainAll(unread.keySet());
        live.clear();
        jobs.clear();
        AssistantWork.changed();
        restore();
    }

    static void wake(Runnable done) {
        jobs.add(done);
        if (live.isEmpty()) runNext();
    }

    private static void runNext() {
        next=false;
        if (account.enabled()) {
            List<Digest> items=all();
            long now=now();
            items.sort(Comparator.comparing(d->d.manual.isEmpty()));
            for (Digest d:items) {
                if (!owns(d) || !d.provider.equals(account.identity()) || d.running) continue;
                boolean manual=!d.manual.isEmpty();
                boolean paused=!d.enabled;
                if (manual && d.retried && now>d.retryUntil) continue;
                if (manual) { d.enabled=true; d.failures=Math.min(2,d.failures); }
                if (!(manual?d.claimManual(now,d.provider,d.manual):d.claim(now,ZoneId.systemDefault(),d.provider))) continue;
                if (!manual) { d.retried=false; d.retryUntil=d.lastSlot+Digest.GRACE; }
                d.disclosed=false;
                d.manual="";
                if (paused) d.enabled=false;
                d.revision++;
                try { save(items); }
                catch (Http.Failure failed) { break; }
                ChatTools tools=new ChatTools(d.slot);
                DigestReader reader=new DigestReader(tools,d,d.links,
                    ()->live.containsKey(d.id) && owns(d) && account.enabled() && account.identity().equals(d.provider));
                live.put(d.id,reader);
                reader.beforeSend=()->{
                    if (live.get(d.id)!=reader || !owns(d) || !account.identity().equals(d.provider)) throw new IllegalStateException();
                    d.disclosed=true;
                    replace(d);
                };
                reader.progress=(read,total)->{
                    if (live.get(d.id)==reader) update(d,d.news()?getString(R.string.HqAiNewsReading):formatString(R.string.HqAiDigestProgress,read,total));
                };
                reader.analyzing=(part,total)->{
                    if (live.get(d.id)==reader) update(d,formatString(R.string.HqAiDigestAnalyzing,part,total));
                };
                Runnable timeout=()->{
                    if (live.get(d.id)!=reader) return;
                    reader.cancel();
                    finish(d,reader,null,R.string.HqAiDigestFailed);
                };
                deadlines.put(d.id,timeout);
                AndroidUtilities.runOnUIThread(timeout,480000);
                try { reader.start((text,number)->finish(d,reader,text,number)); }
                catch (RuntimeException error) { finish(d,reader,null,R.string.HqAiError); }
                return;
            }
        }
        List<Runnable> ready=new ArrayList<>(jobs);
        jobs.clear();
        for (Runnable done:ready) done.run();
        AssistantWork.changed();
        AndroidUtilities.runOnUIThread(DigestManager::restore,1000);
    }

    private static void finish(Digest d,DigestReader reader,String text,int number) {
        if (!live.remove(d.id,reader)) return;
        clearDeadline(d.id);
        next=true;
        List<Digest> items=all();
        Digest saved=items.stream().filter(v->v.id.equals(d.id)).findFirst().orElse(null);
        if (saved!=null && saved.running && saved.revision==d.revision && owns(d) && account.enabled() && account.identity().equals(d.provider)) {
            if (d.folders() && !d.sameFolder(reader.tools.mc.folderGeneration(d.folderId))) {
                text=null;
                number=R.string.HqAiDigestMissing;
            }
            if (text==null && number!=R.string.HqAiStopped && number!=R.string.HqAiDigestMissing && d.retry(now())) {
                d.links=saved.links;
                items.set(items.indexOf(saved),d);
                try { save(items); } catch (Http.Failure ignored) {}
                AndroidUtilities.runOnUIThread(DigestManager::runNext,1500);
                return;
            }
            d.complete(d.started,text!=null);
            if (!reader.complete()) d.lastSuccess=saved.lastSuccess;
            if (number==R.string.HqAiDigestMissing && text==null) { d.enabled=false; d.folderId=-1; }
            var filter=d.folders()?MessagesController.getInstance(d.slot).dialogFiltersById.get(d.folderId):null;
            if (filter!=null) d.folder=filter.name;
            if (text!=null) {
                Conversation.Turn turn=new Conversation.Turn(formatString(R.string.HqAiDigestTitle,title(d)));
                turn.answer=reader.partialError==0?text:text+"\n\n"+getString(reader.partialError);
                turn.unfinished=false;
                d.addIssue(turn);
            }
            d.compact();
            items.set(items.indexOf(saved),d);
            try {
                save(items);
                update(d,null,text==null?number:reader.partialError);
                if (reader.partialError!=R.string.HqAiStopped) notifyReady(d,text!=null,number,reader);
            }
            catch (Http.Failure ignored) {}
        }
        progress.remove(d.conversationId);
        AndroidUtilities.runOnUIThread(DigestManager::runNext);
    }

    private static void notifyReady(Digest d,boolean success,int number,DigestReader reader) {
        if (!owns(d) || SimBindController.isFrozen(d.slot)) return;
        try {
            Context c=ApplicationLoader.applicationContext;
            boolean locked=AssistantNotice.locked() || reader!=null && !reader.previewsAllowed();
            String title=locked?getString(success?R.string.HqAiDigestReady:R.string.HqAiDigestFailed):
                success?d.news()?formatString(R.string.HqAiDigestNewsNotice,title(d)):formatString(R.string.HqAiDigestNotice,title(d),number):
                    d.failures>=3 && number!=R.string.HqAiDigestMissing?getString(R.string.HqAiDigestErrorsPaused):getString(number>0?number:R.string.HqAiDigestFailed);
            int id=d.id.hashCode();
            Intent open=new Intent(c,LaunchActivity.class).setAction(ACTION+d.id).putExtra("currentAccount",d.slot)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
            NotificationsController.checkOtherNotificationsChannel();
            Notification n=new NotificationCompat.Builder(c,NotificationsController.OTHER_NOTIFICATIONS_CHANNEL)
                .setContentTitle(title).setSmallIcon(AyuNotificationIcons.smallIcon()).setAutoCancel(true)
                .setVisibility(NotificationCompat.VISIBILITY_SECRET)
                .setContentIntent(PendingIntent.getActivity(c,id,open,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT)).build();
            n.extras.putInt(AssistantNotice.SLOT,d.slot);
            n.extras.putBoolean(AssistantNotice.SUCCESS,success);
            ((NotificationManager)c.getSystemService(Context.NOTIFICATION_SERVICE)).notify(AssistantNotice.DIGEST,id,n);
        } catch (RuntimeException denied) { /* Issues remain available from the assistant menu. */ }
    }

    static void freeze(int slot) {
        if (pendingSlot==slot) pendingOpen=null;
    }

    public static boolean notification(String action) {
        if (action==null || !action.startsWith(ACTION)) return false;
        pendingSlot=UserConfig.selectedAccount;
        if (SimBindController.isFrozen(pendingSlot)) { pendingOpen=null; return true; }
        pendingOpen=action.substring(ACTION.length());
        AndroidUtilities.runOnUIThread(DigestManager::deliver,350);
        return true;
    }

    public static void deliver() {
        BaseFragment host=LaunchActivity.getLastFragment();
        if (pendingOpen!=null && SimBindController.isFrozen(pendingSlot)) { pendingOpen=null; return; }
        if (pendingOpen==null || host==null || SharedConfig.appLocked || SharedConfig.isWaitingForPasscodeEnter || !Assistant.enabled()) return;
        String id=pendingOpen;
        pendingOpen=null;
        if (host.getCurrentAccount()!=pendingSlot) return;
        if (id.startsWith("missed-")) {
            ChatSession s=ChatSession.get(host.getCurrentAccount());
            if (!s.running()) for (Conversation c:s.history) if (id.equals(c.digest)) {
                s.select(c);
                if (!(host instanceof AssistantChat)) AssistantChat.open(host,0);
                break;
            }
            return;
        }
        for (Digest d:list(host.getCurrentAccount())) if (d.id.equals(id)) {
            if (d.issues.isEmpty() || d.folders() && d.folderId<0 || !d.provider.equals(account.identity())) DigestPicker.show(host);
            else open(host,d);
            break;
        }
    }

    static String remap(String text,Conversation source,Conversation target) {
        java.util.regex.Matcher m=java.util.regex.Pattern.compile("\\{\\{(c[0-9]+)\\}\\}|\\[([1-9][0-9]{0,8})\\]").matcher(text);
        StringBuffer out=new StringBuffer();
        while (m.find()) {
            String replacement=m.group();
            if (m.group(1)!=null) {
                Long dialog=source.chats.get(m.group(1));
                if (dialog!=null) replacement="{{"+target.label(dialog)+"}}";
            } else {
                int n=Integer.parseInt(m.group(2));
                String ref=source.messages.get(n);
                if (ref!=null) {
                    String key=ref.split(":")[0];
                    replacement="["+target.number(source.chats.get(key),source.before(key,n))+"]";
                }
            }
            m.appendReplacement(out,java.util.regex.Matcher.quoteReplacement(replacement));
        }
        m.appendTail(out);
        return out.toString();
    }

    static void open(BaseFragment host,Digest d) {
        if (!owns(d) || d.slot!=host.getCurrentAccount() || !d.provider.equals(account.identity())) return;
        ChatSession s=ChatSession.get(d.slot);
        if (s.running()) {
            android.widget.Toast.makeText(ApplicationLoader.applicationContext,getString(R.string.HqAiDigestBusy),android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        sync(s,d);
        if (!(host instanceof AssistantChat)) AssistantChat.open(host,0);
    }

    private static void sync(ChatSession s,Digest d) {
        Conversation c=s.history.stream().filter(v->d.conversationId.equals(v.digest)).findFirst().orElseGet(Conversation::new);
        c.digest=d.conversationId;

        c.turns.removeIf(t->t.issue && d.issues.stream().noneMatch(issue->issue.date==t.date));
        for (Conversation.Turn issue:d.issues) {
            if (c.turns.stream().anyMatch(t->t.issue && t.date==issue.date)) continue;
            Conversation.Turn turn=new Conversation.Turn(issue.question);
            turn.issue=true;
            turn.date=issue.date;
            turn.unfinished=false;
            turn.answer=remap(issue.answer,d.links,c);
            c.turns.add(turn);
        }
        if (s.chat==c) { s.save(); s.update(); } else s.select(c);
    }
}
