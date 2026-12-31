package com.radolyn.ayugram.ai;

import android.os.Process;
import org.telegram.messenger.*;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

/** Slow work of the assistant: JSON, links, saving. Not on the UI thread and not in a queue that Telegram itself waits for. */
final class Aside {
    private static final int PRIORITY=Process.THREAD_PRIORITY_BACKGROUND+Process.THREAD_PRIORITY_MORE_FAVORABLE;
    private static final class Holder {
        static final DispatchQueue queue=new DispatchQueue("hqAssistantQueue",true,PRIORITY);
    }

    static void run(Runnable job) { Holder.queue.postRunnable(job); }

    /** The result comes back on the UI thread, null when the job has failed. */
    static <T> void make(Callable<T> job,Consumer<T> done) {
        run(()->{
            T made=null;
            try { made=job.call(); }
            catch (Exception failed) { FileLog.e(failed); }
            T result=made;
            AndroidUtilities.runOnUIThread(()->done.accept(result));
        });
    }

    /** For own threads of the assistant: a long answer must not take the time of the interface. */
    static Thread thread(Runnable job,String name) {
        return new Thread(()->{
            Process.setThreadPriority(PRIORITY);
            job.run();
        },name);
    }
}
