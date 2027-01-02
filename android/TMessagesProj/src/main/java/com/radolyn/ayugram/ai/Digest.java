package com.radolyn.ayugram.ai;

import com.google.gson.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.*;
import java.util.function.*;

/** An encrypted-store record. All times are Unix seconds and all clocks are supplied by the caller. */
final class Digest {
    static final long GRACE=6*60*60;
    static final int MAX_COUNT=10,MAX_ISSUES=30,MAX_CHATS=50,MAX_NAME=60;
    private static final List<String> WEEK=List.of("mon","tue","wed","thu","fri","sat","sun");
    private static final DateTimeFormatter CLOCK=DateTimeFormatter.ofPattern("HH:mm",Locale.ROOT).withResolverStyle(ResolverStyle.STRICT);
    String id=UUID.randomUUID().toString();
    String folder="",provider="",time="20:00",focus="",change="create";
    /** folder, chats or news. A record without this field was saved when only folders existed. */
    String source="folder";
    /** Given by the owner. An empty one is shown as the folder, the chosen chats or the News tab. */
    String name="";
    String conversationId=id;
    long owner,lastSuccess,folderGeneration;
    int slot=-1,folderId,failures,revision;
    Conversation links=new Conversation();
    String manual="";
    boolean retried,disclosed;
    long retryUntil;

    boolean retry(long now) {
        long end=retryUntil==0?started+GRACE:retryUntil;
        if (disclosed || retried || now>end) return false;
        retried=true;
        retryUntil=end;
        running=false;
        manual=UUID.randomUUID().toString();
        return true;
    }

    void compact() {
        Conversation refs=new Conversation();
        for (Conversation.Turn t:issues) t.answer=DigestManager.remap(t.answer,links,refs);
        links=refs;
    }
    boolean enabled=true,future=true,scheduled=true,running;
    Set<String> days=new LinkedHashSet<>(WEEK);
    /** Chats at the moment of consent. For chosen chats this is the choice itself. */
    Set<Long> allowed=new LinkedHashSet<>();
    List<Conversation.Turn> issues=new ArrayList<>();
    // These are receipts, not an instruction to retry. Keep them after a crash or a failed request.
    long activated,started,lastStarted,lastSlot;
    String lastDay="",manualToken="";
    Set<String> manualReceipts=new LinkedHashSet<>();

    boolean folders() { return !chosen() && !news(); }
    boolean chosen() { return "chats".equals(source); }
    boolean news() { return "news".equals(source); }

    /**
     * What the assistant asked for. In an edit an empty source or time and a null focus mean
     * that the owner said nothing about them. Labels are resolved by the conversation.
     */
    static Digest parse(JsonObject args,ToLongFunction<String> chat) {
        try {
            if (!args.keySet().equals(Set.of("change","source","name","folder","chats","time","days","focus"))) throw new IllegalArgumentException();
            Digest d=new Digest();
            d.change=value(args,"change",false);
            if (!Set.of("create","edit","pause","resume","run_now","delete").contains(d.change)) throw new IllegalArgumentException();
            boolean create=d.change.equals("create"),edit=d.change.equals("edit");
            d.source=value(args,"source",true);
            if (!Set.of("","folder","chats","news").contains(d.source)) throw new IllegalArgumentException();
            d.name=clean(Conversation.text(value(args,"name",true)),MAX_NAME,true);
            d.folder=clean(Conversation.text(value(args,"folder",true)),64,true);
            JsonElement chats=args.get("chats");
            if (!chats.isJsonNull()) for (JsonElement label:chats.getAsJsonArray()) d.allowed.add(chat.applyAsLong(label.getAsString()));
            if (d.allowed.size()>MAX_CHATS) throw new IllegalArgumentException();
            if (d.source.isEmpty()) d.source=!d.folder.isEmpty()?"folder":!d.allowed.isEmpty()?"chats":"";
            if (!d.folders()) d.folder="";
            if (!d.chosen()) d.allowed.clear();
            if (create && d.source.isEmpty() || (create || edit) && ("folder".equals(d.source) && d.folder.isEmpty() || d.chosen() && d.allowed.isEmpty()))
                throw new IllegalArgumentException();
            if (d.source.isEmpty() && d.name.isEmpty()) throw new IllegalArgumentException();
            String clock=value(args,"time",true);
            if (!clock.isEmpty()) d.time=clock(clock);
            else if (create) throw new IllegalArgumentException();
            else if (edit) d.time="";
            JsonElement days=args.get("days");
            if (!days.isJsonNull()) {
                if (!days.isJsonArray()) throw new IllegalArgumentException();
                d.days.clear();
                for (JsonElement element:days.getAsJsonArray()) {
                    if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) throw new IllegalArgumentException();
                    String day=element.getAsString();
                    if (!WEEK.contains(day) || !d.days.add(day)) throw new IllegalArgumentException();
                }
                if (d.days.isEmpty()) throw new IllegalArgumentException();
            }
            d.focus=edit && args.get("focus").isJsonNull()?null:clean(value(args,"focus",true),500,true);
            return d;
        } catch (RuntimeException invalid) { throw new IllegalArgumentException("invalid digest"); }
    }

    /**
     * The saved digest meant by a request: by its name, then by its folder, by the same chats or as the only one about news.
     * Null when there is none. When several fit, the owner has to say which one.
     */
    static Digest find(List<Digest> saved,Digest wanted,Function<Digest,String> title) {
        Digest named=wanted.name.isEmpty()?null:only(saved,d->ChatChangePolicy.matches(title.apply(d),wanted.name));
        if (named!=null) return named;
        return switch(wanted.source) {
            case "folder" -> wanted.folder.isEmpty()?null:only(saved,d->d.folders() && ChatChangePolicy.matches(d.folder,wanted.folder));
            case "chats" -> wanted.allowed.isEmpty()?null:only(saved,d->d.chosen() && d.allowed.equals(wanted.allowed));
            case "news" -> only(saved,Digest::news);
            default -> null;
        };
    }

    private static Digest only(List<Digest> saved,Predicate<Digest> fits) {
        Digest found=null;
        for (Digest d:saved) if (fits.test(d)) {
            if (found!=null) throw new IllegalArgumentException("several digests");
            found=d;
        }
        return found;
    }

    /** Two digests must differ in the list and in a request by name. */
    static String free(String title,Collection<String> taken) {
        String result=title;
        for (int i=2;contains(taken,result);i++) result=title+" "+i;
        return result;
    }
    static boolean contains(Collection<String> taken,String title) { return taken.stream().anyMatch(other->ChatChangePolicy.matches(other,title)); }

    /** Used by a one-off folder summary. It never schedules a background alarm. */
    static Digest once(String folder,String identity) {
        Digest d=new Digest();
        d.folder=clean(Conversation.text(folder),64,false);
        d.provider=identity;
        d.scheduled=false;
        d.change="run_now";
        return d;
    }

    private static String value(JsonObject args,String key,boolean nullable) {
        JsonElement element=args.get(key);
        if (element!=null && element.isJsonNull() && nullable) return "";
        if (element==null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) throw new IllegalArgumentException();
        return element.getAsString();
    }

    private static String clean(String value,int maximum,boolean empty) {
        if (value==null || value.length()>maximum || !value.equals(value.trim()) || !empty && value.isEmpty()
                || value.codePoints().anyMatch(n->Character.isISOControl(n) || Character.getType(n)==Character.FORMAT)) throw new IllegalArgumentException();
        return value;
    }

    private static String clock(String value) {
        if (!value.matches("[0-2][0-9]:[0-5][0-9]")) throw new IllegalArgumentException();
        LocalTime.parse(value,CLOCK);
        return value;
    }

    /** Call only after explicit consent, and save the record before installing its alarm. */
    void activate(long now,ZoneId zone,String identity,Collection<Long> chats) {
        Objects.requireNonNull(zone);
        clock(time);
        if (identity==null || identity.isEmpty() || chats==null) throw new IllegalArgumentException();
        provider=identity;
        allowed=new LinkedHashSet<>(chats);
        activated=now;
        enabled=true;
        failures=0;
    }

    boolean sameFolder(long generation) {
        return folderId>1 && folderGeneration==generation;
    }

    // A one-off approval never grants permission for the next scheduled run.
    void confirmSchedule(Digest old) {
        if ("run_now".equals(change)) {
            scheduled=old!=null && old.scheduled;
            enabled=scheduled && old.enabled && provider.equals(old.provider);
            manual=UUID.randomUUID().toString();
            retried=false;retryUntil=0;disclosed=false;
        } else {
            enabled=scheduled && (!"edit".equals(change) || old==null || old.enabled);
        }
    }

    boolean pauseForProvider(String identity) {
        if (Objects.equals(provider,identity)) return false;
        boolean changed=enabled;
        enabled=false;
        return changed;
    }

    /** A provider change needs the same visible consent as the first schedule. */
    void approve(String identity) {
        if (identity==null || identity.isEmpty()) throw new IllegalArgumentException();
        provider=identity;
        enabled=true;
        failures=0;
    }

    private boolean ready(String identity) {
        return enabled && !running && failures<3 && !provider.isEmpty() && provider.equals(identity);
    }

    private long date(LocalDate day,ZoneId zone) {
        if (!days.contains(WEEK.get(day.getDayOfWeek().getValue()-1))) return 0;
        // Java resolves a skipped local hour forward and selects the first occurrence of an overlap.
        return day.atTime(LocalTime.parse(time,CLOCK)).atZone(zone).toEpochSecond();
    }

    private boolean unclaimed(LocalDate day,long slotTime) {
        return slotTime>0 && slotTime>=activated && slotTime>lastSlot && slotTime>lastStarted
            && (lastDay.isEmpty() || day.toString().compareTo(lastDay)>0);
    }

    /** Most recent eligible occurrence, including a delayed alarm within six hours. */
    long due(long now,ZoneId zone,String identity) {
        if (!scheduled || !ready(identity) || now<lastStarted) return 0;
        LocalDate today=Instant.ofEpochSecond(now).atZone(zone).toLocalDate();
        for (int i=0;i<2;i++) {
            LocalDate day=today.minusDays(i);
            long slotTime=date(day,zone);
            if (slotTime<=now && now-slotTime<=GRACE && unclaimed(day,slotTime)) return slotTime;
        }
        return 0;
    }

    /** Strictly future alarm. The manager separately catches up due() on wake or app opening. */
    long next(long now,ZoneId zone,String identity) {
        if (!scheduled || !ready(identity)) return 0;
        LocalDate today=Instant.ofEpochSecond(now).atZone(zone).toLocalDate();
        for (int i=0;i<=8;i++) {
            LocalDate day=today.plusDays(i);
            long slotTime=date(day,zone);
            if (slotTime>now && unclaimed(day,slotTime)) return slotTime;
        }
        return 0;
    }

    /** True means the caller must atomically save this record before making any request. */
    synchronized boolean claim(long now,ZoneId zone,String identity) {
        long slotTime=due(now,zone,identity);
        if (slotTime==0) return false;
        lastSlot=slotTime;
        lastDay=Instant.ofEpochSecond(slotTime).atZone(zone).toLocalDate().toString();
        lastStarted=started=now;
        running=true;
        return true;
    }

    /** Use one random token per user tap. Saving the token protects a repeated callback. */
    synchronized boolean claimManual(long now,String identity,String token) {
        if (!ready(identity) || now<lastStarted || token==null || token.isEmpty() || token.equals(manualToken) || manualReceipts.contains(token)) return false;
        manualToken=token;
        manualReceipts.add(token);
        while (manualReceipts.size()>MAX_ISSUES) manualReceipts.remove(manualReceipts.iterator().next());
        lastStarted=started=now;
        running=true;
        return true;
    }

    /** Supply the read window's upper bound for success so no intervening messages are skipped. */
    synchronized void complete(long windowEnd,boolean success) {
        if (!running) return;
        running=false;
        if (success) {
            lastSuccess=Math.max(lastSuccess,windowEnd);
            failures=0;
        } else if (++failures>=3) enabled=false;
        if (!scheduled) enabled=false;
    }

    /** Process death never permits a second request for the already claimed occurrence. */
    void recover() { running=false; }
    long since(long now) { return lastSuccess==0?now-86400:Math.min(now,lastSuccess); }
    void addIssue(Conversation.Turn issue) {
        issues.add(Objects.requireNonNull(issue));
        while (issues.size()>MAX_ISSUES) issues.remove(0);
    }
}
