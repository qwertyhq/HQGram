package com.radolyn.ayugram.ai;

import android.os.SystemClock;
import android.text.TextUtils;
import com.google.gson.*;
import com.radolyn.ayugram.ui.NewsTab;
import java.time.*;
import java.util.*;
import java.util.function.*;
import org.telegram.messenger.*;
import org.telegram.tgnet.*;
import org.telegram.tlgen.*;
import org.telegram.ui.NewsSettings;
import static com.radolyn.ayugram.ai.Http.str;
import static org.telegram.messenger.LocaleController.getString;

/**
 * Reads the News tab with the application's own requests and never changes it: no read marks,
 * no saved sources. Advertising is a separate request of the screen and is never sent here.
 */
final class NewsReader {
    /** Stands for the whole tab next to the chats the owner refused. */
    static final long TAB=Long.MIN_VALUE;
    private static final int PAGE=100,BATCHES=8,SCAN=3000,GUESSES=1000,TRAILS=8,DAY=86400;
    final ChatTools tools;
    private final List<NewsPosts.Trail> trails=new ArrayList<>();
    private Feed running;

    NewsReader(ChatTools tools) { this.tools=tools; }

    static boolean available(int account) { return NewsTab.visible(account); }

    static JsonObject state(ChatTools tools) {
        boolean available=available(tools.account);
        int added=0;
        if (available) for (TLGen_Dialog dialog:tools.mc.getAllDialogs())
            if (tools.channel(dialog.id) && tools.available(dialog.id) && !NewsSettings.isExcludedFromAdded(tools.account,dialog.id)) added++;
        JsonObject row=new JsonObject();
        row.addProperty("available",available);
        row.addProperty("added_channels",added);
        return row;
    }

    void cancel() { running=null; }
    void forget() { cancel(); trails.clear(); }

    private static TLGen_FeedPosition position(NewsPosts.Place place) {
        if (place==null) return null;
        TLGen_FeedPosition result=new TLGen_FeedPosition();
        result.date=place.date;
        result.peer=new TLGen_Peer_peerChannel();
        result.peer.channel_id=-place.dialog;
        result.id=place.id;
        return result;
    }

    /** One pass over the tab from new to old. All fields belong to the UI thread. */
    final class Feed {
        final boolean added,overview,clean;
        final String query;
        final int from,to,enough,scan;
        /** An overview of the added channels without a date starts here, 0 for the others. */
        final int day;
        final LongPredicate allowed;
        final List<NewsPosts.Post> posts=new ArrayList<>();
        final Set<String> skipped=new HashSet<>();
        /** Channels whose posts were left out because the owner said no. */
        final Set<Long> refused=new HashSet<>();
        private final Set<String> seen=new HashSet<>(),counted=new HashSet<>();
        private final Consumer<Feed> done;
        final NewsPosts.Walk walk;
        /** Channels of the posts that may get into the answer. */
        final Set<Long> met=new LinkedHashSet<>();
        /** The tab has something to read, even when it does not fit the dates or the words. */
        boolean any;
        boolean ended,failed;
        private boolean repeated;
        private int scanned,batches,stories;

        Feed(boolean added,boolean overview,String query,int from,int to,int limit,boolean clean,LongPredicate allowed,Consumer<Feed> done) {
            this.added=added;
            this.overview=overview;
            this.query=query;
            this.from=from;
            this.to=to;
            // One more post than asked tells whether older ones exist. An overview is chosen from everything it has met.
            enough=!overview?limit+1:added?Integer.MAX_VALUE:NewsPosts.OVERVIEW;
            scan=overview && !added?GUESSES:SCAN;
            day=overview && added && from==0?tools.host.getConnectionsManager().getCurrentTime()-DAY:0;
            this.clean=clean;
            this.allowed=allowed;
            this.done=done;
            walk=new NewsPosts.Walk(from,to);
        }

        private boolean fits(int date) { return date>=from && (to==0 || date<to); }

        private void keep(NewsPosts.Post post) {
            posts.add(post);
            List<String> keys=post.keys();
            if (keys.stream().noneMatch(key->skipped.contains(key) || counted.contains(key))) stories++;
            counted.addAll(keys);
        }

        void start() {
            running=this;
            if (ended || stories>=enough) finish(); else request();
        }

        private void finish() {
            if (running!=this) return;
            running=null;
            done.accept(this);
        }

        private void fail() {
            failed=true;
            finish();
        }

        private void request() {
            if (running!=this) return;
            if (!available(tools.account)) { fail(); return; }
            TLMethod<?> request;
            if (added) {
                TLMethod_feed_getFeed page=new TLMethod_feed_getFeed();
                page.limit=overview?2*PAGE:PAGE;
                page.offset_position=position(walk.next);
                request=page;
            } else {
                TLMethod_feed_getForYou page=new TLMethod_feed_getForYou();
                page.limit=overview?2*PAGE:PAGE;
                page.query=query.isEmpty()?null:query;
                request=page;
            }
            tools.previewRequest(request,data->{
                if (running!=this) return;
                Page page=null;
                if (added && data instanceof TLGen_feed_FeedMessages_feedMessages part) {
                    NewsSettings.apply(tools.account,part.settings);
                    page=new Page(part.messages,part.users,part.chats);
                    if (part.min_position!=null)
                        page.last=new NewsPosts.Place(part.min_position.date,MessageObject.getPeerId(part.min_position.peer),part.min_position.id);
                    else if (!part.messages.isEmpty()) {
                        TLRPC.Message last=part.messages.get(part.messages.size()-1);
                        page.last=new NewsPosts.Place(last.date,MessageObject.getPeerId(last.peer_id),last.id);
                    }
                } else if (!added && data instanceof TLGen_feed_ForYouFeed part) {
                    ArrayList<TLRPC.Message> messages=new ArrayList<>();
                    for (TLGen_FeedItem item:part.items) {
                        if (item instanceof TLGen_FeedItem_feedItemMessage one) messages.add(one.message);
                        else if (item instanceof TLGen_FeedItem_feedItemMessageGroup album) messages.addAll(album.messages);
                    }
                    page=new Page(messages,part.users,part.chats);
                }
                if (page!=null) { repeated=false; filter(page); }
                else if (repeated) fail();
                else { repeated=true; request(); }
            });
        }

        private final class Page {
            final TLGen_messages_Messages_messages data=new TLGen_messages_Messages_messages();
            final Set<Long> restricted=new HashSet<>();
            final Map<Long,ChatHistory> histories=new HashMap<>();
            final List<TLRPC.Message> accepted=new ArrayList<>();
            NewsPosts.Place last;
            int at,fresh,newest,oldest=Integer.MAX_VALUE;
            Page(ArrayList<TLRPC.Message> messages,ArrayList<TLGen_User> users,ArrayList<TLGen_Chat> chats) {
                data.messages=messages;
                data.users=users;
                data.chats=chats;
                for (TLGen_Chat chat:chats) if (chat.noforwards) restricted.add(-chat.id);
                tools.mc.putUsers(users,false);
                tools.mc.putChats(chats,false);
                // Channels the owner does not follow must still open from the answer after a restart.
                tools.host.getMessagesStorage().putUsersAndChats(users,chats,true,true);
            }
        }

        private void filter(Page page) {
            if (running!=this) return;
            long until=SystemClock.elapsedRealtime()+3;
            while (page.at<page.data.messages.size()) {
                if (SystemClock.elapsedRealtime()>=until) {
                    AndroidUtilities.runOnUIThread(()->filter(page),1);
                    return;
                }
                TLRPC.Message m=page.data.messages.get(page.at++);
                if (m==null || m.id<=0 || m.peer_id==null) continue;
                page.newest=Math.max(page.newest,m.date);
                page.oldest=Math.min(page.oldest,m.date);
                long id=MessageObject.getPeerId(m.peer_id);
                if (!seen.add(id+":"+m.id)) continue;
                page.fresh++;
                if (!tools.channel(id) || page.restricted.contains(id) || !tools.available(id)
                    || !ChatHistory.valid(tools.account,id,m,false) || TextUtils.isEmpty(m.message)
                    || m.fwd_from!=null && !TextUtils.isEmpty(m.fwd_from.psa_type)
                    || tools.outside(id) && !tools.openChannel(id)) continue;
                any=true;
                if (!fits(m.date)) continue;
                if (!allowed.test(id)) { refused.add(id); continue; }
                page.histories.computeIfAbsent(id,dialog->new ChatHistory(tools.host,dialog,null,0));
                page.accepted.add(m);
            }
            // Dates, search and JSON of a hundred long posts are too heavy for one frame.
            Utilities.globalQueue.postRunnable(()->{
                List<NewsPosts.Post> made=new ArrayList<>();
                try {
                    for (TLRPC.Message m:page.accepted) {
                        if (added && !query.isEmpty() && !NewsPosts.matches(m.message,query)) continue;
                        long id=MessageObject.getPeerId(m.peer_id);
                        JsonObject row=page.histories.get(id).digestMessage(page.data,m,false);
                        if (row==null) continue;
                        TLGen_MessageFwdHeader from=m.fwd_from;
                        String origin=from==null || from.from_id==null || from.channel_post<=0?"":MessageObject.getPeerId(from.from_id)+":"+from.channel_post;
                        NewsPosts.Post post=new NewsPosts.Post(id,m.id,m.date,origin,m.message);
                        post.message=m;
                        post.row=new JsonObject();
                        post.row.addProperty("time",str(row,"time"));
                        post.row.addProperty("text",clean?Conversation.safe(str(row,"text")):str(row,"text"));
                        made.add(post);
                    }
                } catch (RuntimeException broken) {
                    AndroidUtilities.runOnUIThread(()->{ if (running==this) fail(); });
                    return;
                }
                AndroidUtilities.runOnUIThread(()->collect(page,made));
            });
        }

        private void collect(Page page,List<NewsPosts.Post> made) {
            if (running!=this) return;
            made.forEach(this::keep);
            scanned+=page.data.messages.size();
            batches++;
            if (added) {
                if (day!=0) walk.border(day,stories);
                walk.page(page.data.messages.size(),page.fresh,page.newest,page.oldest,page.last);
                ended=walk.ended;
            } else {
                // The search has one answer, recommendations come until they start to repeat.
                ended=!query.isEmpty() || page.fresh==0;
            }
            if (ended || stories>=enough || scanned>=scan || !added && !overview && batches>=BATCHES) finish();
            else request();
        }
    }

    /** For scheduled digests: everything after a moment, as in an overview. */
    void since(boolean added,int from,LongPredicate allowed,Consumer<Feed> done) {
        new Feed(added,true,"",from,0,NewsPosts.OVERVIEW,true,allowed,done).start();
    }

    /** Loads posts for one call of the assistant. The answer is made later, when the private channels are decided. */
    void load(ChatTools.Job j,LongPredicate allowed,Runnable ready) {
        Feed feed=new Feed(j.added,j.overview,j.query,j.from,j.to,j.limit,false,allowed,value->{
            running=value;
            Utilities.globalQueue.postRunnable(()->{
                for (NewsPosts.Story story:NewsPosts.recent(NewsPosts.unique(value.posts,id->true,id->true,value.skipped),value.day))
                    value.met.addAll(story.channels);
                AndroidUtilities.runOnUIThread(()->{
                    if (running!=value) return;
                    running=null;
                    ready.run();
                });
            });
        });
        j.feed=feed;
        j.trail=null;
        if (j.before!=0) {
            int place=-1;
            for (int i=trails.size()-1;i>=0 && place<0;i--) {
                NewsPosts.Trail trail=trails.get(i);
                if (trail.added!=j.added || !j.added && !trail.query.equals(j.query)) continue;
                place=trail.find(j.beforeChat,j.before);
                j.trail=trail;
            }
            if (place<0) { j.trail=null; ready.run(); return; }
            NewsPosts.Post last=j.trail.shown.get(place).first;
            feed.skipped.addAll(j.trail.upTo(place));
            if (j.added) feed.walk.next=new NewsPosts.Place(last.date,last.dialog,last.id);
            else {
                feed.ended=j.trail.ended;
                for (NewsPosts.Post post:j.trail.waiting) {
                    feed.seen.add(post.self());
                    if (feed.fits(post.date) && allowed.test(post.dialog)) feed.keep(post);
                }
            }
        }
        feed.start();
    }

    static String status(String value) {
        JsonObject result=new JsonObject();
        result.addProperty("status",value);
        result.add("posts",new JsonArray());
        return result.toString();
    }

    /** Numbers and labels are given on the UI thread, everything of the posts' size is done aside. */
    void answer(ChatTools.Job j,Conversation c,int budget,LongPredicate allowed,Consumer<String> done) {
        Feed feed=j.feed;
        if (j.before!=0 && j.trail==null) { done.accept("Unknown post. Read again without before."); return; }
        if (feed.failed && feed.posts.isEmpty()) { done.accept(status("unavailable")); return; }
        if (!feed.any && j.before==0 && (j.added || j.query.isEmpty())) { done.accept(status("empty")); return; }
        Set<Long> all=new HashSet<>(),open=new HashSet<>(),refused=new HashSet<>(feed.refused);
        Map<Long,String> titles=new HashMap<>();
        Map<Long,Integer> lengths=new HashMap<>();
        for (NewsPosts.Post post:feed.posts) if (all.add(post.dialog) && tools.available(post.dialog)) {
            if (!allowed.test(post.dialog)) {
                // A channel with older posts only was not asked about.
                if (feed.met.contains(post.dialog)) refused.add(post.dialog);
                continue;
            }
            String title=tools.title(post.dialog);
            titles.put(post.dialog,title);
            lengths.put(post.dialog,new JsonPrimitive(title).toString().length());
            if (tools.openChannel(post.dialog)) open.add(post.dialog);
        }
        running=feed;
        Utilities.globalQueue.postRunnable(()->{
            List<NewsPosts.Story> stories=NewsPosts.unique(feed.posts,titles::containsKey,open::contains,feed.skipped);
            List<NewsPosts.Story> seen=j.overview?NewsPosts.recent(stories,feed.day):stories;
            List<NewsPosts.Story> shown=j.overview?NewsPosts.overview(seen,lengths,budget)
                :new ArrayList<>(seen.subList(0,NewsPosts.fit(seen,lengths,j.limit,budget)));
            boolean more=shown.size()<seen.size() || !feed.ended;
            Set<Long> met=new HashSet<>();
            for (NewsPosts.Story story:seen) met.addAll(story.channels);
            AndroidUtilities.runOnUIThread(()->{
                if (running!=feed) return;
                String from=j.overview?start(j,feed,seen):"";
                JsonArray rows=new JsonArray();
                Map<Long,Integer> counts=new LinkedHashMap<>();
                for (NewsPosts.Story story:shown) {
                    NewsPosts.Post post=story.post;
                    JsonObject row=new JsonObject();
                    row.addProperty("number",c.number(post.dialog,post.id));
                    row.addProperty("chat",c.label(post.dialog));
                    row.addProperty("title",titles.get(post.dialog));
                    story.row().entrySet().forEach(field->row.add(field.getKey(),field.getValue()));
                    if (story.channels.size()>1) {
                        JsonArray channels=new JsonArray();
                        for (long id:story.channels) {
                            JsonObject channel=new JsonObject();
                            channel.addProperty("chat",c.label(id));
                            channel.addProperty("title",titles.get(id));
                            channels.add(channel);
                        }
                        row.add("channels",channels);
                    }
                    rows.add(row);
                    j.peers.addAll(story.channels);
                    j.loaded.computeIfAbsent(post.dialog,id->new ArrayList<>()).add((TLRPC.Message)post.message);
                    counts.merge(post.dialog,1,Integer::sum);
                }
                counts.forEach((id,number)->{
                    Conversation.Step step=new Conversation.Step(id,titles.get(id),j.period());
                    step.count=number;
                    j.steps.add(step);
                });
                remember(j,feed,shown);
                JsonObject result=new JsonObject();
                result.addProperty("status","ok");
                result.add("posts",rows);
                result.addProperty("channels",j.peers.size());
                if (j.overview) {
                    result.addProperty("overview",true);
                    if (!from.isEmpty()) result.addProperty("from",from);
                    result.addProperty("posts_seen",seen.size());
                    result.addProperty("channels_seen",met.size());
                    result.addProperty("truncated",false);
                    result.addProperty("complete",!more && !feed.failed && refused.isEmpty());
                } else {
                    // Without a post there is nothing to continue from. Only complete tells the truth then.
                    result.addProperty("truncated",more && !shown.isEmpty());
                    result.addProperty("complete",feed.ended && !feed.failed);
                    if (!refused.isEmpty()) result.addProperty("declined_channels",refused.size());
                }
                Utilities.globalQueue.postRunnable(()->{
                    String text=result.toString();
                    AndroidUtilities.runOnUIThread(()->{
                        if (running!=feed) return;
                        running=null;
                        done.accept(text);
                    });
                });
            });
        });
    }

    /** The local time the posts are taken from. It is the oldest post when the border was not reached or was passed. */
    private static String start(ChatTools.Job j,Feed feed,List<NewsPosts.Story> seen) {
        int from=j.from!=0?j.from:feed.day;
        if (!seen.isEmpty()) {
            int oldest=seen.get(seen.size()-1).first.date;
            if (from==0 || oldest<from || j.added && !feed.ended) from=oldest;
        }
        if (from==0) return "";
        String time=Instant.ofEpochSecond(from).atZone(ZoneId.systemDefault()).toLocalDateTime().toString();
        if (j.from==0 && j.added) { j.from=from; j.start=time.substring(0,16); }
        return time;
    }

    private void remember(ChatTools.Job j,Feed feed,List<NewsPosts.Story> shown) {
        NewsPosts.Trail trail=j.trail;
        if (trail==null) {
            trails.add(trail=new NewsPosts.Trail(j.added,j.query));
            if (trails.size()>TRAILS) trails.remove(0);
        }
        trail.shown.addAll(shown);
        trail.ended=feed.ended;
        if (!j.added) {
            Set<String> known=new HashSet<>();
            for (NewsPosts.Post post:trail.waiting) known.add(post.self());
            for (NewsPosts.Post post:feed.posts) if (known.add(post.self())) trail.waiting.add(post);
        }
    }

    static String name(boolean added) { return getString(added?R.string.HqAiNewsAdded:R.string.HqAiNewsForYou); }
}
