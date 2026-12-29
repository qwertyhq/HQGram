package com.radolyn.ayugram.downloads;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.function.ToLongFunction;

/** Lifetime rules shared by native transfer callbacks and the stream reference lookup. */
public final class FileTransferLifecycle {
    private FileTransferLifecycle() {}

    public static boolean droppedRunning(int constructor) { return constructor==0xcd78e586; }
    public static int streamStatus(boolean finished,boolean cancelled) { return finished?1:cancelled?-1:0; }

    public static <T> boolean ownsDocument(long requested,Long primary,Iterable<T> alternatives,
                                           ToLongFunction<T> id,Predicate<T> video) {
        if (primary!=null && primary==requested) return true;
        if (alternatives!=null) for (T document:alternatives)
            if (document!=null && id.applyAsLong(document)==requested) return video.test(document);
        return false;
    }

    /** Keep registration open until every request has a callback, including synchronous completions. */
    public static final class Cancellations {
        private final Runnable done;
        private int pending=1;
        private boolean sealed;
        public Cancellations(Runnable done) { this.done=done; }
        public synchronized Runnable add() {
            if (sealed) throw new IllegalStateException("Cancellation registration finished");
            pending++;
            AtomicBoolean used=new AtomicBoolean();
            return ()->{ if (used.compareAndSet(false,true)) complete(); };
        }
        public void seal() {
            synchronized (this) { if (sealed) return; sealed=true; }
            complete();
        }
        private void complete() {
            boolean run;
            synchronized (this) { run=--pending==0; }
            if (run && done!=null) done.run();
        }
    }

    /** The caller and active transfer own parents. A stream URI index must not retain old messages. */
    public static final class References<T> {
        private final AtomicInteger next=new AtomicInteger();
        private final ReferenceQueue<T> collected=new ReferenceQueue<>();
        private final ConcurrentHashMap<Integer,Entry<T>> parents=new ConcurrentHashMap<>();
        private static final class Entry<T> extends WeakReference<T> {
            final int id;
            Entry(int id,T parent,ReferenceQueue<T> queue) { super(parent,queue);this.id=id; }
        }
        @SuppressWarnings("unchecked") private void clean() {
            for (Entry<T> entry;(entry=(Entry<T>)collected.poll())!=null;) parents.remove(entry.id,entry);
        }
        public int put(T parent) {
            clean();
            int id=next.getAndIncrement();
            if (parent!=null) parents.put(id,new Entry<>(id,parent,collected));
            return id;
        }
        public T get(int id) {
            clean();
            Entry<T> ref=parents.get(id);
            return ref==null?null:ref.get();
        }
    }
}
