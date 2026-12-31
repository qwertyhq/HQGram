package com.radolyn.ayugram.ai;

import android.os.SystemClock;
import org.telegram.messenger.*;
import java.util.*;
import java.util.function.*;

/** A long walk over the state of Telegram in short steps: frames and touches get their time in between. UI thread. */
final class Slices {
    private static final int STEP=3,GAP=12;

    /** Nobody looks at a hidden app, there the walk may go on at once. */
    static int gap() { return ApplicationLoader.mainInterfacePaused?0:GAP; }

    /** The step returns false when nothing is left. */
    static void walk(BooleanSupplier step) {
        long until=SystemClock.elapsedRealtime()+STEP;
        while (step.getAsBoolean()) if (SystemClock.elapsedRealtime()>=until) {
            AndroidUtilities.runOnUIThread(()->walk(step),gap());
            return;
        }
    }

    /** Without live nothing happens any more, neither the rest nor the end. */
    static <T> void each(Collection<T> items,BooleanSupplier live,Consumer<T> job,Runnable done) {
        Iterator<T> left=new ArrayList<>(items).iterator();
        walk(()->{
            if (!live.getAsBoolean()) return false;
            if (!left.hasNext()) { done.run(); return false; }
            job.accept(left.next());
            return true;
        });
    }
}
