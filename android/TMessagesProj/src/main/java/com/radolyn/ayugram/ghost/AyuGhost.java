/*
 * Request interception and manual read adapted from AyuGram in NagramXF, GPL-3.0.
 * See NOTICE for source information.
 */
package com.radolyn.ayugram.ghost;

import com.radolyn.ayugram.AyuConfig;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.utils.tlutils.TlUtils;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.RequestDelegate;
import org.telegram.tgnet.RequestDelegateTimestamp;
import org.telegram.tgnet.TLMethod;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.tlgen.*;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.WeakHashMap;

/** Account-scoped ghost mode, with an explicit one-request manual-read bypass. */
public final class AyuGhost {
    private static final Map<TLObject, Long> requestOwners = java.util.Collections.synchronizedMap(new WeakHashMap<>());

    public static void captureOwner(int account, TLObject request) {
        AyuGhostPolicy.Kind kind = AyuGhostRequests.kind(request);
        if (kind == AyuGhostPolicy.Kind.STORY) StoryPrivacy.capture(account, request);
        if (kind == AyuGhostPolicy.Kind.READ || kind == AyuGhostPolicy.Kind.TYPING || kind == AyuGhostPolicy.Kind.VIEWS)
            requestOwners.put(request, UserConfig.getInstance(account).getClientUserId());
    }

    private static final IdentityHashMap<TLObject, Integer> explicitReads = new IdentityHashMap<>();
    private static final WeakHashMap<TLObject, Integer> automaticSchedules = new WeakHashMap<>();
    private static final WeakHashMap<TLObject, ReadTarget> reactionTargets = new WeakHashMap<>();
    private static final AyuGhostPolicy.ReadCapture readCapture = new AyuGhostPolicy.ReadCapture();
    private static final AyuOfflineDebouncer offlineAfterAction = new AyuOfflineDebouncer(new AyuOfflineDebouncer.Runtime() {
        @Override public long userId(int account) { return UserConfig.getInstance(account).getClientUserId(); }
        @Override public boolean hideOnline(int account) { return AyuConfig.hideOnline(account); }
        @Override public void sendOffline(int account) { sendOfflinePacket(account); }
        @Override public void post(Runnable action, long delay) { AndroidUtilities.runOnUIThread(action, delay); }
        @Override public void cancel(Runnable action) { AndroidUtilities.cancelRunOnUIThread(action); }
    });

    private static final class ReadTarget {
        final int account;
        final long dialogId;
        final int maxId;
        final long topicId;

        ReadTarget(int account, MessageObject message) {
            this.account = account;
            dialogId = message.getDialogId();
            maxId = message.getId();
            topicId = message.getTopicId();
        }
    }

    private AyuGhost() {}

    public static boolean captureReadEvent(int account, long dialogId, Object event, boolean explicitAction) {
        return readCapture.shouldBlock(account, event, AyuExclusions.hideRead(account, dialogId), explicitAction);
    }

    public static void onConfigChanged(int account) {
        AndroidUtilities.runOnUIThread(() -> {
            offlineAfterAction.cancel(account);
            if (AyuConfig.hideOnline(account)) sendOfflinePacket(account);
        });
    }

    private static void sendOfflinePacket(int account) {
        TLMethod_account_updateStatus offline = new TLMethod_account_updateStatus();
        offline.offline = true;
        ConnectionsManager.getInstance(account).sendRequest(offline, (response, error) -> {});
    }

    /** Capture the user before sending, so a response cannot affect a reused account slot. */
    public static long onlineActionUserId(int account, TLObject request) {
        return AyuGhostRequests.isOnlineAction(request) && AyuConfig.hideOnline(account)
                ? UserConfig.getInstance(account).getClientUserId() : 0;
    }

    public static boolean intercept(int account, TLObject request, RequestDelegate done,
                                    RequestDelegateTimestamp timestampDone) {
        AyuGhostPolicy.Kind kind = AyuGhostRequests.kind(request);
        if (kind == AyuGhostPolicy.Kind.OTHER) {
            synchronized (automaticSchedules) {
                Integer scheduleAccount = automaticSchedules.get(request);
                if (scheduleAccount != null && scheduleAccount == account) {
                    // Uploading can take longer than the initial delay. Keep a future date at send time.
                    AyuGhostRequests.refreshSchedule(request, ConnectionsManager.getInstance(account).getCurrentTime() + 12);
                }
            }
            return false;
        }
        Long owner = requestOwners.remove(request);
        boolean stale = owner != null && owner != UserConfig.getInstance(account).getClientUserId();
        if (!stale && com.radolyn.ayugram.typing.Typing.explicit(account, request)) return false;
        synchronized (explicitReads) {
            Integer allowedAccount = explicitReads.remove(request);
            if (!stale && allowedAccount != null && allowedAccount == account) {
                return false;
            }
        }
        AyuGhostPolicy.Action action = stale ? AyuGhostPolicy.Action.BLOCK : AyuGhostPolicy.decide(kind,
                (kind == AyuGhostPolicy.Kind.READ || kind == AyuGhostPolicy.Kind.VIEWS) &&
                        AyuGhostRequests.blockRead(request, dialog -> dialog == 0
                                ? AyuConfig.enabled(account) || AyuConfig.hideRead(account)
                                : AyuExclusions.hideRead(account, dialog)),
                kind == AyuGhostPolicy.Kind.STORY && StoryPrivacy.block(account, request),
                kind == AyuGhostPolicy.Kind.ONLINE && AyuConfig.hideOnline(account),
                kind == AyuGhostPolicy.Kind.TYPING && AyuExclusions.hideTyping(account, AyuGhostRequests.dialog(request)));
        if (action == AyuGhostPolicy.Action.OFFLINE) {
            ((TLMethod_account_updateStatus) request).offline = true;
        } else if (action == AyuGhostPolicy.Action.NO_INCREMENT) {
            ((TLMethod_messages_getMessagesViews) request).increment = false;
        } else if (action == AyuGhostPolicy.Action.BLOCK) {
            TLObject response = AyuGhostRequests.localResponse(request);
            Utilities.stageQueue.postRunnable(() -> {
                if (done != null) {
                    done.run(response, null);
                } else if (timestampDone != null) {
                    timestampDone.run(response, null, System.currentTimeMillis());
                }
            });
            return true;
        }
        return false;
    }

    public static int scheduleDate(int account, long dialogId, int requested) {
        return AyuGhostPolicy.scheduleDate(AyuConfig.scheduled(account),
                DialogObject.isEncryptedDialog(dialogId), requested,
                ConnectionsManager.getInstance(account).getCurrentTime());
    }

    public static void registerAutomaticSchedule(int account, TLObject request, Map<String, String> params) {
        registerAutomaticSchedule(account, request, params != null && "1".equals(params.get("ayuAutoScheduled")));
    }

    public static void registerAutomaticSchedule(int account, TLObject request, boolean automatic) {
        if (automatic) {
            synchronized (automaticSchedules) {
                automaticSchedules.put(request, account);
            }
        }
    }

    public static void scheduleGame(int account, TLRPC.TL_messages_sendMedia request) {
        request.schedule_date = scheduleDate(account, DialogObject.getPeerDialogId(request.peer), 0);
        if (request.schedule_date != 0) {
            request.flags |= 1024;
            registerAutomaticSchedule(account, request, true);
        }
    }

    public static void registerReaction(int account, TLObject request, MessageObject message) {
        synchronized (reactionTargets) {
            reactionTargets.put(request, new ReadTarget(account, message));
        }
    }

    /** Called after a successful reply/reaction, never after an unsuccessful send. */
    public static void onResponse(int account, TLObject request, TLRPC.TL_error error, long actionUserId) {
        if (actionUserId != 0) {
            AndroidUtilities.runOnUIThread(() -> offlineAfterAction.completed(account, actionUserId, error == null));
        }
        ReadTarget reactionTarget;
        synchronized (reactionTargets) {
            reactionTarget = reactionTargets.remove(request);
        }
        if (error != null || !AyuConfig.hideRead(account) || !AyuConfig.readOnAction(account)) {
            return;
        }
        if (reactionTarget != null && reactionTarget.account == account) {
            if (AyuExclusions.get(account, reactionTarget.dialogId, AyuExclusions.READ) != AyuExclusions.DEFAULT) return;
            AndroidUtilities.runOnUIThread(() -> markRead(account, reactionTarget.dialogId,
                    reactionTarget.maxId, 0, reactionTarget.topicId));
            return;
        }
        TLGen_InputPeer peer = TlUtils.getInputPeerFromSendMessageRequest(request);
        TLGen_InputReplyTo reply = TlUtils.getInputReplyToFromSendMessageRequest(request);
        int target = 0;
        if (request instanceof TLMethod_messages_sendReaction) {
            TLMethod_messages_sendReaction reaction = (TLMethod_messages_sendReaction) request;
            peer = reaction.peer;
            target = reaction.msg_id;
        } else if (request instanceof TLMethod_messages_sendPaidReaction) {
            TLMethod_messages_sendPaidReaction reaction = (TLMethod_messages_sendPaidReaction) request;
            peer = reaction.peer;
            target = reaction.msg_id;
        }
        if (reply instanceof TLGen_InputReplyTo_inputReplyToMessage) {
            if (reply.reply_to_peer_id == null || peer != null
                    && DialogObject.getPeerDialogId(reply.reply_to_peer_id) == DialogObject.getPeerDialogId(peer)) {
                target = reply.reply_to_msg_id;
            }
        }
        if (peer != null && (target > 0 || reply instanceof TLGen_InputReplyTo_inputReplyToMessage)) {
            long dialogId = DialogObject.getPeerDialogId(peer);
            if (AyuExclusions.get(account, dialogId, AyuExclusions.READ) != AyuExclusions.DEFAULT) return;
            int maxId = target;
            long topicId = reply != null && reply.monoforum_peer_id != null
                    ? DialogObject.getPeerDialogId(reply.monoforum_peer_id)
                    : reply instanceof TLGen_InputReplyTo_inputReplyToMessage message ? message.top_msg_id : 0;
            AndroidUtilities.runOnUIThread(() -> {
                Integer localMax = MessagesController.getInstance(account).dialogs_read_inbox_max.get(dialogId);
                markRead(account, dialogId, topicId == 0 && localMax != null ? Math.max(maxId, localMax) : maxId, 0, topicId);
            });
        }
    }

    public static void onSecretReply(int account, long dialogId, int date) {
        if (AyuConfig.hideRead(account) && AyuConfig.readOnAction(account)
                && AyuExclusions.get(account, dialogId, AyuExclusions.READ) == AyuExclusions.DEFAULT) {
            markRead(account, dialogId, 0, date, 0);
        }
    }

    // ChatActivity clears the local unread flag as soon as the bubble is visible.
    // Keep only live bubbles whose server receipt was suppressed.
    private static final WeakHashMap<MessageObject, Boolean> unread = new WeakHashMap<>();

    public static synchronized void rememberUnread(int account, MessageObject message) {
        if (message.isUnread() && !message.isOut() && AyuExclusions.hideRead(account, message.getDialogId())) {
            unread.put(message, true);
        }
    }

    public static synchronized boolean canReadUntil(int account, MessageObject message) {
        if (message == null || account != message.currentAccount || message.isOut() || message.scheduled
                || message.isDateObject || message.isSponsored() || message.messageOwner instanceof TLRPC.TL_messageService
                || message.getId() <= 0 || !message.isUnread() && !unread.containsKey(message)) return false;
        long dialog = message.getDialogId();
        MessagesController controller = MessagesController.getInstance(account);
        return dialog != 0 && !DialogObject.isEncryptedDialog(dialog)
                && !controller.isForum(dialog) && !controller.isMonoForum(dialog)
                && AyuExclusions.hideRead(account, dialog)
                && !com.radolyn.ayugram.messages.AyuMessagesController.isDeleted(account, dialog, message.getId());
    }

    public static void readUntil(int account, MessageObject message) {
        if (canReadUntil(account, message)) markRead(account, message.getDialogId(), message.getId(), 0, 0);
    }

    private static synchronized void acknowledged(int account, long dialog, int maxId) {
        unread.keySet().removeIf(item -> item.currentAccount == account
                && item.getDialogId() == dialog && item.getId() <= maxId);
    }

    public static void markRead(int account, long dialogId, int maxId, int maxDate, long topicId) {
        MessagesController controller = MessagesController.getInstance(account);
        TLMethod<?> request;
        if (DialogObject.isEncryptedDialog(dialogId)) {
            TLRPC.EncryptedChat chat = controller.getEncryptedChat(DialogObject.getEncryptedChatId(dialogId));
            if (chat == null || maxDate <= 0) {
                return;
            }
            TLMethod_messages_readEncryptedHistory read = new TLMethod_messages_readEncryptedHistory();
            read.peer = new TLGen_InputEncryptedChat();
            read.peer.chat_id = chat.id;
            read.peer.access_hash = chat.access_hash;
            read.max_date = maxDate;
            request = read;
        } else if (maxId <= 0) {
            return;
        } else if (topicId != 0 && controller.isMonoForum(dialogId)) {
            TLMethod_messages_readSavedHistory read = new TLMethod_messages_readSavedHistory();
            read.parent_peer = controller.getInputPeer(dialogId);
            read.peer = controller.getInputPeer(topicId);
            read.max_id = maxId;
            request = read;
        } else if (topicId != 0) {
            TLMethod_messages_readDiscussion read = new TLMethod_messages_readDiscussion();
            read.peer = controller.getInputPeer(dialogId);
            read.msg_id = (int) topicId;
            read.read_max_id = maxId;
            request = read;
        } else {
            TLGen_InputPeer peer = controller.getInputPeer(dialogId);
            request = AyuGhostRequests.history(peer, maxId);
        }
        synchronized (explicitReads) {
            explicitReads.put(request, account);
        }
        ConnectionsManager.getInstance(account).sendRequest(request, (response, error) -> {
            if (error == null && topicId == 0 && maxId > 0) acknowledged(account, dialogId, maxId);
            if (error == null && response instanceof TLGen_messages_AffectedMessages) {
                TLGen_messages_AffectedMessages result = (TLGen_messages_AffectedMessages) response;
                controller.processNewDifferenceParams(-1, result.pts, -1, result.pts_count);
            }
        });
    }
}
