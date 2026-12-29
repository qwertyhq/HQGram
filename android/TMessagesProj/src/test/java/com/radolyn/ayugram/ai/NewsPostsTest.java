package com.radolyn.ayugram.ai;

import com.google.gson.*;
import com.radolyn.ayugram.ai.NewsPosts.*;
import java.util.*;
import java.util.stream.Collectors;
import org.junit.Test;
import static org.junit.Assert.*;

public class NewsPostsTest {
    private static Post post(long dialog,int id,int date,String origin,String text) {
        Post post=new Post(dialog,id,date,origin,text);
        post.row=new JsonObject();
        return post;
    }
    private static List<String> order(List<Story> stories) {
        return stories.stream().map(s->s.post.self()).collect(Collectors.toList());
    }
    private static List<Story> all(List<Post> posts) { return NewsPosts.unique(posts,d->true,d->true,Set.of()); }

    @Test public void newestFirstAndEqualDatesKeepTheOrderOfTheFeed() {
        List<Post> posts=List.of(post(-3,1,100,"","one"),post(-1,2,300,"","two"),post(-2,3,300,"","three"),post(-1,1,200,"","four"));
        assertEquals(List.of("-1:2","-2:3","-1:1","-3:1"),order(all(posts)));
    }

    @Test public void oneForwardOrOneTextOnceWithEveryChannel() {
        List<Story> stories=all(List.of(
            post(-1,10,500,"-9:77","Курс рубля вырос"),
            post(-2,11,400,"-9:77","Курс рубля вырос. Комментарий редакции"),
            post(-9,77,300,"","Курс рубля вырос"),
            post(-3,12,200,"","  курс  рубля\nвырос "),
            post(-3,13,100,"","Другая новость")));
        assertEquals(List.of("-1:10","-3:13"),order(stories));
        assertEquals(List.of(-1L,-2L,-9L,-3L),new ArrayList<>(stories.get(0).channels));
        assertEquals(List.of(-3L),new ArrayList<>(stories.get(1).channels));
    }

    @Test public void openChannelIsShownInsteadOfAClosedOne() {
        List<Post> posts=List.of(post(-1,10,500,"","same"),post(-2,20,400,"","same"));
        Story story=NewsPosts.unique(posts,d->true,d->d==-2,Set.of()).get(0);
        assertEquals("-2:20",story.post.self());
        // The place in the feed is still the place of the newest copy.
        assertEquals("-1:10",story.first.self());
        assertEquals(List.of(-2L,-1L),new ArrayList<>(story.channels));
    }

    @Test public void refusedChannelLeavesNoTrace() {
        List<Post> posts=List.of(post(-1,10,500,"","same"),post(-2,20,400,"","same"),post(-1,9,300,"","secret"));
        List<Story> stories=NewsPosts.unique(posts,d->d!=-1,d->true,Set.of());
        assertEquals(List.of("-2:20"),order(stories));
        assertEquals(List.of(-2L),new ArrayList<>(stories.get(0).channels));
    }

    @Test public void nextPageDoesNotRepeatAndEarlierNumberCanBeContinuedAgain() {
        List<Post> posts=List.of(post(-1,5,500,"","a"),post(-2,4,400,"","b"),post(-3,3,300,"","a"),post(-1,2,200,"","c"),post(-1,1,100,"","d"));
        Trail trail=new Trail(false,"");
        List<Story> first=all(posts).subList(0,2);
        trail.shown.addAll(first);
        assertEquals(-1,trail.find(-1,99));
        assertEquals(1,trail.find(-2,4));
        List<Story> second=NewsPosts.unique(posts,d->true,d->true,trail.upTo(trail.find(-2,4)));
        // "a" from the third channel was a part of the first page.
        assertEquals(List.of("-1:2","-1:1"),order(second));
        trail.shown.addAll(second);
        assertEquals(List.of("-2:4","-1:2","-1:1"),order(NewsPosts.unique(posts,d->true,d->true,trail.upTo(trail.find(-1,5)))));
        assertEquals(1,trail.shown.size());
    }

    @Test public void feedIsWalkedToItsEndOrToTheFirstDate() {
        Walk walk=new Walk(100,0);
        assertNull(walk.next);
        walk.page(50,50,900,500,new Place(500,-1,7));
        assertFalse(walk.ended);
        assertEquals(500,walk.next.date);
        walk.page(50,50,499,99,new Place(99,-1,3));
        assertTrue(walk.ended);
        Walk stuck=new Walk(0,0);
        stuck.page(50,50,900,500,new Place(500,-1,7));
        stuck.page(50,0,900,500,new Place(500,-1,7));
        assertTrue(stuck.ended);
        Walk empty=new Walk(0,0);
        empty.page(0,0,0,Integer.MAX_VALUE,null);
        assertTrue(empty.ended);
    }

    @Test public void oldDatesAreReachedInOneStepOrPageByPage() {
        Walk walk=new Walk(100,300);
        walk.page(50,50,900,800,new Place(800,-1,7));
        assertEquals(300,walk.next.date);
        walk.page(50,50,299,200,new Place(200,-2,4));
        assertEquals(200,walk.next.date);
        assertFalse(walk.ended);
        // A server that starts again from the top is walked in the usual way, without a second attempt.
        Walk refused=new Walk(100,300);
        refused.page(50,50,900,800,new Place(800,-1,7));
        refused.page(50,0,900,800,new Place(800,-1,7));
        assertEquals(800,refused.next.date);
        assertFalse(refused.ended);
        refused.page(50,50,799,600,new Place(600,-1,5));
        assertEquals(600,refused.next.date);
        // Nothing after the jump is not the end of the feed yet.
        Walk nothing=new Walk(0,300);
        nothing.page(50,50,900,800,new Place(800,-1,7));
        nothing.page(0,0,0,Integer.MAX_VALUE,null);
        assertFalse(nothing.ended);
        assertEquals(800,nothing.next.date);
    }

    @Test public void answerKeepsToTheLimitAndToTheSize() {
        List<Post> posts=new ArrayList<>();
        for (int i=0;i<20;i++) {
            Post post=post(-1-i%3,i+1,1000-i,"","text "+i);
            post.row.addProperty("text","a".repeat(500));
            posts.add(post);
        }
        Map<Long,Integer> titles=Map.of(-1L,20,-2L,20,-3L,20);
        assertEquals(5,NewsPosts.fit(all(posts),titles,5,100000));
        assertEquals(20,NewsPosts.fit(all(posts),titles,200,100000));
        int some=NewsPosts.fit(all(posts),titles,200,4000);
        assertTrue(some>0 && some<8);
        assertEquals(0,NewsPosts.fit(all(posts),titles,200,300));
    }

    /** A tab with one busy channel (-1) and many quiet ones (-2, -3 and so on). */
    private static List<Post> busy(int posts,int quiet) {
        List<Post> feed=new ArrayList<>();
        for (int i=0;i<posts;i++) feed.add(post(-1,i+1,100000-i,"","busy "+i));
        for (int i=0;i<quiet;i++) feed.add(post(-2-i,1,50000-i,"","quiet "+i));
        for (Post post:feed) post.row.addProperty("text","a".repeat(400));
        return feed;
    }
    private static Map<Long,Integer> titles(List<Post> posts) {
        Map<Long,Integer> result=new HashMap<>();
        for (Post post:posts) result.put(post.dialog,20);
        return result;
    }
    private static Set<Long> channels(List<Story> stories) {
        Set<Long> result=new HashSet<>();
        for (Story story:stories) result.addAll(story.channels);
        return result;
    }

    @Test public void busyChannelDoesNotPushOutTheQuietOnes() {
        List<Post> feed=busy(180,40);
        List<Story> shown=NewsPosts.overview(all(feed),titles(feed),1000000);
        assertEquals(200,shown.size());
        assertEquals(41,channels(shown).size());
        assertEquals(160,shown.stream().filter(s->s.post.dialog==-1).count());
        // The newest posts of the busy channel stay, and the answer goes from new to old again.
        assertEquals("-1:1",shown.get(0).post.self());
        for (int i=1;i<shown.size();i++) assertTrue(shown.get(i-1).post.date>=shown.get(i).post.date);
    }

    @Test public void sizeLimitDropsLaterRoundsAndNotChannels() {
        List<Post> feed=busy(180,40);
        List<Story> shown=NewsPosts.overview(all(feed),titles(feed),25000);
        assertTrue(shown.size()>41 && shown.size()<60);
        assertEquals(41,channels(shown).size());
        assertEquals(shown.size()-40,shown.stream().filter(s->s.post.dialog==-1).count());
        assertTrue(NewsPosts.overview(all(feed),titles(feed),300).isEmpty());
    }

    @Test public void roundsGoFromTheNewestPostOfEachChannel() {
        List<Story> stories=all(List.of(post(-1,3,900,"","a"),post(-1,2,800,"","b"),post(-2,9,700,"","c"),post(-1,1,600,"","d"),
            post(-3,5,500,"","e"),post(-2,8,400,"","f")));
        assertEquals(List.of("-1:3","-2:9","-3:5","-1:2","-2:8","-1:1"),order(NewsPosts.even(stories)));
        assertTrue(NewsPosts.even(List.of()).isEmpty());
    }

    @Test public void repeatedPostIsOneAndStandsForItsChannels() {
        List<Post> feed=busy(180,40);
        // The only post of one more channel repeats an old post of the busy one.
        feed.add(post(-500,1,40000,"","busy 179"));
        Map<Long,Integer> titles=titles(feed);
        for (Post post:feed) if (!post.row.has("text")) post.row.addProperty("text","b");
        List<Story> stories=all(feed);
        assertEquals(220,stories.size());
        List<Story> shown=NewsPosts.overview(stories,titles,1000000);
        assertEquals(200,shown.size());
        assertEquals(42,channels(shown).size());
        assertEquals(1,shown.stream().filter(s->s.channels.contains(-500L)).count());
    }

    @Test public void quietDayIsFilledWithTheNewestPosts() {
        List<Story> busy=all(busy(180,40));
        assertEquals(180,NewsPosts.recent(busy,99821).size());
        assertEquals(50,NewsPosts.recent(busy,99951).size());
        List<Story> quiet=NewsPosts.recent(busy,99996);
        assertEquals(NewsPosts.LEAST,quiet.size());
        assertEquals("-1:30",quiet.get(29).post.self());
        assertEquals(6,NewsPosts.recent(all(busy(5,1)),99999).size());
        assertEquals(220,NewsPosts.recent(busy,0).size());
    }

    /** Reads a feed with a post every minute in pages of 200, as the tab does. Returns how many posts were met. */
    private static int walk(Walk walk,int day,int count) {
        int met=0;
        while (!walk.ended && met<3000) {
            int size=Math.min(200,count-met),newest=1000000-60*met;
            met+=size;
            if (day!=0) walk.border(day,met);
            walk.page(size,size,newest,newest-60*(size-1),size==0?null:new Place(newest-60*(size-1),-1,count-met+1));
        }
        return met;
    }

    @Test public void readingStopsAtTheBorder() {
        assertEquals(600,walk(new Walk(1000000-60*500,0),0,10000));
        assertEquals(600,walk(new Walk(0,0),1000000-60*500,10000));
        assertEquals(3000,walk(new Walk(0,0),1000000-60*5000,10000));
        assertEquals(450,walk(new Walk(0,0),1000000-60*5000,450));
        // Older posts are met, but there are too few of them yet.
        Walk quiet=new Walk(0,0);
        quiet.border(900,NewsPosts.LEAST-1);
        quiet.page(200,200,950,800,new Place(800,-1,7));
        assertFalse(quiet.ended);
        quiet.border(900,NewsPosts.LEAST);
        quiet.page(200,200,799,700,new Place(700,-1,3));
        assertTrue(quiet.ended);
    }

    @Test public void longTextIsCutOnlyInTheOverview() {
        Post post=post(-1,1,100,"","long");
        post.row.addProperty("time","2026-03-01T10:00:00");
        post.row.addProperty("text","я".repeat(499)+"😀"+"конец");
        JsonObject cut=NewsPosts.cut(post.row);
        assertEquals("я".repeat(499)+"…",Http.str(cut,"text"));
        assertTrue(cut.get("cut").getAsBoolean());
        assertEquals("2026-03-01T10:00:00",Http.str(cut,"time"));
        Story story=NewsPosts.overview(all(List.of(post)),Map.of(-1L,5),10000).get(0);
        assertTrue(story.row().has("cut"));
        // The next page of the same feed gives the whole text.
        assertFalse(post.row.has("cut"));
        assertTrue(all(List.of(post)).get(0).row()==post.row);
        post.row.addProperty("text","я".repeat(500));
        assertNull(NewsPosts.cut(post.row));
        post.row.addProperty("text","я".repeat(501));
        assertEquals(501,Http.str(NewsPosts.cut(post.row),"text").length());
    }

    @Test public void readingNeverMarksReadSavesSourcesOrAsksForAdvertising() throws Exception {
        String source=new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("src/main/java/com/radolyn/ayugram/ai/NewsReader.java")),java.nio.charset.StandardCharsets.UTF_8);
        for (String request:List.of("readFeed","getSponsored","saveSources","setForYouSettings","page.settings=","refresh=true")) assertFalse(request,source.contains(request));
    }

    @Test public void searchByWordsAndEndings() {
        String text="ЦБ сохранил ключевую ставку на уровне 14%. Ещё о рынке нефти: OpenAI тут ни при чём";
        for (String query:List.of("ставка","ключевая ставка","нефть","еще","openai","14","Рынки")) assertTrue(query,NewsPosts.matches(text,query));
        for (String query:List.of("ставка доллар","авка","выборы","нефтехимия")) assertFalse(query,NewsPosts.matches(text,query));
    }

    private static ChatTools.Job job(Conversation c,String change) {
        JsonObject args=JsonParser.parseString("{feed:'added',from:null,to:null,query:null,before:null,limit:50}").getAsJsonObject();
        JsonObject changed=JsonParser.parseString(change).getAsJsonObject();
        for (String key:changed.keySet()) args.add(key,changed.get(key));
        JsonObject call=new JsonObject();
        call.addProperty("name","read_news");
        call.addProperty("namespace","telegram");
        call.addProperty("arguments",args.toString());
        return new ChatTools.Job(call,c);
    }

    @Test public void argumentsOfTheTool() {
        Conversation c=new Conversation();
        int number=c.number(-1007,55);
        ChatTools.Job plain=job(c,"{}");
        assertNull(plain.error);
        assertTrue(plain.news && plain.added && !plain.allowed && !plain.action && !plain.find);
        // An overview has its own limit. A search and the next page keep the asked one.
        assertTrue(plain.overview);
        assertEquals(200,plain.limit);
        assertTrue(job(c,"{from:'2026-03-01',to:'2026-03-02',feed:'for_you'}").overview);
        assertFalse(job(c,"{query:'рынок'}").overview);
        assertEquals(50,job(c,"{query:'рынок'}").limit);
        assertFalse(job(c,"{before:"+number+"}").overview);
        assertEquals(50,job(c,"{before:"+number+"}").limit);
        ChatTools.Job more=job(c,"{feed:'for_you',before:"+number+",from:'2026-03-01',to:'2026-03-01',query:'рынок'}");
        assertNull(more.error);
        assertFalse(more.added);
        assertEquals(-1007L,more.beforeChat);
        assertEquals(55,more.before);
        assertEquals(86400,more.to-more.from);
        assertEquals("рынок",more.query);
        for (String bad:List.of("{feed:'all'}","{limit:201}","{limit:0}","{before:9}","{from:'2026-03-02',to:'2026-03-01'}","{from:'yesterday'}","{query:'\\u202e'}"))
            assertNotNull(bad,job(c,bad).error);
    }

    @Test public void honestStatusIsReadAsData() {
        ChatTools.Job news=job(new Conversation(),"{}");
        news.output=ReadTools.output(news.call,NewsReader.status("empty"));
        assertTrue(ReadTools.data(news));
        assertEquals("empty",Http.str(JsonParser.parseString(NewsReader.status("empty")).getAsJsonObject(),"status"));
    }
}
