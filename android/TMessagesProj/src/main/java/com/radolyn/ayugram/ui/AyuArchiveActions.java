/* AyuGram local archive actions, GNU GPL version 3 or later. */
package com.radolyn.ayugram.ui;

import android.util.SparseArray;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ChatActivity;

import com.radolyn.ayugram.messages.AyuMessagesController;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collection;

import static org.telegram.messenger.LocaleController.getString;

/** Coordinates confirmed local removal across visible archive and chat screens. */
public final class AyuArchiveActions {
    private static final ArrayList<WeakReference<ChatActivity>> chats = new ArrayList<>();
    private static final ArrayList<WeakReference<AyuMessageArchive>> viewers = new ArrayList<>();

    private AyuArchiveActions() {}

    public static void register(ChatActivity chat) {
        chats.removeIf(reference -> reference.get() == null || reference.get() == chat);
        chats.add(new WeakReference<>(chat));
    }

    static void register(AyuMessageArchive viewer) {
        viewers.removeIf(reference -> reference.get() == null || reference.get() == viewer);
        viewers.add(new WeakReference<>(viewer));
    }

    public static boolean hasArchived(SparseArray<MessageObject>[] selectedMessagesIds) {
        for (SparseArray<MessageObject> selection : selectedMessagesIds) {
            for (int i = 0; i < selection.size(); i++) {
                if (AyuChatActions.isDeleted(selection.valueAt(i))) return true;
            }
        }
        return false;
    }

    public static boolean canDeleteLive(ChatActivity chat, SparseArray<MessageObject>[] selectedMessagesIds) {
        boolean hasLive = false;
        for (SparseArray<MessageObject> selection : selectedMessagesIds) {
            for (int i = 0; i < selection.size(); i++) {
                MessageObject message = selection.valueAt(i);
                if (AyuChatActions.isDeleted(message)) continue;
                if (!message.canDeleteMessage(chat.getChatMode() == ChatActivity.MODE_SCHEDULED, chat.getCurrentChat())) return false;
                hasLive = true;
            }
        }
        return hasLive;
    }

    public static void purgeSelected(ChatActivity chat, SparseArray<MessageObject>[] selectedMessagesIds,
                                     boolean deleteRemaining, java.util.function.Consumer<MessageObject> deselect,
                                     Runnable deleteLive) {
        java.util.HashMap<Long, ArrayList<Integer>> groups = new java.util.HashMap<>();
        for (SparseArray<MessageObject> selection : selectedMessagesIds) {
            for (int i = 0; i < selection.size(); i++) {
                MessageObject message = selection.valueAt(i);
                if (AyuChatActions.isDeleted(message)) groups.computeIfAbsent(message.getDialogId(), ignored -> new ArrayList<>()).add(message.getId());
            }
        }
        if (groups.isEmpty()) return;
        confirm(chat, R.string.AyuDeletePermanently, R.string.AyuDeletePermanentlyInfo, () -> {
            if (deleteRemaining) {
                ArrayList<MessageObject> archived = new ArrayList<>();
                for (SparseArray<MessageObject> selection : selectedMessagesIds) {
                    for (int i = 0; i < selection.size(); i++) {
                        if (AyuChatActions.isDeleted(selection.valueAt(i))) archived.add(selection.valueAt(i));
                    }
                }
                for (MessageObject message : archived) deselect.accept(message);
            } else {
                chat.clearSelectionMode();
            }
            int[] pending = {groups.size()};
            for (java.util.Map.Entry<Long, ArrayList<Integer>> group : groups.entrySet()) {
                purge(chat.getCurrentAccount(), group.getKey(), group.getValue(), () -> {
                    if (--pending[0] == 0 && deleteRemaining) deleteLive.run();
                });
            }
        });
    }

    public static void confirm(BaseFragment fragment, int title, int message, Runnable confirmed) {
        if (fragment.getParentActivity() == null) return;
        fragment.showDialog(new AlertDialog.Builder(fragment.getParentActivity(), fragment.getResourceProvider())
                .setTitle(getString(title))
                .setMessage(getString(message))
                .setNegativeButton(getString(R.string.Cancel), null)
                .setPositiveButton(getString(R.string.Delete), (dialog, which) -> confirmed.run())
                .create());
    }

    public static void purge(int account, long dialogId, Collection<Integer> ids, Runnable done) {
        ArrayList<Runnable> removals = new ArrayList<>();
        chats.removeIf(reference -> reference.get() == null);
        for (WeakReference<ChatActivity> reference : chats) {
            ChatActivity chat = reference.get();
            if (chat != null && chat.getCurrentAccount() == account) {
                removals.add(chat.ayuPrepareArchiveRemoval(dialogId, ids));
            }
        }
        AyuMessagesController.purge(account, dialogId, ids, () -> {
            for (Runnable removal : removals) removal.run();
            viewers.removeIf(reference -> reference.get() == null);
            for (WeakReference<AyuMessageArchive> reference : viewers) {
                AyuMessageArchive viewer = reference.get();
                if (viewer != null && viewer.getCurrentAccount() == account) viewer.reloadArchive();
            }
            if (done != null) done.run();
        });
    }
}
