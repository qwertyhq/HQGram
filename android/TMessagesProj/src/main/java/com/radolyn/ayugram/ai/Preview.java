package com.radolyn.ayugram.ai;

import com.google.gson.*;
import java.util.*;
import java.util.function.*;

/** Selection and scheduling shared by chat discovery and bounded previews. */
final class Preview {
    static String text(String value) {
        String clean=Conversation.text(value==null?"":value);
        int count=clean.codePointCount(0,clean.length());
        return count<=200?clean:clean.substring(0,clean.offsetByCodePoints(0,200));
    }

    static boolean publicChannel(boolean available,boolean broadcast,boolean joined,boolean username) {
        return available && broadcast && joined && username;
    }

    /** The mapper must reject unavailable rows before returning names, folders or counts. */
    static <T> JsonObject page(Collection<T> candidates,Function<T,JsonObject> mapper,int skip,int limit,boolean complete) {
        if (skip<0 || limit<1 || limit>200) throw new IllegalArgumentException();
        JsonArray rows=new JsonArray();
        int total=0;
        for (T candidate:candidates) {
            JsonObject row=mapper.apply(candidate);
            if (row==null) continue;
            if (total>=skip && rows.size()<limit) rows.add(row);
            total++;
        }
        JsonObject result=new JsonObject();
        result.add("chats",rows);
        result.addProperty("total",total);
        result.addProperty("more",skip<total && rows.size()<total-skip);
        result.addProperty("complete",complete);
        return result;
    }

    /** UI-thread queue. A duplicate or late callback cannot start more work or finish twice. */
    static final class Batch<T,R> {
        private final List<T> targets;
        private final BiConsumer<T,Consumer<R>> request;
        private final Consumer<Map<T,R>> done;
        private final Map<T,R> results=new HashMap<>();
        private int next,active;
        private boolean cancelled,finished,pumping;

        Batch(Collection<T> targets,BiConsumer<T,Consumer<R>> request,Consumer<Map<T,R>> done) {
            this.targets=new ArrayList<>(new LinkedHashSet<>(targets));
            this.request=request;
            this.done=done;
        }

        void start() { pump(); }
        void cancel() { cancelled=true; }

        private void pump() {
            if (pumping || cancelled || finished) return;
            pumping=true;
            while (!cancelled && active<4 && next<targets.size()) {
                T target=targets.get(next++);
                active++;
                boolean[] accepted={false};
                request.accept(target,value->{
                    if (cancelled || finished || accepted[0]) return;
                    accepted[0]=true;
                    active--;
                    results.put(target,value);
                    pump();
                });
            }
            pumping=false;
            if (!cancelled && !finished && next==targets.size() && active==0) {
                finished=true;
                Map<T,R> ordered=new LinkedHashMap<>();
                for (T target:targets) ordered.put(target,results.get(target));
                done.accept(ordered);
            }
        }
    }
}
