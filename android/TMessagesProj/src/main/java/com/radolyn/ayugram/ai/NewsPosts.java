package com.radolyn.ayugram.ai;

import com.google.gson.JsonObject;
import java.util.*;
import java.util.function.LongPredicate;
import java.util.regex.Pattern;

/** Order, repeats and search of news posts. Nothing here touches Telegram or the interface. */
final class NewsPosts {
    /** An overview takes this many posts, keeps this much of a text and does not end with fewer posts than the least. */
    static final int OVERVIEW=200,TEXT=500,LEAST=30;

    static final class Post {
        final long dialog;
        final int id,date;
        /** Where the text was first published, "" when it is not a forward. */
        final String origin;
        /** The same text always gives the same key, whatever the spaces and letter case. */
        final String key;
        JsonObject row;
        Object message;
        Post(long dialog,int id,int date,String origin,String text) {
            this.dialog=dialog;
            this.id=id;
            this.date=date;
            this.origin=origin;
            key=key(text);
        }
        String self() { return dialog+":"+id; }
        /** A forward of a post also meets that post itself. */
        List<String> keys() { return List.of("p"+(origin.isEmpty()?self():origin),"t"+key); }
    }

    /** One post to show and every channel that has it, the shown one first. */
    static final class Story {
        /** The newest copy keeps the place in the feed. The shown copy may be another one. */
        final Post first;
        Post post;
        final Set<Long> channels=new LinkedHashSet<>();
        final Set<String> keys=new LinkedHashSet<>();
        /** Set when the text is shortened for an overview. The post itself stays whole. */
        JsonObject cut;
        Story(Post post) { first=this.post=post; }
        JsonObject row() { return cut==null?post.row:cut; }
    }

    private static final Pattern SPACES=Pattern.compile("\\s+"),SIGNS=Pattern.compile("[^\\p{L}\\p{N}]+");

    static String key(String text) { return SPACES.matcher(text.trim()).replaceAll(" ").toLowerCase(Locale.ROOT); }

    private static String words(String text) {
        return " "+SIGNS.matcher(text.toLowerCase(Locale.ROOT).replace('ё','е')).replaceAll(" ").trim()+" ";
    }

    /** Every word must start some word of the post. A Russian ending is not a part of the word. */
    static boolean matches(String text,String query) {
        String where=words(text);
        for (String word:words(query).trim().split(" ")) if (!where.contains(" "+stem(word))) return false;
        return true;
    }

    private static String stem(String word) {
        int end=word.length();
        for (int i=0;i<2 && end>3 && "аеиоуыэюяйь".indexOf(word.charAt(end-1))>=0;i++) end--;
        return word.substring(0,end);
    }

    /**
     * Newest first, each story once. Posts of the skipped keys were shown earlier.
     * An open channel is preferred as the shown copy: its post opens for everyone.
     */
    static List<Story> unique(Collection<Post> posts,LongPredicate allowed,LongPredicate open,Set<String> skipped) {
        List<Post> ordered=new ArrayList<>(posts);
        ordered.sort(Comparator.comparingInt((Post p)->p.date).reversed());
        Map<String,Story> known=new HashMap<>();
        List<Story> result=new ArrayList<>();
        for (Post post:ordered) {
            if (!allowed.test(post.dialog)) continue;
            List<String> keys=post.keys();
            if (keys.stream().anyMatch(skipped::contains)) continue;
            Story story=null;
            for (String key:keys) if (story==null) story=known.get(key);
            if (story==null) result.add(story=new Story(post));
            else if (!open.test(story.post.dialog) && open.test(post.dialog)) story.post=post;
            story.channels.add(post.dialog);
            for (String key:keys) {
                known.putIfAbsent(key,story);
                story.keys.add(key);
            }
        }
        for (Story story:result) {
            List<Long> rest=new ArrayList<>(story.channels);
            story.channels.clear();
            story.channels.add(story.post.dialog);
            story.channels.addAll(rest);
        }
        return result;
    }

    /** Expects the newest first. Everything since the border, or the newest posts when the day was quiet. */
    static List<Story> recent(List<Story> stories,int border) {
        int count=0;
        while (count<stories.size() && (count<LEAST || stories.get(count).first.date>=border)) count++;
        return stories.subList(0,count);
    }

    /**
     * Expects the newest first. The newest story of each channel, then the second one of each and so on,
     * so a busy channel does not push out the others. A repeated story stands for all of its channels.
     */
    static List<Story> even(List<Story> stories) {
        Map<Long,List<Story>> channels=new LinkedHashMap<>();
        for (Story story:stories) for (long id:story.channels) channels.computeIfAbsent(id,key->new ArrayList<>()).add(story);
        Set<Story> result=new LinkedHashSet<>();
        for (int round=0;result.size()<stories.size();round++)
            for (List<Story> own:channels.values()) if (round<own.size()) result.add(own.get(round));
        return new ArrayList<>(result);
    }

    /** The part of an overview that fits, the newest first again. Later rounds are left out, not whole channels. */
    static List<Story> overview(List<Story> stories,Map<Long,Integer> titles,int budget) {
        for (Story story:stories) story.cut=cut(story.post.row);
        List<Story> order=even(stories),result=new ArrayList<>(stories);
        result.retainAll(new HashSet<>(order.subList(0,fit(order,titles,OVERVIEW,budget))));
        return result;
    }

    /** Null when the text is short enough. Never cuts inside a pair of surrogates. */
    static JsonObject cut(JsonObject row) {
        String text=Http.str(row,"text");
        if (text.length()<=TEXT) return null;
        JsonObject result=row.deepCopy();
        result.addProperty("text",text.substring(0,TEXT-(Character.isHighSurrogate(text.charAt(TEXT-1))?1:0))+"…");
        result.addProperty("cut",true);
        return result;
    }

    /** How many stories fit into the answer. Lengths of the titles are already in their JSON form. */
    static int fit(List<Story> stories,Map<Long,Integer> titles,int limit,int budget) {
        int size=300,count=0;
        while (count<stories.size() && count<limit) {
            Story story=stories.get(count);
            size+=story.row().toString().length()+60+titles.get(story.post.dialog);
            if (story.channels.size()>1) for (long id:story.channels) size+=30+titles.get(id);
            if (size>budget) break;
            count++;
        }
        return count;
    }

    static final class Place {
        final int date,id;
        final long dialog;
        Place(int date,long dialog,int id) { this.date=date; this.dialog=dialog; this.id=id; }
        private boolean same(Place other) { return other!=null && date==other.date && dialog==other.dialog && id==other.id; }
    }

    /** The way through the Added feed from new to old. It is sorted by date, so a place can be made from a date alone. */
    static final class Walk {
        private final int to;
        private int from;
        /** Null means the very top. */
        Place next;
        boolean ended;
        private Place ordinary;
        private boolean jumped;
        Walk(int from,int to) { this.from=from; this.to=to; }

        /** An overview without a date ends at this border, but a quiet day is continued with older posts. */
        void border(int day,int stories) { if (stories>=LEAST) from=day; }

        void page(int count,int fresh,int newest,int oldest,Place last) {
            if (ordinary!=null && (fresh==0 || newest>to)) {
                // The server did not accept a place made from the date. Go page by page.
                next=ordinary;
                ordinary=null;
                return;
            }
            ordinary=null;
            if (count==0 || last==null || last.same(next) || oldest<from) { ended=true; return; }
            next=last;
            if (to==0 || jumped || oldest<=to) return;
            jumped=true;
            ordinary=last;
            next=new Place(to,last.dialog,last.id);
        }
    }

    /** What was given to the assistant, in the same order. A number of a post continues from it. */
    static final class Trail {
        final boolean added;
        final String query;
        /** Recommendations have no pages, so the posts not shown yet wait here. */
        final List<Post> waiting=new ArrayList<>();
        final List<Story> shown=new ArrayList<>();
        boolean ended;
        Trail(boolean added,String query) { this.added=added; this.query=query; }

        int find(long dialog,int id) {
            for (int i=shown.size()-1;i>=0;i--) if (shown.get(i).post.dialog==dialog && shown.get(i).post.id==id) return i;
            return -1;
        }
        /** Everything up to this post. Later pages are forgotten and may be read again. */
        Set<String> upTo(int index) {
            Set<String> keys=new HashSet<>();
            for (Story story:shown.subList(0,index+1)) keys.addAll(story.keys);
            shown.subList(index+1,shown.size()).clear();
            return keys;
        }
    }
}
