package com.radolyn.ayugram.ai;

import android.os.SystemClock;
import java.util.*;
import java.util.function.Consumer;
import org.telegram.messenger.*;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.BaseFragment;

/** Pages the native topic cache without changing read state. Callbacks run on the UI thread. */
final class MissedTopics {
    static final class Topic {
        final int id,unread,readMax,date;
        final String title;
        Topic(int id,String title,int unread,int readMax,int date) {
            this.id=id;this.title=safeTitle(title);this.unread=Math.max(0,unread);
            this.readMax=readMax;this.date=date;
        }
    }

    static final class Result {
        final List<Topic> topics;
        final boolean complete;
        Result(List<Topic> topics,boolean complete) {
            this.topics=Collections.unmodifiableList(topics);this.complete=complete;
        }
    }

    static String safeTitle(String value) { return MissedSelection.safeTitle(value); }

    static Result snapshot(MessagesController mc,long dialog) {
        if (dialog>=0 || !mc.isForum(dialog)) return new Result(Collections.emptyList(),true);
        TopicsController controller=mc.getTopicsController();
        ArrayList<TLRPC.TL_forumTopic> cached=controller.getTopics(-dialog);
        List<Topic> result=new ArrayList<>();
        Set<Integer> seen=new HashSet<>();
        if (cached!=null) for (TLRPC.TL_forumTopic topic:cached) {
            if (topic.id<=0 || topic instanceof TLRPC.TL_forumTopicDeleted || !seen.add(topic.id)) continue;
            // topic.date is the creation date. Only the last message can establish freshness.
            result.add(new Topic(topic.id,topic.title,topic.unread_count,topic.read_inbox_max_id,
                topic.topMessage==null?0:topic.topMessage.date));
        }
        return new Result(result,controller.endIsReached(-dialog));
    }

    /** The returned runnable detaches this caller while the shared native cache remains usable. */
    static Runnable load(BaseFragment host,long dialog,Consumer<Result> done) {
        class Load implements Runnable {
            final long owner=host.getUserConfig().getClientUserId();
            final int slot=host.getCurrentAccount();
            final long deadline=SystemClock.elapsedRealtime()+60000;
            boolean cancelled;
            void cancel() { cancelled=true;AndroidUtilities.cancelRunOnUIThread(this); }
            @Override public void run() {
                if (cancelled) return;
                if (owner==0 || owner!=host.getUserConfig().getClientUserId() || slot!=host.getCurrentAccount()
                        || !ChatHistory.peer(host,dialog,host.getMessagesController().getChat(-dialog))) {
                    cancel();done.accept(new Result(Collections.emptyList(),false));return;
                }
                Result result=snapshot(host.getMessagesController(),dialog);
                if (result.complete || SystemClock.elapsedRealtime()>=deadline) { cancel();done.accept(result);return; }
                host.getMessagesController().getTopicsController().loadTopics(-dialog);
                AndroidUtilities.runOnUIThread(this,200);
            }
        }
        Load load=new Load();load.run();return load::cancel;
    }
}
