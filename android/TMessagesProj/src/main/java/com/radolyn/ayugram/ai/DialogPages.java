package com.radolyn.ayugram.ai;

import android.os.SystemClock;
import org.telegram.messenger.*;
import java.util.*;
import java.util.function.Consumer;

/** Coalesce callers and page the native dialog list once per signed-in account. UI thread. */
final class DialogPages {
    private static final Map<Integer,DialogPages> sessions=new HashMap<>();
    private final List<Consumer<Boolean>> pending=new ArrayList<>();
    private final MessagesController mc;
    private final int slot;
    private final long owner;
    private final long deadline=SystemClock.elapsedRealtime()+180000;
    private Boolean complete;

    private DialogPages(int slot,long owner) {
        this.slot=slot;
        this.owner=owner;
        mc=MessagesController.getInstance(slot);
    }

    static void ensure(int slot,Consumer<Boolean> callback) {
        long owner=UserConfig.getInstance(slot).getClientUserId();
        DialogPages pages=sessions.get(slot);
        if (pages==null || pages.owner!=owner || retry(pages.complete,pages.mc.getAllDialogs().size())) {
            pages=new DialogPages(slot,owner);
            sessions.put(slot,pages);
        }
        if (pages.complete!=null) callback.accept(pages.complete);
        else {
            pages.pending.add(callback);
            if (pages.pending.size()==1) pages.tick();
        }
    }

    static boolean retry(Boolean complete,int count) { return Boolean.FALSE.equals(complete) && count<5000; }

    enum Step { LOAD, WAIT, DONE, PARTIAL }
    static Step step(int count,boolean end,boolean loading,long left,long wait) {
        if (end && count<=5000) return Step.DONE;
        if (count>=5000 || left<=0 || wait>=left) return Step.PARTIAL;
        return loading || wait>0?Step.WAIT:Step.LOAD;
    }

    private void tick() {
        long now=SystemClock.elapsedRealtime();
        boolean current=owner!=0 && owner==UserConfig.getInstance(slot).getClientUserId();
        boolean done=current;
        for (int folder=0;current && folder<=1;folder++) {
            Step step=step(mc.getAllDialogs().size(),mc.isDialogsEndReached(folder) && mc.isServerDialogsEndReached(folder),
                mc.isLoadingDialogs(folder),deadline-now,mc.getDialogRetryAfter(folder)-now);
            if (step==Step.PARTIAL) { finish(false); return; }
            if (step!=Step.DONE) done=false;
            if (step==Step.LOAD) mc.loadDialogs(folder,-1,100,!mc.isDialogsEndReached(folder));
        }
        if (done || !current) finish(done);
        // Telegram sorts and redraws the whole chat list after every page.
        else AndroidUtilities.runOnUIThread(this::tick,ApplicationLoader.mainInterfacePaused?150:400);
    }

    private void finish(boolean result) {
        complete=result;
        for (Consumer<Boolean> callback:pending) callback.accept(result);
        pending.clear();
    }
}
