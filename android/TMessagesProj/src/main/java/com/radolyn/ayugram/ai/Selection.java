package com.radolyn.ayugram.ai;

import com.google.gson.*;
import java.util.*;
import java.util.regex.Pattern;

/** Only the server's current revision enters this selection. Local IDs never enter the prompt. */
final class Selection {
    private static boolean codes(long dialog) {
        return dialog==777000 || dialog==org.telegram.messenger.UserObject.VERIFY;
    }

    static boolean chat(long dialog, boolean secret, boolean locked, boolean unavailable,
                        boolean restricted, boolean managingDirect) {
        return dialog != 0 && !codes(dialog) && !secret && !locked && !unavailable && !restricted && !managingDirect;
    }

    /** Forum replies without a forum header belong to General; comments use their reply root. */
    static boolean thread(int root,int id,int top,int reply,boolean forum,boolean forumHeader) {
        if (root==0) return true;
        if (forum) return root==(forumHeader?(top!=0?top:reply):1);
        return id==root || root==(top!=0?top:reply);
    }

    static boolean allowed(long dialog, long peer, boolean restricted, boolean deleted,
                           boolean old, boolean temporary, boolean paid, boolean service) {
        return dialog == peer && !codes(dialog) && !restricted && !deleted && !old && !temporary && !paid && !service;
    }

    private static final Pattern USERNAME = Pattern.compile("(?<![\\p{L}\\p{N}_.+%-])@[A-Za-z0-9_]+");
    static String clean(String value) {
        return value == null ? "" : USERNAME.matcher(value).replaceAll("").trim();
    }

    static int form(int n,boolean ru) {
        if (!ru) return n==1?0:2;
        if (n%100>=11 && n%100<=14) return 2;
        return n%10==1?0:n%10>=2 && n%10<=4?1:2;
    }

    static String plain(String value) { return marks(value).replace("**",""); }

    /** Only "**bold**" is left for the caller. */
    static String marks(String value) {
        // "[1, 2]" becomes two links.
        for (String before="";!before.equals(value);) {
            before=value;
            value=value.replaceAll("(\\[\\d+)\\s*[,;]\\s*(?=\\d+(?:\\s*[,;]\\s*\\d+)*\\])","$1][");
        }
        return value.replaceAll("(?m)^#+[ \\t]*([^*\\n]+)$","**$1**").replaceAll("(?m)^#+[ \\t]*","")
            .replaceAll("(?m)^[ \\t]*[-*•][ \\t]+","• ").trim();
    }

    static String[] drafts(String value) {
        value=value.trim();
        String[] parts = value.split("<<<[123]>>>",-1);
        if (parts.length != 4 || !parts[0].isEmpty() || !value.startsWith("<<<1>>>")
                || value.indexOf("<<<2>>>") <= 0 || value.indexOf("<<<3>>>") < value.indexOf("<<<2>>>")) return null;
        String[] result = new String[3];
        for (int i=0;i<3;i++) {
            result[i] = plain(parts[i+1]);
            if (result[i].isEmpty()) return null;
        }
        return result;
    }

    private final TreeMap<Integer,JsonObject> messages = new TreeMap<>();
    private final Set<Integer> mine=new HashSet<>();
    private int size;

    boolean imitate() { return mine.size()>=3; }

    static void link(JsonArray links,String text,int start,int length,String url) {
        if (start<0 || length<=0 || length>text.length()-start || url==null || url.isEmpty()) return;
        JsonObject link=new JsonObject();
        link.addProperty("visible",clean(text.substring(start,start+length)));
        link.addProperty("url",url);
        links.add(link);
    }
    private int budget=Integer.MAX_VALUE, limit=3000;
    private final List<Long> dialogs=new ArrayList<>();
    private final List<Integer> originals=new ArrayList<>();
    private final List<Integer> groups=new ArrayList<>();
    private final ArrayDeque<JsonObject> turns=new ArrayDeque<>();

    void share(int count) {
        if (count<1) throw new IllegalArgumentException();
        budget=ReadTools.inputLimit(0,false,"",0,"")/count;
        limit=100;
    }

    void budget(int chars) {
        if (chars<1) throw new IllegalArgumentException();
        budget=chars;
    }

    /** Requests retain the original global numbers, including fragments of one long message. */
    static List<JsonArray> portions(JsonArray input,int maximum) {
        if (maximum<1) throw new IllegalArgumentException();
        JsonObject data=payload(input);
        JsonArray pending=data.getAsJsonArray("messages");
        List<JsonArray> result=new ArrayList<>();
        JsonObject metadata=data.deepCopy();metadata.remove("messages");
        JsonArray rows=new JsonArray();
        if (packet(metadata,rows).toString().length()>maximum) metadata.remove("previous");
        for (JsonElement value:pending) {
            JsonObject row=value.getAsJsonObject().deepCopy();
            String text=row.get("text").getAsString();
            do {
                rows.add(row);
                JsonArray candidate=packet(metadata,rows);
                if (candidate.toString().length()<=maximum) break;
                rows.remove(rows.size()-1);
                if (rows.size()>0) {
                    result.add(packet(metadata,rows));rows=new JsonArray();
                    metadata.remove("previous");
                    continue;
                }
                int low=0,high=text.length();
                while(low<high) {
                    int middle=low+(high-low+1)/2;
                    row.addProperty("text",text.substring(0,middle));
                    JsonArray single=new JsonArray();single.add(row);
                    if (packet(metadata,single).toString().length()<=maximum) low=middle;
                    else high=middle-1;
                }
                if(low>0 && low<text.length() && Character.isHighSurrogate(text.charAt(low-1)))low--;
                if(low==0) throw new IllegalArgumentException("Request metadata exceeds model context");
                row.addProperty("text",text.substring(0,low));
                JsonArray single=new JsonArray();single.add(row);
                result.add(packet(metadata,single));metadata.remove("previous");
                text=text.substring(low);row=row.deepCopy();row.addProperty("text",text);
            } while(!text.isEmpty());
        }
        if(rows.size()>0 || result.isEmpty())result.add(packet(metadata,rows));
        return result;
    }

    /** A provider rejected this batch. Both halves must still be reviewed. */
    static List<JsonArray> halve(JsonArray input) {
        JsonObject data=payload(input);data.remove("previous");
        JsonArray rows=data.getAsJsonArray("messages");data.remove("messages");
        if(rows.size()>1) {
            JsonArray left=new JsonArray(),right=new JsonArray();
            for(int i=0;i<rows.size();i++)(i<rows.size()/2?left:right).add(rows.get(i).deepCopy());
            return Arrays.asList(packet(data,left),packet(data,right));
        }
        if(rows.size()==1) {
            JsonObject row=rows.get(0).getAsJsonObject();String text=row.get("text").getAsString();
            int half=text.length()/2;
            if(half>0 && Character.isHighSurrogate(text.charAt(half-1)))half--;
            if(half>0 && half<text.length()) {
                List<JsonArray> result=new ArrayList<>();
                for(String part:Arrays.asList(text.substring(0,half),text.substring(half))) {
                    JsonObject copy=row.deepCopy();copy.addProperty("text",part);JsonArray one=new JsonArray();one.add(copy);
                    result.add(packet(data,one));
                }
                return result;
            }
        }
        return Collections.emptyList();
    }

    private static JsonObject payload(JsonArray input) {
        return JsonParser.parseString(input.get(0).getAsJsonObject().get("content").getAsString()).getAsJsonObject();
    }

    private static JsonArray packet(JsonObject metadata,JsonArray rows) {
        JsonObject data=metadata.deepCopy();data.add("messages",rows.deepCopy());
        JsonObject user=new JsonObject();user.addProperty("role","user");user.addProperty("content",data.toString());
        JsonArray out=new JsonArray();out.add(user);return out;
    }

    void merge(long dialog,String name,Selection part) {
        dropped |= part.dropped;
        if (part.messages.isEmpty()) return;
        int group=groups.isEmpty()?1:groups.get(groups.size()-1)+1;
        for (Map.Entry<Integer,JsonObject> entry : part.messages.entrySet()) {
            JsonObject row=entry.getValue().deepCopy();
            row.addProperty("chat_number",group);
            row.addProperty("chat_name",clean(name));
            dialogs.add(dialog);
            originals.add(entry.getKey());
            groups.add(group);
            messages.put(messages.size()+1,row);
        }
    }

    int count() { return messages.size(); }
    int chatCount() { return groups.isEmpty()?0:groups.get(groups.size()-1); }
    int reference(int n,int group) {
        if (n<1 || n>count()) return 0;
        if (groups.isEmpty()) return ids().get(n-1);
        return groups.get(n-1)==group ? originals.get(n-1) : 0;
    }
    long dialog(int n) { return dialogs.get(n-1); }

    void remember(String question,String answer) {
        JsonObject turn=new JsonObject();
        turn.addProperty("question",clean(question));
        turn.addProperty("answer",clean(answer));
        turns.add(turn);
        if (turns.size()>3) turns.removeFirst();
    }

    boolean dropped, whole;

    void add(int id, String author, String time, String text) {
        add(id,author,time,text,false,null,null);
    }

    void add(int id,String author,String time,String text,boolean own,JsonArray links,Boolean contact) {
        text = whole ? Conversation.text(text) : clean(text);
        author = clean(author);
        if (id <= 0 || text.isEmpty() || messages.containsKey(id)) return;
        JsonObject row = new JsonObject();
        row.addProperty("name",author);
        row.addProperty("time",time);
        row.addProperty("text",text);
        if (links!=null && links.size()>0) row.add("links",links);
        if (contact!=null) row.addProperty("sender_in_contacts",contact);
        if (own) mine.add(id);
        messages.put(id,row);
        size += length(row);
        while (messages.size()>limit || size>budget) {
            Map.Entry<Integer,JsonObject> removed=messages.pollFirstEntry();
            mine.remove(removed.getKey());
            size -= length(removed.getValue());
            dropped = true;
        }
    }

    private static int length(JsonObject row) {
        return row.get("name").getAsString().length()+row.get("time").getAsString().length()
            +row.get("text").getAsString().length()+(row.has("links")?row.get("links").toString().length():0);
    }

    JsonObject row(int id) { return messages.get(id); }

    List<Integer> ids() { return new ArrayList<>(messages.keySet()); }

    JsonArray input(String intent, String draft, String refinement) {
        JsonArray rows = new JsonArray();
        for (JsonObject row : messages.values()) {
            JsonObject copy = row.deepCopy();
            copy.addProperty("number",rows.size()+1);
            rows.add(copy);
        }
        JsonObject data = new JsonObject();
        data.add("messages",rows);
        if (!turns.isEmpty()) {
            JsonArray previous=new JsonArray();
            turns.forEach(previous::add);
            data.add("previous",previous);
        }
        if (!intent.trim().isEmpty()) data.addProperty("user_intent",clean(intent));
        if (!draft.isEmpty()) {
            data.addProperty("selected_draft",clean(draft));
            data.addProperty("requested_refinement",refinement);
        }
        JsonObject user = new JsonObject();
        user.addProperty("role","user");
        user.addProperty("content",data.toString());
        JsonArray input = new JsonArray();
        input.add(user);
        return input;
    }
}
