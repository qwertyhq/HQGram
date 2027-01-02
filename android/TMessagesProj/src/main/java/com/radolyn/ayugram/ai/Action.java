package com.radolyn.ayugram.ai;

import com.google.gson.*;
import java.util.*;
import java.time.*;
import org.telegram.tgnet.TLRPC;
import static com.radolyn.ayugram.ai.Http.str;

/** Only the receipt is serialized. Never persist a quote or a Telegram message. */
final class Action {
    enum State { WAITING, RUNNING, DONE, FAILED, DECLINED, SKIPPED, STALE, UNKNOWN }
    State state=State.WAITING;
    String kind,setting="",folder="",text="",reason="",newName="",emoji="";
    transient String previous="",previousStamp="";
    List<Action> folders=new ArrayList<>();
    transient boolean enabled=true;
    transient Runnable progress;
    transient Digest digest;
    transient ChatChanges.Plan changes;
    transient Set<Long> localOnly=new HashSet<>(),arrived=new LinkedHashSet<>();
    Set<Long> excluded=new LinkedHashSet<>();
    transient int overflow;
    int thread;
    String topicTitle="";
    boolean anonymous,several,notify;
    List<String> options=new ArrayList<>();
    transient List<Attachment> files=new ArrayList<>();
    boolean removes() { return Set.of("leave","clear_history","delete_chat","block","unblock").contains(kind); }
    boolean folderAction() { return kind.startsWith("folder_"); }
    boolean messageAction() { return kind.startsWith("msg_") || Set.of("edit_message","save_draft","cancel_scheduled").contains(kind); }
    long dialog,as;
    int date,finished,count,local;
    boolean edited,creating,everyone;
    Set<Long> selected=new LinkedHashSet<>();
    transient Set<Long> peers=new LinkedHashSet<>();
    transient List<Source> sources=new ArrayList<>();
    transient boolean expanded,editing;
    /** The owner has agreed and the note about it is being saved, nothing has been done yet. */
    transient boolean noted;
    /** Allowed in advance, it starts without a question. */
    transient boolean automatic;
    transient java.util.function.Consumer<java.util.function.Consumer<String>> undo;
    /** What the receipt saves. The owner may go on with a card while its copy is being written. */
    Action copy() {
        Action x=new Action();
        x.state=state; x.kind=kind; x.setting=setting; x.folder=folder; x.text=text; x.reason=reason;
        x.newName=newName; x.emoji=emoji; x.thread=thread; x.topicTitle=topicTitle;
        for (Action row:folders) x.folders.add(row.copy());
        x.excluded.addAll(excluded);
        x.options.addAll(options);
        x.selected.addAll(selected);
        x.anonymous=anonymous; x.several=several; x.notify=notify;
        x.dialog=dialog; x.as=as; x.date=date; x.finished=finished; x.count=count; x.local=local;
        x.edited=edited; x.creating=creating; x.everyone=everyone; x.undone=undone;
        return x;
    }
    static boolean unchanged(int mode,int until,int current,int expires) {
        return mode==current && (mode!=3 || until==expires);
    }
    transient int folderId;
    transient String original,draft;
    transient boolean details;
    boolean undone;

    static final class Source {
        final long peer;
        final int id,edit;
        final String text;
        TLRPC.Message message;
        boolean revoke;
        Source(long d,TLRPC.Message m) {
            peer=d; message=m; id=m.id; edit=m.edit_date; text=m.message;
        }
        boolean matches(TLRPC.Message m) {
            return m!=null && m.id==id && m.edit_date==edit && Objects.equals(text,m.message);
        }
    }

    private static String required(JsonObject args,String key,int max) {
        String value=Conversation.text(str(args,key));
        if (value.isEmpty() || value.length()>max) throw new IllegalArgumentException();
        return value;
    }

    static long peer(Conversation c,String key,long owner) {
        if ("me".equals(key)) return owner;
        if (!key.matches("c[1-9][0-9]*") || !c.chats.containsKey(key)) throw new IllegalArgumentException();
        return c.chats.get(key);
    }

    static Action parse(ChatTools.Job job,Conversation c,long owner,List<ChatTools.Job> reads,int now) {
        JsonObject a=job.args;
        Action x=new Action();
        x.kind=str(job.call,"name");
        String change=str(a,"change");
        if (x.kind.equals("change_setting") || x.kind.equals("open_screen")) {
            x.setting=str(a,x.kind.equals("open_screen")?"screen":"setting");
            x.text=str(a,"value");
            return x;
        }
        if (x.kind.equals("manage_digest")) {
            x.digest=Digest.parse(a,label->peer(c,label,owner));
            x.folder=x.digest.name.isEmpty()?x.digest.folder:x.digest.name;
            x.newName=x.digest.change;
            return x;
        }
        if (x.kind.equals("arrange_folders")) {
            FolderBatch.parse(x,a,c,owner);
            return x;
        }
        if (a.has("chats") || a.has("people")) {
            if (x.kind.equals("organize_chats") && a.getAsJsonArray("chats").size()>200) throw new IllegalArgumentException();
            if (a.has("chats")) x.kind=change;
            else x.text=required(a,"title",128);
            for (JsonElement key:a.getAsJsonArray(a.has("chats")?"chats":"people")) x.peers.add(peer(c,key.getAsString(),owner));
            if (!x.removes()) x.selected.addAll(x.peers);
            if (x.kind.endsWith("_folder")) x.folder=required(a,"folder",64);
            if (x.kind.equals("mute")) x.date=ChatTools.date(str(a,"until"),false,false);
        } else if (x.kind.equals("manage_folder")) {
            x.kind="folder_"+change;
            x.folder=required(a,"folder",64);
            if (change.equals("rename")) x.newName=required(a,"new_name",12);
        } else if (x.kind.equals("message_action")) {
            x.kind="msg_"+change;
            x.notify=a.get("notify").getAsBoolean();
            if (change.equals("react")) x.emoji=required(a,"emoji",16);
        } else if (a.has("chat") || a.has("to")) {
            x.dialog=peer(c,str(a,a.has("chat")?"chat":"to"),owner);
            x.thread=c.topics.getOrDefault(x.dialog,0);
        } else if (x.kind.equals("remind")) x.dialog=owner;
        if (a.has("attachments") && !a.getAsJsonArray("attachments").isEmpty()) {
            List<Attachment> files=c.turns.get(c.turns.size()-1).files;
            for (JsonElement index:a.getAsJsonArray("attachments")) {
                Attachment file=files.get(index.getAsInt()-1);
                if (!file.attached() || x.files.contains(file)) throw new IllegalArgumentException();
                x.files.add(file);
            }
        }
        if (x.kind.equals("create_poll")) {
            x.text=required(a,"question",255);
            for (JsonElement option:a.getAsJsonArray("options")) {
                String value=Conversation.text(option.getAsString());
                if (value.isEmpty() || value.length()>100 || x.options.contains(value)) throw new IllegalArgumentException();
                x.options.add(value);
            }
            x.anonymous=a.get("anonymous").getAsBoolean();
            x.several=a.get("several_answers").getAsBoolean();
        }
        if (a.has("text")) {
            x.original=x.text=Conversation.text(str(a,"text"));
            if (x.text.isEmpty() && x.files.isEmpty() || x.text.length()>4096) throw new IllegalArgumentException();
            x.date=ChatTools.date(str(a,"at"),false,false);
            if (x.kind.equals("remind") && x.date<=now)
                x.date=Math.toIntExact(Reminder.tomorrow(Instant.ofEpochSecond(now).atZone(ZoneId.systemDefault())));
        }
        if (x.date>=0x7ffffffe || x.date!=0 && x.date<=now) throw new IllegalArgumentException();
        Set<Integer> refs=new LinkedHashSet<>();
        if (a.has("reply_to") && !a.get("reply_to").isJsonNull()) refs.add(a.get("reply_to").getAsInt());
        if (a.has("message") && !a.get("message").isJsonNull()) refs.add(a.get("message").getAsInt());
        if (a.has("messages")) for (JsonElement n:a.getAsJsonArray("messages")) refs.add(n.getAsInt());
        x.everyone=a.has("for_everyone") && a.get("for_everyone").getAsBoolean();
        for (int n:refs) {
            String key=Objects.requireNonNull(c.messages.get(n)).split(":")[0];
            long d=peer(c,key,owner);
            boolean scheduled=x.kind.equals("cancel_scheduled");
            int id=c.before(key,n,scheduled);
            if (x.dialog==0) x.dialog=d;
            if (!x.kind.equals("forward_messages") && !x.kind.equals("delete_messages") && x.dialog!=d) throw new IllegalArgumentException();
            TLRPC.Message found=null;
            for (ChatTools.Job j:reads) if (j.scheduled==scheduled && ReadTools.data(j))
                for (TLRPC.Message m:j.loaded.getOrDefault(d,Collections.emptyList())) if (m.id==id) found=m;
            x.sources.add(new Source(d,Objects.requireNonNull(found)));
        }
        x.count=refs.size();
        return x;
    }

    static boolean revoke(boolean requested,boolean channel,boolean other,boolean mayRevoke,int age,int limit) {
        return channel || requested && other && mayRevoke && age<=limit;
    }

    boolean fits(List<Action> cards) {
        if (cards.size()>=10) return false;
        Set<Long> recipients=new HashSet<>();
        for (Action x:cards) if (x.sends()) recipients.add(x.dialog);
        return !sends() || recipients.contains(dialog) || recipients.size()<10;
    }
    boolean sends() { return Set.of("send_message","remind","forward_messages","create_poll").contains(kind); }
    String grant() {
        return switch(kind) {
            case "archive","unarchive","mute","unmute" -> kind;
            case "mark_read","mark_unread","pin","unpin" -> kind;
            default -> "";
        };
    }
    boolean waiting() { return state==State.WAITING; }
    synchronized boolean begin() {
        if (!waiting() || editing) return false;
        if ("arrange_folders".equals(kind)) {
            if (folders.stream().noneMatch(f->f.enabled && !f.selected.isEmpty())
                    || folders.stream().anyMatch(f->f.enabled && f.overflow>0)) return false;
        } else if (dialog==0 && !Set.of("manage_digest","change_setting","open_screen").contains(kind) && !folderAction() && (selected.isEmpty() || !peers.containsAll(selected))) return false;
        state=State.RUNNING;
        return true;
    }
    synchronized void finish(String failure) {
        if (state!=State.RUNNING) return;
        reason=failure==null?"":failure;
        state=failure==null?State.DONE:"unknown".equals(failure)?State.UNKNOWN:State.FAILED;
    }

    void skip() { if (waiting()) state=State.SKIPPED; }

    void restore() {
        for (Action row:folders) row.restore();
        if (waiting()) state=State.STALE;
        else if (state==State.RUNNING) state=noted?State.STALE:State.UNKNOWN;
    }
    String result() {
        JsonObject out=new JsonObject();
        out.addProperty("status",switch(state) {
            case DONE -> "done";
            case DECLINED -> "declined";
            case SKIPPED -> "skipped";
            default -> "failed";
        });
        if (!reason.isEmpty()) out.addProperty("reason",reason);
        if (edited) out.addProperty("edited",true);
        if (!folders.isEmpty()) {
            JsonArray rows=new JsonArray();
            for (Action row:folders) {
                JsonObject item=JsonParser.parseString(row.result()).getAsJsonObject();
                item.addProperty("name",Conversation.safe(row.folder));
                rows.add(item);
            }
            out.add("folders",rows);
        }
        return out.toString();
    }
}
