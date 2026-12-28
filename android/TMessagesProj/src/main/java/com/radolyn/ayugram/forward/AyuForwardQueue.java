/* AyuGram forwarding queue, GNU GPL version 3 or later. */
package com.radolyn.ayugram.forward;

import java.util.ArrayList;
import java.util.Collection;
import java.util.function.Consumer;

/** Main-thread queue. The next message starts only after the current message is acknowledged. */
public final class AyuForwardQueue<T> {
    private final ArrayList<T> items;
    private final Consumer<T> sender;
    private int completed;
    private boolean started;
    private boolean cancelled;
    private boolean failed;

    public AyuForwardQueue(Collection<T> selection, Consumer<T> sender) {
        items = new ArrayList<>(selection);
        this.sender = sender;
    }

    public boolean start() {
        if (started || finished()) return false;
        started = true;
        sender.accept(items.get(completed));
        return true;
    }

    public boolean complete(T item) {
        if (!started || finished() || current() != item) return false;
        completed++;
        if (!finished()) sender.accept(items.get(completed));
        return true;
    }

    public boolean fail(T item) {
        if (!started || finished() || current() != item) return false;
        failed = true;
        return true;
    }

    public T cancel() {
        if (finished()) return null;
        T current = started ? current() : null;
        cancelled = true;
        return current;
    }

    public T current() { return finished() ? null : items.get(completed); }
    public int completed() { return completed; }
    public int total() { return items.size(); }
    public boolean failed() { return failed; }
    public boolean cancelled() { return cancelled; }
    public boolean finished() { return cancelled || failed || completed == items.size(); }
}
