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

    /** One page of the chats that fit. An unavailable chat must not get here: even its place in the count tells something. */
    static final class Page {
        private final JsonArray rows=new JsonArray();
        private final int skip,limit;
        private int total;

        Page(int skip,int limit) {
            if (skip<0 || limit<1 || limit>200) throw new IllegalArgumentException();
            this.skip=skip;
            this.limit=limit;
        }

        /** The row is asked for only when it is on this page. */
        void add(Supplier<JsonObject> row) {
            if (total++>=skip && rows.size()<limit) rows.add(row.get());
        }

        JsonObject result(boolean complete) {
            JsonObject result=new JsonObject();
            result.add("chats",rows);
            result.addProperty("total",total);
            result.addProperty("more",skip<total && rows.size()<total-skip);
            result.addProperty("complete",complete);
            return result;
        }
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
