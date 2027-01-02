package com.radolyn.ayugram.ai;

import com.google.gson.*;
import java.util.*;

/** Persistent transcript. Tool outputs and pending permissions live only in ChatSession. */
final class Conversation {
    String digest;
    private String id;
    /** For notifications. It is saved together with the conversation. */
    String id() {
        if (id==null) id=UUID.randomUUID().toString();
        return id;
    }
    static final class Turn {
        boolean issue;
        transient Map<Long,Integer> contextChats;
        transient boolean submitted;
        int date=(int)(System.currentTimeMillis()/1000),seconds;
        List<String> timeline=new ArrayList<>();
        /** Places of the thoughts in the timeline, the rest are own steps. Null in a conversation saved earlier. */
        Set<Integer> thoughts;
        String question, answer="";
        boolean unfinished=true;
        List<Attachment> files=new ArrayList<>();
        List<Action> cards=new ArrayList<>();
        List<Step> steps=new ArrayList<>();
        Turn() {}
        Turn(String text) { question=text; thoughts=new HashSet<>(); }

        private Turn copy() {
            Turn t=new Turn();
            t.issue=issue;
            t.date=date;
            t.seconds=seconds;
            t.timeline=new ArrayList<>(timeline);
            t.thoughts=thoughts==null?null:new HashSet<>(thoughts);
            t.question=question;
            t.answer=answer;
            t.unfinished=unfinished;
            t.files=new ArrayList<>(files);
            t.cards=new ArrayList<>();
            for (Action x:cards) t.cards.add(x.state==Action.State.WAITING || x.state==Action.State.RUNNING?x.copy():x);
            t.steps=new ArrayList<>(steps);
            return t;
        }

        void think(String text) {
            if (thoughts!=null) thoughts.add(timeline.size());
            timeline.add(text);
        }

        /** The timeline for the owner. Only the thoughts lose their technical paragraphs. */
        List<String> shown() {
            List<String> result=new ArrayList<>();
            for (int i=0;i<timeline.size();i++) {
                String line=timeline.get(i);
                if (thoughts==null || thoughts.contains(i)) line=AssistantMarkup.readable(line);
                if (!line.isEmpty()) result.add(line);
            }
            return result;
        }
    }
    static final class Step {
        long dialog;
        String title,period;
        int count;
        Step(long id,String title,String period) {
            dialog=id;
            this.title=title;
            this.period=period;
        }
    }
    final List<Turn> turns=new ArrayList<>();
    final Map<String,Long> chats;
    final Set<Integer> scheduled=new HashSet<>();
    final Map<Integer,String> messages;
    final Set<Long> attached=new LinkedHashSet<>(), granted=new HashSet<>();
    final Set<Long> scheduledGranted=new HashSet<>();
    final Map<Long,Integer> topics=new HashMap<>();
    boolean global,news;
    /** Private channels of the News tab in this conversation. Null means the owner was not asked yet. */
    Boolean newsClosed;

    /** The rows a growing list has now. */
    private static final class Head<K,V> extends AbstractMap<K,V> {
        private final Map<K,V> all;
        private final int size;
        Head(Map<K,V> all) { this.all=all; size=all.size(); }
        @Override public Set<Entry<K,V>> entrySet() {
            return new AbstractSet<>() {
                @Override public int size() { return size; }
                @Override public Iterator<Entry<K,V>> iterator() {
                    Iterator<Entry<K,V>> rows=all.entrySet().iterator();
                    return new Iterator<>() {
                        int left=size;
                        @Override public boolean hasNext() { return left>0; }
                        @Override public Entry<K,V> next() { Entry<K,V> row=rows.next(); left--; return row; }
                    };
                }
            };
        }
    }

    Conversation() { this(new LinkedHashMap<>(),new LinkedHashMap<>()); }
    private Conversation(Map<String,Long> chats,Map<Integer,String> messages) {
        this.chats=chats;
        this.messages=messages;
    }

    /**
     * To be written aside while the conversation goes on. The lists of chats and messages have thousands of rows
     * and only grow: without all they are shared, and a row added in the meantime fails the writing or is left out.
     */
    Conversation copy(boolean all) {
        Conversation c=new Conversation(all?new LinkedHashMap<>(chats):new Head<>(chats),all?new LinkedHashMap<>(messages):new Head<>(messages));
        c.digest=digest;
        c.id=id;
        for (Turn t:turns) c.turns.add(t.copy());
        c.scheduled.addAll(scheduled);
        c.attached.addAll(attached);
        c.granted.addAll(granted);
        c.scheduledGranted.addAll(scheduledGranted);
        c.topics.putAll(topics);
        c.global=global;
        c.news=news;
        c.newsClosed=newsClosed;
        return c;
    }

    private transient Map<Long,String> chatLabels;
    private transient int indexedChats;

    String label(long id) {
        if (chatLabels==null || indexedChats!=chats.size()) {
            chatLabels=new HashMap<>();
            for (Map.Entry<String,Long> e:chats.entrySet()) chatLabels.putIfAbsent(e.getValue(),e.getKey());
            indexedChats=chats.size();
        }
        String existing=chatLabels.get(id);
        if (existing!=null) return existing;
        String key="c"+(chats.size()+1);
        chats.put(key,id);
        chatLabels.put(id,key);
        indexedChats=chats.size();
        return key;
    }

    private transient Map<String,Integer> messageNumbers;

    int number(long id,int message) { return number(id,message,false); }
    int number(long id,int message,boolean planned) {
        String pair=label(id)+":"+message;
        if (messageNumbers==null || messageNumbers.size()!=messages.size()) {
            messageNumbers=new HashMap<>();
            for (Map.Entry<Integer,String> e:messages.entrySet())
                messageNumbers.put((scheduled.contains(e.getKey())?"s":"")+e.getValue(),e.getKey());
        }
        String key=planned?"s"+pair:pair;
        Integer existing=messageNumbers.get(key);
        if (existing!=null) return existing;
        int n=messages.size()+1;
        messages.put(n,pair);
        messageNumbers.put(key,n);
        if (planned) scheduled.add(n);
        return n;
    }

    boolean linkable(int n) { return messages.containsKey(n) && !scheduled.contains(n); }

    int before(String chat,int n) { return before(chat,n,false); }
    int before(String chat,int n,boolean planned) {
        if (scheduled.contains(n)!=planned) throw new IllegalArgumentException();
        String pair=messages.get(n);
        if (!chats.containsKey(chat) || pair==null || !pair.startsWith(chat+":")) throw new IllegalArgumentException();
        return Integer.parseInt(pair.substring(chat.length()+1));
    }

    boolean allows(long dialog,boolean search) {
        return dialog!=0 && (attached.contains(dialog) || granted.contains(dialog)) || search && global;
    }

    void resetPermissions() {
        global=news=false;
        newsClosed=null;
        granted.clear();
        scheduledGranted.clear();
        attached.clear();
        topics.clear();
    }

    private static final java.util.regex.Pattern CONTROLS=java.util.regex.Pattern.compile("[\\p{Cf}\\p{Cc}&&[^\\n]]");
    private static final java.util.regex.Pattern PHONE=java.util.regex.Pattern.compile("(?<!\\d)\\+?\\d(?:[ ()-]*\\d){6,}(?!\\d)");

    /** Message text stays as written, only invisible and direction marks go away. */
    static String text(String value) { return CONTROLS.matcher(value).replaceAll("").trim(); }

    static String safe(String value) {
        return PHONE.matcher(text(Selection.clean(value))).replaceAll("…").trim();
    }

    static List<Conversation> load(String json) {
        List<Conversation> result=new ArrayList<>();
        try {
            if (!json.isEmpty()) Collections.addAll(result,new Gson().fromJson(json,Conversation[].class));
        } catch (RuntimeException bad) { result.clear(); }
        for (Conversation c:result) for (Turn t:c.turns) for (Action card:t.cards) card.restore();
        if (result.isEmpty()) result.add(new Conversation());
        return result;
    }

    static void select(List<Conversation> list,Conversation current) {
        list.remove(current);
        list.add(0,current);
        while (list.size()>20) list.remove(list.size()-1);
    }
}
