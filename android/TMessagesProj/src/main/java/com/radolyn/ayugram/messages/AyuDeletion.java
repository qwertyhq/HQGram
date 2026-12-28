/* AyuGram local deletion events, GNU GPL version 3 or later. */
package com.radolyn.ayugram.messages;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;

/** A permit travels only with the optimistic local event. Server updates, retries and timers
 * create independent lists, so a failed request cannot leave an ID permitted for later use. */
public final class AyuDeletion {
    private final int account;
    private final long dialogId;

    private AyuDeletion(int account, long dialogId) {
        this.account = account;
        this.dialogId = dialogId;
    }

    private static final class LocalIds extends ArrayList<Integer> {
        final AyuDeletion scope;
        final HashSet<Integer> original;

        LocalIds(int account, long dialogId, Collection<Integer> ids) {
            super(ids);
            scope = new AyuDeletion(account, dialogId);
            original = new HashSet<>(this);
        }
    }

    public static ArrayList<Integer> local(int account, long dialogId, Collection<Integer> ids) {
        return new LocalIds(account, dialogId, ids);
    }

    /** Telegram aggregates non-channel updates under dialog 0. Only tag local IDs in a mixed batch. */
    public static ArrayList<Integer> append(int account, ArrayList<Integer> batch, ArrayList<Integer> update) {
        if (batch == null) batch = new ArrayList<>();
        if (update instanceof LocalIds && permitsDialog(account, 0, ((LocalIds) update).scope)) {
            if (!(batch instanceof LocalIds)) {
                LocalIds mixed = new LocalIds(account, 0, java.util.Collections.emptyList());
                mixed.addAll(batch);
                batch = mixed;
            }
            ((LocalIds) batch).original.addAll(((LocalIds) update).original);
        }
        batch.addAll(update);
        return batch;
    }

    public static boolean isPermitted(int account, long dialogId, int id, List<Integer> event) {
        if (!(event instanceof LocalIds)) return false;
        LocalIds local = (LocalIds) event;
        return permitsDialog(account, dialogId, local.scope) && local.original.contains(id);
    }

    public static AyuDeletion dialog(int account, long dialogId) {
        return new AyuDeletion(account, dialogId);
    }

    public static boolean permitsDialog(int account, long dialogId, Object event) {
        if (!(event instanceof AyuDeletion)) return false;
        AyuDeletion scope = (AyuDeletion) event;
        return scope.account == account && scope.dialogId == dialogId;
    }
}
