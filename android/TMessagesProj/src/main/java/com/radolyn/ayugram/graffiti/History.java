package com.radolyn.ayugram.graffiti;

import java.util.ArrayDeque;
import java.util.function.Consumer;
import java.util.function.Function;

final class History<T> {
    private final ArrayDeque<T> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    private final Consumer<T> dispose;
    private boolean closed;

    History(Consumer<T> dispose) { this.dispose = dispose; }

    synchronized void push(T value) {
        if (closed) { dispose.accept(value); return; }
        while (!redo.isEmpty()) dispose.accept(redo.pop());
        if (undo.size() >= 128) dispose.accept(undo.removeLast());
        undo.push(value);
    }

    synchronized void move(boolean forward,Function<T,T> swap) {
        var from = forward ? redo : undo;
        if (from.isEmpty()) return;
        T inverse = swap.apply(from.peek());
        if (inverse == null) return;
        (forward ? undo : redo).push(inverse);
        dispose.accept(from.pop());
    }

    synchronized boolean has(boolean forward) { return !(forward ? redo : undo).isEmpty(); }

    synchronized void close() {
        closed = true;
        while (!undo.isEmpty()) dispose.accept(undo.pop());
        while (!redo.isEmpty()) dispose.accept(redo.pop());
    }
}