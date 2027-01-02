/*
 * AyuGram forwarding, adapted from AyuGram in NagramXF.
 * Copyright @Radolyn, 2023. GNU GPL version 3 or later. See NOTICE.
 */
package com.radolyn.ayugram.forward;

import android.os.Bundle;
import android.os.SystemClock;

import com.radolyn.ayugram.AyuConfig;
import com.radolyn.ayugram.messages.AyuMessagesController;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.SendMessagesHelper;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.DispatchQueue;
import org.telegram.messenger.secretmedia.EncryptedFileInputStream;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.tlgen.*;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.DialogsActivity;
import org.telegram.ui.Components.AlertsCreator;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Collections;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.telegram.messenger.LocaleController.getString;

/** Explicit local-copy forwarding. Every new send runs through Telegram's standard send pipeline. */
public final class AyuForward implements NotificationCenter.NotificationCenterDelegate {
    public static final int OPTION_SEND_COPY = 9201;
    private static final DispatchQueue prepareQueue = new DispatchQueue("AyuForwardPrepare");
    private static final HashMap<String, AyuForward> active = new HashMap<>();
    private static final Map<SendMessagesHelper.SendMessageParams, AyuForward> pending =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final int[] events = {NotificationCenter.fileLoaded, NotificationCenter.fileLoadFailed,
            NotificationCenter.fileLoadProgressChanged, NotificationCenter.fileUploadProgressChanged,
            NotificationCenter.messageReceivedByServer, NotificationCenter.messageSendError, NotificationCenter.messagesDeleted};

    private final BaseFragment fragment;
    private final int account;
    private final long userId;
    private final long destination;
    private final long topicId;
    private final int scheduleDate;
    private final boolean notify;
    private final AyuForwardQueue<MessageObject> queue;
    private final AtomicBoolean stopped = new AtomicBoolean();
    private AlertDialog progress;
    private MessageObject outgoing;
    private int outgoingId;
    private String downloading;
    private boolean ownsDownload;
    private File upload;
    private String uploadTracking;
    private boolean preparing;
    private long lastActivity;
    private long lastProgress;
    private final Runnable watchdog = this::checkTimeout;

    private AyuForward(BaseFragment fragment, int account, Collection<MessageObject> messages,
                       long destination, long topicId, boolean notify, int scheduleDate) {
        this.fragment = fragment;
        this.account = account;
        userId = UserConfig.getInstance(account).getClientUserId();
        this.destination = destination;
        this.topicId = topicId;
        this.notify = notify;
        this.scheduleDate = scheduleDate;
        queue = new AyuForwardQueue<>(messages, this::next);
    }

    public static boolean canCopy(int account, MessageObject message) {
        return AyuConfig.forward(account) && message != null && message.currentAccount == account
                && message.messageOwner != null && !message.isRestrictedMessage
                && AyuForwardPayload.allowed(message.messageOwner, message.scheduled, DialogObject.isEncryptedDialog(message.getDialogId()))
                && !(message.hasSavedTranscription() && (message.hasMediaSpoilers() || message.isPaidSuggestedPostProtected()
                        || message.hasRevealedExtendedMedia()))
                && AyuForwardPayload.supported(message.messageOwner)
                && !AyuMessagesController.isDeleted(account, message.getDialogId(), message.getId())
                && !message.isSponsored() && !message.isSending() && !message.isSendError();
    }

    /** Shows the official destination selector after explaining attribution and media transfer. */
    public static void showPicker(ChatActivity source, Collection<MessageObject> messages) {
        if (source.getParentActivity() == null || DialogObject.isEncryptedDialog(source.getDialogId())
                || messages == null || messages.isEmpty()) return;
        int account = source.getCurrentAccount();
        ArrayList<MessageObject> selection = new ArrayList<>(messages);
        for (MessageObject message : selection) if (!canCopy(account, message)) return;
        source.showDialog(new AlertDialog.Builder(source.getParentActivity(), source.getResourceProvider())
                .setTitle(getString(R.string.AyuForwardAction))
                .setMessage(getString(R.string.AyuForwardConfirm))
                .setNegativeButton(getString(R.string.Cancel), null)
                .setPositiveButton(getString(R.string.Continue), (dialog, button) -> {
                    Bundle args = new Bundle();
                    args.putBoolean("onlySelect", true);
                    args.putBoolean("canSelectTopics", true);
                    args.putInt("dialogsType", DialogsActivity.DIALOGS_TYPE_DEFAULT);
                    args.putInt("messagesCount", selection.size());
                    DialogsActivity picker = new DialogsActivity(args);
                    picker.setCurrentAccount(account);
                    picker.setDelegate((selected, targets, comment, param, notify, date, repeat, topics) -> {
                        if (targets.size() != 1 || repeat != 0) return false;
                        long did = targets.get(0).dialogId;
                        if (MessagesController.getInstance(account).getSendPaidMessagesStars(did) > 0) {
                            showResult(source, getString(R.string.AyuForwardPaidDestination));
                            return false;
                        }
                        TLGen_Chat chat = did < 0 ? MessagesController.getInstance(account).getChat(-did) : null;
                        if (chat != null) {
                            for (MessageObject message : selection) {
                                int error = SendMessagesHelper.canSendMessageToChat(chat, message);
                                if (error != 0) { AlertsCreator.showSendMediaAlert(error, selected, null); return false; }
                            }
                        }
                        if (topics != null) topics.finishFragment();
                        selected.finishFragment();
                        AndroidUtilities.runOnUIThread(() -> start(source, account, selection, did,
                                targets.get(0).topicId, notify, date), 200);
                        return true;
                    });
                    source.presentFragment(picker);
                }).create());
    }

    private static void start(BaseFragment fragment, int account, Collection<MessageObject> messages,
                              long target, long topic, boolean notify, int scheduleDate) {
        if (!AyuConfig.forward(account) || fragment.getParentActivity() == null) return;
        String key = account + ":" + target;
        if (active.containsKey(key)) { showResult(fragment, getString(R.string.AyuForwardBusy)); return; }
        AyuForward job = new AyuForward(fragment, account, messages, target, topic, notify, scheduleDate);
        active.put(key, job);
        for (int event : events) NotificationCenter.getInstance(account).addObserver(job, event);
        job.progress = new AlertDialog.Builder(fragment.getParentActivity(), AlertDialog.ALERT_TYPE_LOADING,
                fragment.getResourceProvider()).setTitle(getString(R.string.AyuForwardAction))
                .setMessage(getString(R.string.AyuForwardPrepare))
                .setNegativeButton(getString(R.string.Cancel), (dialog, which) -> job.cancel())
                .setOnCancelListener(dialog -> job.cancel()).create();
        job.progress.setOnDismissListener(dialog -> { if (!job.stopped.get()) job.cancel(); });
        if (fragment.showDialog(job.progress) == null) { job.cancel(); return; }
        job.lastActivity = SystemClock.elapsedRealtime();
        AndroidUtilities.runOnUIThread(job.watchdog, 30_000);
        job.queue.start();
    }

    /** A single hook immediately after SendMessagesHelper creates the optimistic outgoing message. */
    public static boolean onCreated(int account, SendMessagesHelper.SendMessageParams params, MessageObject message) {
        // Keep only a weak reference to the transient params instance. A paid-message confirmation
        // may reenter sendMessage after cancellation. Official Retry creates fresh params and works.
        AyuForward job = pending.get(params);
        if (job == null) return true;
        if (job.account != account || !job.valid()) return false;
        job.outgoing = message;
        job.outgoingId = message.getId();
        job.touch();
        return true;
    }

    private boolean valid() {
        return !stopped.get() && AyuConfig.forward(account)
                && UserConfig.getInstance(account).getClientUserId() == userId;
    }

    private void next(MessageObject source) {
        if (!valid()) { cancel(); return; }
        if (MessagesController.getInstance(account).getSendPaidMessagesStars(destination) > 0) { fail(); return; }
        if (!canCopy(account, source)) { fail(); return; }
        outgoing = null;
        outgoingId = 0;
        downloading = null;
        ownsDownload = false;
        File file = sourceFile(source);
        if (hasFileMedia(source) && file == null) {
            FileLoader loader = FileLoader.getInstance(account);
            TLRPC.Document document = document(source);
            TLRPC.Photo photo = photo(source);
            if (document != null) {
                downloading = FileLoader.getAttachFileName(document);
                ownsDownload = !loader.isLoadingFile(downloading);
                loader.loadFile(document, source, FileLoader.PRIORITY_NORMAL, 0);
            } else if (photo != null) {
                TLRPC.PhotoSize size = FileLoader.getClosestPhotoSizeWithSize(photo.sizes, AndroidUtilities.getPhotoSize(true));
                if (size == null) { fail(); return; }
                downloading = FileLoader.getAttachFileName(size);
                ownsDownload = !loader.isLoadingFile(downloading);
                loader.loadFile(ImageLocation.getForPhoto(size, photo), source, null, FileLoader.PRIORITY_NORMAL, 0);
            } else { fail(); return; }
            update(R.string.AyuForwardDownload, 0);
        } else {
            prepare(source, file);
        }
    }

    private static boolean hasFileMedia(MessageObject source) {
        return document(source) != null || photo(source) != null;
    }

    private static TLRPC.Document document(MessageObject source) {
        TLRPC.MessageMedia media = MessageObject.getMedia(source.messageOwner);
        return media instanceof TLRPC.TL_messageMediaDocument ? media.document : null;
    }

    private static TLRPC.Photo photo(MessageObject source) {
        TLRPC.MessageMedia media = MessageObject.getMedia(source.messageOwner);
        return media instanceof TLRPC.TL_messageMediaPhoto ? media.photo : null;
    }

    private File sourceFile(MessageObject source) {
        String path = source.messageOwner.attachPath;
        if (path != null && !path.isEmpty()) {
            File file = new File(path);
            if (file.isFile()) return file;
        }
        FileLoader loader = FileLoader.getInstance(account);
        for (boolean cache : new boolean[] {false, true}) {
            File file = loader.getPathToMessage(source.messageOwner, cache, false);
            if (file.isFile()) return file;
            File encrypted = new File(file.getPath() + ".enc");
            if (encrypted.isFile()) return encrypted;
        }
        return null;
    }

    private void prepare(MessageObject source, File input) {
        preparing = true;
        update(R.string.AyuForwardPrepare, 0);
        prepareQueue.postRunnable(() -> {
            File prepared = null;
            try {
                if (input != null) {
                    prepared = File.createTempFile("ayu-forward-", ".media", FileLoader.getInternalCacheDir());
                    InputStream stream = input.getName().endsWith(".enc")
                            ? new EncryptedFileInputStream(input, new File(FileLoader.getInternalCacheDir(), input.getName() + ".key"))
                            : new FileInputStream(input);
                    long size = input.length();
                    AyuForwardFiles.copy(stream, prepared, stopped::get, bytes -> {
                        long now = SystemClock.elapsedRealtime();
                        if (now - lastProgress < 200) return;
                        lastProgress = now;
                        AndroidUtilities.runOnUIThread(() -> update(R.string.AyuForwardPrepare,
                                size == 0 ? 0 : (int) Math.min(100, bytes * 100 / size)));
                    });
                }
                SendMessagesHelper.SendMessageParams params = params(source, prepared);
                File local = prepared;
                AndroidUtilities.runOnUIThread(() -> {
                    preparing = false;
                    if (!valid()) { if (local != null) local.delete(); cancel(); return; }
                    upload = local;
                    if (MessagesController.getInstance(account).getSendPaidMessagesStars(destination) > 0) { fail(); return; }
                    if (params == null || !canCopy(account, source)) { fail(); return; }
                    uploadTracking = local == null ? null : local.getPath();
                    if (params.photo != null && !params.photo.sizes.isEmpty()) {
                        TLRPC.PhotoSize size = params.photo.sizes.get(params.photo.sizes.size() - 1);
                        uploadTracking = FileLoader.getDirectory(FileLoader.MEDIA_DIR_CACHE) + "/"
                                + size.location.volume_id + "_" + size.location.local_id + ".jpg";
                    }
                    pending.put(params, this);
                    update(R.string.AyuForwardUpload, 0);
                    SendMessagesHelper.getInstance(account).sendMessage(params);
                });
            } catch (Exception error) {
                if (prepared != null) prepared.delete();
                AndroidUtilities.runOnUIThread(() -> { preparing = false; if (!stopped.get()) fail(); });
            }
        });
    }

    private SendMessagesHelper.SendMessageParams params(MessageObject source, File file) {
        SendMessagesHelper.SendMessageParams params = new SendMessagesHelper.SendMessageParams();
        params.peer = destination;
        params.notify = notify;
        params.scheduleDate = scheduleDate;
        params.message = source.messageOwner.message;
        params.entities = source.messageOwner.entities == null ? null : new ArrayList<>(source.messageOwner.entities);
        params.searchLinks = false;
        params.hasMediaSpoilers = source.hasMediaSpoilers();
        params.invert_media = source.messageOwner.invert_media;
        if (topicId != 0) {
            TLRPC.TL_message top = new TLRPC.TL_message();
            top.id = (int) topicId;
            top.peer_id = MessagesController.getInstance(account).getPeer(destination);
            top.message = "";
            top.dialog_id = destination;
            MessageObject reply = new MessageObject(account, top, false, false);
            reply.isTopicMainMessage = true;
            params.replyToMsg = reply;
            params.replyToTopMsg = reply;
        }
        TLRPC.Document document = document(source);
        TLRPC.Photo photo = photo(source);
        if (document != null && file != null) {
            params.document = AyuForwardPayload.document(document, file,
                    ConnectionsManager.getInstance(account).getCurrentTime());
            params.path = file.getAbsolutePath();
            params.caption = params.message;
            params.message = null;
            if (source.hasSavedTranscription()) AyuForwardPayload.copyTranscription(source.messageOwner, params);
        } else if (photo != null && file != null) {
            params.photo = SendMessagesHelper.getInstance(account).generatePhotoSizes(file.getAbsolutePath(), null);
            if (params.photo == null) return null;
            params.path = file.getAbsolutePath();
            params.caption = params.message;
            params.message = null;
        } else {
            TLRPC.MessageMedia media = MessageObject.getMedia(source.messageOwner);
            if (media instanceof TLRPC.TL_messageMediaContact) {
                TLGen_User_user user = new TLGen_User_user();
                user.id = media.user_id;
                user.phone = media.phone_number;
                user.first_name = media.first_name;
                user.last_name = media.last_name;
                if (media.vcard != null && !media.vcard.isEmpty()) {
                    TLGen_RestrictionReason reason = new TLGen_RestrictionReason();
                    reason.text = media.vcard;
                    reason.platform = "";
                    reason.reason = "";
                    user.restriction_reason.add(reason);
                }
                params.user = user;
                params.message = null;
            } else if (media instanceof TLRPC.TL_messageMediaGeo || media instanceof TLRPC.TL_messageMediaVenue) {
                params.location = media;
                params.message = null;
            } else if (media != null && !(media instanceof TLRPC.TL_messageMediaEmpty)
                    && !(media instanceof TLRPC.TL_messageMediaWebPage)) {
                return null;
            } else if (params.message == null || params.message.isEmpty()) return null;
        }
        return params;
    }

    @Override public void didReceivedNotification(int id, int account, Object... args) {
        if (account != this.account || !valid()) { cancel(); return; }
        if (id == NotificationCenter.fileLoaded && downloading != null && downloading.equals(args[0])) {
            downloading = null;
            ownsDownload = false;
            MessageObject source = queue.current();
            File file = sourceFile(source);
            if (file == null && args.length > 1 && args[1] instanceof File) file = (File) args[1];
            if (file == null) fail(); else prepare(source, file);
        } else if (id == NotificationCenter.fileLoadFailed && downloading != null && downloading.equals(args[0])) {
            fail();
        } else if (id == NotificationCenter.fileLoadProgressChanged && downloading != null && downloading.equals(args[0])) {
            update(R.string.AyuForwardDownload, percentage(args));
        } else if (id == NotificationCenter.fileUploadProgressChanged && uploadTracking != null && uploadTracking.equals(args[0])) {
            update(R.string.AyuForwardUpload, percentage(args));
        } else if (outgoing != null && ((id == NotificationCenter.messageReceivedByServer && outgoingId == (Integer) args[0])
                || (id == NotificationCenter.messageSendError && outgoingId == (Integer) args[0])
                // The server accepted a video and moved it to scheduled until it is processed.
                || (id == NotificationCenter.messagesDeleted && args.length > 4 && (Boolean) args[4]
                        && ((ArrayList<?>) args[0]).contains(outgoingId)))) {
            if (id == NotificationCenter.messageSendError) { fail(); return; }
            MessageObject completed = queue.current();
            outgoing = null;
            deleteUpload();
            queue.complete(completed);
            if (queue.finished()) finish(R.string.AyuForwardDone);
        }
    }

    private static int percentage(Object[] args) {
        long done = (Long) args[1], total = (Long) args[2];
        return total <= 0 ? 0 : (int) Math.max(0, Math.min(100, done * 100 / total));
    }

    private void touch() { lastActivity = SystemClock.elapsedRealtime(); }

    private void update(int stage, int percent) {
        if (stopped.get()) return;
        touch();
        if (progress != null) {
            progress.setMessage(getString(stage) + "\n" + LocaleController.formatString(R.string.AyuForwardProgress,
                    queue.completed(), queue.total(), percent));
            progress.setProgress((queue.completed() * 100 + percent) / queue.total());
        }
    }

    private void checkTimeout() {
        if (!valid()) { cancel(); return; }
        if (SystemClock.elapsedRealtime() - lastActivity > 300_000) { fail(); return; }
        AndroidUtilities.runOnUIThread(watchdog, 30_000);
    }

    private void cancel() {
        if (stopped.get()) return;
        queue.cancel();
        finish(R.string.AyuForwardCancelled);
    }

    private void fail() {
        if (stopped.get()) return;
        queue.fail(queue.current());
        finish(R.string.AyuForwardFailed);
    }

    private void finish(int message) {
        if (!stopped.compareAndSet(false, true)) return;
        AndroidUtilities.cancelRunOnUIThread(watchdog);
        for (int event : events) NotificationCenter.getInstance(account).removeObserver(this, event);
        active.remove(account + ":" + destination);
        if (outgoing != null && message != R.string.AyuForwardDone) SendMessagesHelper.getInstance(account).cancelSendingMessage(outgoing);
        if (downloading != null && ownsDownload) FileLoader.getInstance(account).cancelLoadFile(downloading);
        if (!preparing) deleteUpload();
        if (progress != null) progress.dismiss();
        showResult(fragment, LocaleController.formatString(message, queue.completed(), queue.total()));
    }

    private void deleteUpload() { if (upload != null) { upload.delete(); upload = null; } uploadTracking = null; }

    private static void showResult(BaseFragment fragment, String message) {
        if (fragment.getParentActivity() != null) fragment.showDialog(new AlertDialog.Builder(fragment.getParentActivity(),
                fragment.getResourceProvider()).setTitle(getString(R.string.AyuForward)).setMessage(message)
                .setPositiveButton(getString(R.string.OK), null).create());
    }
}
