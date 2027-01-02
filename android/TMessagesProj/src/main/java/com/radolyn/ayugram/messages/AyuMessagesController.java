/*
 * This is the source code of AyuGram for Android.
 * Copyright @Radolyn, 2023
 * Message archival adapted for the official Telegram client.
 * Licensed under GNU GPL version 3 or later.
 */
package com.radolyn.ayugram.messages;

import android.os.Looper;
import android.system.Os;

import com.radolyn.ayugram.ghost.AyuExclusions;
import com.radolyn.ayugram.database.AyuDatabase;
import com.radolyn.ayugram.database.AyuMediaOwnership;
import com.radolyn.ayugram.database.MediaOwnershipDao;
import com.radolyn.ayugram.database.MessageSnapshot;
import com.radolyn.ayugram.database.MessageSnapshotDao;
import com.radolyn.ayugram.media.AyuMediaStore;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.secretmedia.EncryptedFileInputStream;
import org.telegram.tgnet.SerializedData;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.tlgen.*;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Set;
import java.util.Collection;
import java.util.HashSet;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

public final class AyuMessagesController {
    private static final ExecutorService queue = Executors.newSingleThreadExecutor(r -> new Thread(r, "AyuHistory"));
    private static final ExecutorService mediaQueue = Executors.newSingleThreadExecutor(r -> new Thread(r, "AyuMedia"));
    private static final AyuMediaStore mediaStore = new AyuMediaStore();
    // Writers serialize with purge, but the main thread only takes the short media/index lock.
    private static final Object databaseWriter = new Object();
    private static final Set<MessageSnapshot> pendingSnapshots = ConcurrentHashMap.newKeySet();
    private static final AtomicLong archiveSequence = new AtomicLong();
    private static final Map<MessageSnapshot, Set<String>> pendingMedia = new HashMap<>();
    private static final Map<String, Integer> pendingMediaCounts = new HashMap<>();
    private static final ConcurrentHashMap<Long, Long> accountGeneration = new ConcurrentHashMap<>();
    private static final List<PurgeScope> purgeScopes = new CopyOnWriteArrayList<>();

    private static final class PurgeScope {
        final long userId, dialogId;
        final Set<Integer> ids;
        volatile boolean pending = true;
        boolean hadPending;
        PurgeScope(long userId, long dialogId, Collection<Integer> ids) {
            this.userId = userId;
            this.dialogId = dialogId;
            this.ids = ids == null ? null : new HashSet<>(ids);
        }
        boolean contains(long user, long dialog, int message) {
            return userId == user && (dialogId == 0 || dialogId == dialog) && (ids == null || ids.contains(message));
        }
    }

    private static boolean isPurging(long userId, long dialogId, int messageId) {
        for (PurgeScope scope : purgeScopes) if (scope.pending && scope.contains(userId, dialogId, messageId)) return true;
        return false;
    }

    private static final Set<AyuMessageKey> deletedIds = ConcurrentHashMap.newKeySet();
    private static final Set<AyuMessageKey> revisionIds = ConcurrentHashMap.newKeySet();
    private static final ConcurrentHashMap<Long, ConcurrentHashMap<String, File>> attachmentIndex = new ConcurrentHashMap<>();

    private AyuMessagesController() {}

    private static AyuMessageKey key(long userId, long dialogId, int messageId) {
        return new AyuMessageKey(userId, dialogId, messageId);
    }

    public static boolean isDeleted(int account, long dialogId, int messageId) {
        long userId = UserConfig.getInstance(account).getClientUserId();
        return !isPurging(userId, dialogId, messageId) && deletedIds.contains(key(userId, dialogId, messageId));
    }

    public static boolean hasHistory(int account, long dialogId, int messageId) {
        long userId = UserConfig.getInstance(account).getClientUserId();
        return !isPurging(userId, dialogId, messageId) && revisionIds.contains(key(userId, dialogId, messageId));
    }

    public static synchronized void saveDeletedVisible(int account, MessageObject message) {
        if (message == null || !AyuExclusions.saveDeleted(account, message.getDialogId())) return;
        long userId = UserConfig.getInstance(account).getClientUserId();
        long dialogId = message.getDialogId();
        deletedIds.add(key(userId, dialogId, message.getId()));
        // Capture the TL object now. The displayed message may be replaced before this task runs.
        MessageSnapshot snapshot = snapshot(account, userId, dialogId, message.messageOwner, 0);
        if (snapshot != null) {
            registerPending(snapshot);
            captureMedia(account, snapshot);
            queue.execute(() -> persist(account, snapshot, true));
        }
    }

    /** Called on Telegram's storage queue before the original row and files are removed. */
    public static void saveDeletedSync(int account, long dialogId, TLRPC.Message message) {
        if (!AyuExclusions.saveDeleted(account, dialogId)) return;
        MessageSnapshot snapshot = snapshot(account, UserConfig.getInstance(account).getClientUserId(), dialogId, message, 0);
        if (snapshot != null) persist(account, snapshot, false);
    }

    /** Called before the cached version is overwritten by a server edit. */
    public static void saveRevisionSync(int account, long dialogId, TLRPC.Message oldMessage, TLRPC.Message newMessage) {
        if (!AyuExclusions.saveHistory(account, dialogId) || !shouldSaveEdit(oldMessage, newMessage)) return;
        MessageSnapshot snapshot = snapshot(account, UserConfig.getInstance(account).getClientUserId(), dialogId, oldMessage, 1);
        if (snapshot != null) persist(account, snapshot, false);
    }

    public static boolean shouldSaveEdit(TLRPC.Message oldMessage, TLRPC.Message newMessage) {
        try {
            if (oldMessage == null || newMessage == null) return false;
            // The same row is also rewritten when only its link preview has loaded or changed, for example its view counter.
            boolean preview = oldMessage.edit_date != newMessage.edit_date;
            return !Arrays.equals(content(oldMessage, preview), content(newMessage, preview));
        } catch (Exception e) {
            FileLog.e(e);
            return false;
        }
    }

    private static byte[] content(TLRPC.Message message, boolean preview) {
        SerializedData data = new SerializedData();
        try {
            data.writeString(message.message == null ? "" : message.message);
            boolean link = !preview && message.media instanceof TLRPC.TL_messageMediaWebPage;
            data.writeInt64(link || MessageObject.getPhoto(message) == null ? 0 : MessageObject.getPhoto(message).id);
            data.writeInt64(link || MessageObject.getDocument(message) == null ? 0 : MessageObject.getDocument(message).id);
            if (message.entities != null) {
                for (TLRPC.MessageEntity entity : message.entities) entity.serializeToStream(data);
            }
            if (link) data.writeInt32(TLRPC.TL_messageMediaWebPage.constructor);
            else if (MessageObject.getPhoto(message) == null && MessageObject.getDocument(message) == null && message.media != null) message.media.serializeToStream(data);
            if (message.reply_markup != null) message.reply_markup.serializeToStream(data);
            if (message.rich_message != null) message.rich_message.serializeToStream(data);
            return data.toByteArray();
        } finally {
            data.cleanup();
        }
    }

    private static MessageSnapshot snapshot(int account, long userId, long dialogId, TLRPC.Message message, int kind) {
        if (userId == 0 || message == null || message instanceof TLRPC.TL_messageEmpty) return null;
        SerializedData data = new SerializedData();
        try {
            MessageSnapshot result = new MessageSnapshot();
            result.userId = userId;
            result.dialogId = dialogId;
            result.messageId = message.id;
            result.kind = kind;
            result.topicId = MessageObject.getTopicId(account, message, forumFlags(account, dialogId));
            result.threadId = message.reply_to == null ? 0 : message.reply_to.reply_to_top_id != 0 ? message.reply_to.reply_to_top_id : message.reply_to.reply_to_msg_id;
            result.date = message.date;
            result.editDate = message.edit_date;
            result.savedAt = System.currentTimeMillis();
            message.serializeToStream(data);
            result.data = data.toByteArray();
            result.attachmentPath = message.attachPath;
            result.version = kind == 0 ? "" : message.edit_date + "-" + hex(MessageDigest.getInstance("SHA-256").digest(content(message, true)));
            return result;
        } catch (Exception e) {
            FileLog.e(e);
            return null;
        } finally {
            data.cleanup();
        }
    }

    private static void registerPending(MessageSnapshot snapshot) {
        pendingSnapshots.add(snapshot);
        Set<String> names = AyuMediaOwnership.names(snapshot, archiveRoot());
        pendingMedia.put(snapshot, names);
        for (String name : names) pendingMediaCounts.merge(mediaKey(snapshot.userId, name), 1, Integer::sum);
    }

    private static void persist(int account, MessageSnapshot snapshot, boolean pending) {
        synchronized (databaseWriter) {
            Set<String> names;
            synchronized (AyuMessagesController.class) {
                if (pending && !pendingSnapshots.contains(snapshot)) return;
                if (!pending) registerPending(snapshot);
                names = pendingMedia.get(snapshot);
            }
            try {
                boolean inserted = AyuDatabase.getInstance().storeSnapshot(snapshot, names);
                synchronized (AyuMessagesController.class) {
                    // A purge registered during the write will delete the row after this writer.
                    if (!pendingSnapshots.contains(snapshot)) return;
                    if (inserted) {
                        AyuArchiveBudget.inserted(snapshot);
                        // An evicted file is worth saving again for a new message. The limit is checked after it.
                        for (String name : names) AyuArchiveBudget.allow(snapshot.userId, name);
                    }
                    (snapshot.kind == 0 ? deletedIds : revisionIds).add(key(snapshot.userId, snapshot.dialogId, snapshot.messageId));
                    captureMedia(account, snapshot);
                }
            } catch (Exception e) {
                FileLog.e(e);
            } finally {
                synchronized (AyuMessagesController.class) { removePending(snapshot); }
                checkArchiveLimit(snapshot.userId);
            }
        }
    }

    private static File archiveRoot() {
        return new File(ApplicationLoader.applicationContext.getFilesDir(), "ayu-attachments");
    }

    private static String mediaKey(long userId, String name) { return userId + "\u0000" + name; }

    private static Set<String> removePending(MessageSnapshot snapshot) {
        pendingSnapshots.remove(snapshot);
        Set<String> names = pendingMedia.remove(snapshot);
        if (names == null) return java.util.Collections.emptySet();
        for (String name : names) {
            String key = mediaKey(snapshot.userId, name);
            pendingMediaCounts.computeIfPresent(key, (ignored, count) -> count <= 1 ? null : count - 1);
        }
        return names;
    }

    private static boolean ownsMedia(long userId, String name) {
        return pendingMediaCounts.containsKey(mediaKey(userId, name))
                || pendingMediaCounts.containsKey(mediaKey(userId, AyuMediaOwnership.UNKNOWN))
                || AyuDatabase.getInstance().mediaOwnership().hasOwner(userId, name);
    }

    private static synchronized void captureMedia(int account, MessageSnapshot snapshot) {
        try {
            TLRPC.Message message = restore(snapshot);
            if (message != null && snapshot.userId == UserConfig.getInstance(account).getClientUserId()) {
                preserveMedia(account, snapshot.userId, message);
                ArchivePolicy.fetch(account, snapshot.userId, message);
            }
        } catch (Exception e) { FileLog.e(e); }
    }

    /** Registers removal immediately so a concurrent storage read cannot inject those rows again. */
    public static void purge(int account, long dialogId, Collection<Integer> ids, Runnable done) {
        long userId = UserConfig.getInstance(account).getClientUserId();
        if (userId == 0 || ids != null && ids.isEmpty()) {
            if (done != null) AndroidUtilities.runOnUIThread(done);
            return;
        }
        PurgeScope scope;
        HashSet<String> candidates = new HashSet<>();
        synchronized (AyuMessagesController.class) {
            scope = new PurgeScope(userId, dialogId, ids);
            accountGeneration.put(userId, archiveSequence.incrementAndGet());
            for (MessageSnapshot row : new ArrayList<>(pendingSnapshots)) {
                if (scope.contains(row.userId, row.dialogId, row.messageId)) {
                    scope.hadPending = true;
                    candidates.addAll(removePending(row));
                }
            }
            purgeScopes.add(scope);
            deletedIds.removeIf(key -> scope.contains(key.userId, key.dialogId, key.messageId));
            revisionIds.removeIf(key -> scope.contains(key.userId, key.dialogId, key.messageId));
        }
        queue.execute(() -> {
            try {
                int[] removed = {0};
                boolean pending = scope.hadPending;
                synchronized (databaseWriter) {
                    for (MessageSnapshot row : pendingSnapshots) {
                        if (scope.contains(row.userId, row.dialogId, row.messageId)) { pending = true; break; }
                    }
                    AyuDatabase database = AyuDatabase.getInstance();
                    MessageSnapshotDao dao = database.messages();
                    database.runInTransaction(() -> {
                        if (scope.ids != null) {
                            ArrayList<Integer> selected = new ArrayList<>(scope.ids);
                            // Remain below SQLite's parameter limit even for large multi-selects.
                            for (int from = 0; from < selected.size(); from += 800) {
                                List<Integer> batch = selected.subList(from, Math.min(from + 800, selected.size()));
                                candidates.addAll(database.mediaOwnership().messageNames(userId, dialogId, batch));
                                removed[0] += dao.removeMessages(userId, dialogId, batch);
                            }
                        } else if (dialogId != 0) {
                            candidates.addAll(database.mediaOwnership().dialogNames(userId, dialogId));
                            removed[0] = dao.removeDialog(userId, dialogId);
                        } else {
                            removed[0] = dao.removeAccount(userId);
                        }
                    });
                    synchronized (AyuMessagesController.class) {
                        if (removed[0] != 0) AyuArchiveBudget.purged();
                    }
                }
                // A normal local deletion with no archived rows should not scan the archive.
                if (dialogId == 0 && scope.ids == null) cleanupMedia(userId);
                else if (removed[0] != 0 || pending) cleanupMedia(userId, candidates);
            } catch (Exception e) { FileLog.e(e); }
            finally {
                scope.pending = false;
                purgeScopes.remove(scope);
                if (done != null) AndroidUtilities.runOnUIThread(done);
            }
        });
    }

    /** Only the names belonging to the deleted rows need to be reconsidered. */
    private static synchronized void cleanupMedia(long userId, Collection<String> candidates) {
        Collection<String> names = candidates.contains(AyuMediaOwnership.UNKNOWN)
                ? new ArrayList<>(attachmentsByName(userId).keySet()) : candidates;
        for (String name : names) {
            if (name.equals(AyuMediaOwnership.UNKNOWN) || ownsMedia(userId, name)) continue;
            if (unlink(userId, name)) AyuArchiveBudget.allow(userId, name);
        }
    }

    /** Explicit whole-account maintenance can also remove unindexed crash leftovers. */
    private static void cleanupMedia(long userId) {
        Set<String> names = new HashSet<>(attachmentsByName(userId).keySet());
        for (String key : AyuArchiveBudget.prefs(userId).getAll().keySet()) {
            if (key.startsWith("skip:")) names.add(key.substring(5));
        }
        cleanupMedia(userId, names);
        File folder = attachments(userId);
        if (AyuArchivePath.safeDirectory(ApplicationLoader.applicationContext.getFilesDir(), folder)) {
            mediaStore.pruneTemporaryFiles(folder);
        }
    }

    private static boolean unlink(long userId, String name) {
        File folder = attachments(userId);
        File file = new File(folder, name);
        if (!validName(name) || !AyuArchiveBudget.safe(folder, file)) return false;
        mediaStore.cancel(file);
        if (file.exists() && (!file.isFile() || !file.delete())) return false;
        attachmentsByName(userId).remove(name);
        AyuArchiveBudget.removed(userId, name);
        return true;
    }

    private static final Set<Long> scheduled = ConcurrentHashMap.newKeySet();

    /** Coalesce a burst of links and snapshots. No directory walk on the publishing thread. */
    public static void checkArchiveLimit(long userId) {
        if (userId == 0 || !scheduled.add(userId)) return;
        queue.execute(() -> {
            scheduled.remove(userId);
            try {
                long limit = AyuArchiveBudget.limit(userId);
                if (limit > 0) trim(userId, limit, false);
            } catch (Exception e) { FileLog.e(e); }
        });
    }

    private static AyuArchiveLimit ledger(long userId) {
        return AyuArchiveBudget.ledger(userId, attachments(userId), attachmentsByName(userId).values());
    }

    /** Preview and commit use the same policy. Re-plan after confirmation under the purge/capture lock. */
    private static synchronized long trim(long userId, long limit, boolean preview) {
        if (limit <= 0) return -1;
        AyuArchiveLimit files = ledger(userId);
        long database = AyuArchiveBudget.databaseBytes(userId);
        if (files.bytes() + database <= limit) return -1;
        if (files.bytes() == 0 || pendingMediaCounts.containsKey(mediaKey(userId, AyuMediaOwnership.UNKNOWN))) return 0;
        Map<String, Long> newest = new HashMap<>();
        for (MediaOwnershipDao.ArchiveTime owner : AyuDatabase.getInstance().mediaOwnership().archiveTimes(userId)) {
            newest.put(owner.fileName, owner.savedAt);
        }
        List<String> plan = files.plan(database, limit, newest, name ->
                pendingMediaCounts.containsKey(mediaKey(userId, name))
                        || mediaStore.isPending(new File(attachments(userId), name)));
        long freed = files.freed(plan);
        if (preview || plan.isEmpty()) return freed;

        // Persist the suppression before unlink, including across a crash between the two operations.
        android.content.SharedPreferences prefs = AyuArchiveBudget.prefs(userId);
        android.content.SharedPreferences.Editor marks = prefs.edit();
        for (String name : plan) {
            if (newest.containsKey(name) || newest.containsKey(AyuMediaOwnership.UNKNOWN)) marks.putBoolean("skip:" + name, true);
        }
        if (!marks.commit()) return 0;
        for (String name : plan) {
            if (!unlink(userId, name)) prefs.edit().remove("skip:" + name).apply();
        }
        return freed;
    }

    public static long archiveLimit(int account) {
        return AyuArchiveBudget.limit(UserConfig.getInstance(account).getClientUserId());
    }

    public static void previewLimit(int account, long bytes, Consumer<Long> done) {
        long userId = UserConfig.getInstance(account).getClientUserId();
        queue.execute(() -> {
            try {
                long old = AyuArchiveBudget.limit(userId);
                long freed = old > 0 && bytes >= old ? -1 : trim(userId, bytes, true);
                AndroidUtilities.runOnUIThread(() -> {
                    if (UserConfig.getInstance(account).getClientUserId() == userId) done.accept(freed);
                });
            } catch (Exception e) { FileLog.e(e); }
        });
    }

    public static void setArchiveLimit(int account, long bytes, Runnable done) {
        long userId = UserConfig.getInstance(account).getClientUserId();
        if (userId == 0 || bytes < 0) return;
        queue.execute(() -> {
            try {
                if (UserConfig.getInstance(account).getClientUserId() != userId) return;
                if (AyuArchiveBudget.prefs(userId).edit().putLong("limit", bytes).commit()) trim(userId, bytes, false);
            } catch (Exception e) { FileLog.e(e); }
            finally { if (done != null) AndroidUtilities.runOnUIThread(done); }
        });
    }

    /** Published attachments plus this account's proportional share of Room and its journals. */
    public static void archiveSize(int account, Consumer<Long> done) {
        if (done == null) return;
        long userId = UserConfig.getInstance(account).getClientUserId();
        queue.execute(() -> {
            try {
                long bytes;
                synchronized (AyuMessagesController.class) {
                    bytes = ledger(userId).bytes() + AyuArchiveBudget.databaseBytes(userId);
                }
                AndroidUtilities.runOnUIThread(() -> done.accept(bytes));
            } catch (Exception e) { FileLog.e(e); }
        });
    }

    private static TLRPC.Message restore(MessageSnapshot snapshot) {
        SerializedData data = new SerializedData(snapshot.data);
        try {
            TLRPC.Message message = TLRPC.Message.TLdeserialize(data, data.readInt32(true), true);
            message.readAttachPath(data, snapshot.userId);
            message.dialog_id = snapshot.dialogId;
            message.id = snapshot.messageId;
            message.attachPath = snapshot.attachmentPath == null ? "" : snapshot.attachmentPath;
            String fileName = MessageObject.getFileName(message);
            File archived = getSavedAttachmentForUser(snapshot.userId, fileName);
            if (archived == null && AyuArchiveBudget.skipped(snapshot.userId, fileName)) {
                // Display only. The serialized snapshot, its caption and ownership remain intact.
                message.attachPath = "";
                message.media = new TLRPC.TL_messageMediaEmpty();
                message.grouped_id = 0;
                message.flags &= ~(512 | 131072);
                if (message.message == null || message.message.isEmpty()) {
                    message.message = org.telegram.messenger.LocaleController.getString(org.telegram.messenger.R.string.AyuMissingAttachment);
                }
            }
            if (archived != null) message.attachPath = archived.getAbsolutePath();
            message.unread = false;
            message.media_unread = false;
            message.ttl = 0;
            message.ttl_period = 0;
            if (message.media instanceof TLRPC.TL_messageMediaPhoto || message.media instanceof TLRPC.TL_messageMediaDocument) {
                message.media.ttl_seconds = 0;
                message.media.flags &= ~4;
            }
            return message;
        } catch (Exception e) {
            FileLog.e(e);
            return null;
        } finally {
            data.cleanup();
        }
    }

    public static void search(int account, long dialog, long sender, long from, long until, String text,
            int offset, int limit, java.util.function.BiConsumer<ArrayList<MessageObject>, Integer> callback) {
        long userId = UserConfig.getInstance(account).getClientUserId();
        long generation = accountGeneration.getOrDefault(userId, 0L);
        queue.execute(() -> {
            ArrayList<TLRPC.Message> result = new ArrayList<>();
            int count = 0;
            try {
                var rows = AyuDatabase.getInstance().messages().search(userId, dialog, sender, from, until,
                        text.toLowerCase(java.util.Locale.ROOT), limit, offset);
                count = rows.size();
                for (MessageSnapshot row : rows) {
                    if (isPurging(userId, row.dialogId, row.messageId)) continue;
                    TLRPC.Message message = restore(row);
                    if (message != null) result.add(message);
                }
            } catch (Exception e) { FileLog.e(e); }
            int scanned = count;
            deliver(account, userId, generation, result, visible -> callback.accept(visible,
                    UserConfig.getInstance(account).getClientUserId() == userId
                            && accountGeneration.getOrDefault(userId, 0L) == generation ? scanned : 0));
        });
    }

    public static void loadRevisions(int account, long dialogId, int messageId, Consumer<ArrayList<MessageObject>> callback) {
        long userId = UserConfig.getInstance(account).getClientUserId();
        long generation = accountGeneration.getOrDefault(userId, 0L);
        queue.execute(() -> {
            ArrayList<TLRPC.Message> result = new ArrayList<>();
            try {
                for (MessageSnapshot row : AyuDatabase.getInstance().messages().revisions(userId, dialogId, messageId)) {
                    if (accountGeneration.getOrDefault(userId, 0L) != generation || isPurging(userId, row.dialogId, row.messageId)) continue;
                    TLRPC.Message message = restore(row);
                    if (message != null) result.add(message);
                }
            } catch (Exception e) { FileLog.e(e); }
            deliver(account, userId, generation, result, callback);
        });
    }

    public static void loadDeleted(int account, long dialogId, long topicId, int offset, int limit, Consumer<ArrayList<MessageObject>> callback) {
        long userId = UserConfig.getInstance(account).getClientUserId();
        long generation = accountGeneration.getOrDefault(userId, 0L);
        queue.execute(() -> {
            ArrayList<TLRPC.Message> result = new ArrayList<>();
            try {
                for (MessageSnapshot row : AyuDatabase.getInstance().messages().deleted(userId, dialogId, topicId, Math.max(0, offset), Math.max(1, Math.min(80, limit)))) {
                    if (accountGeneration.getOrDefault(userId, 0L) != generation || isPurging(userId, row.dialogId, row.messageId)) continue;
                    TLRPC.Message message = restore(row);
                    if (message != null) {
                        deletedIds.add(key(userId, dialogId, message.id));
                        result.add(message);
                    }
                }
            } catch (Exception e) { FileLog.e(e); }
            deliver(account, userId, generation, result, callback);
        });
    }

    private static void deliver(int account, long userId, long generation, ArrayList<TLRPC.Message> messages,
            Consumer<ArrayList<MessageObject>> callback) {
        DisplayPage page = new DisplayPage(messages);
        if (UserConfig.getInstance(account).getClientUserId() == userId) loadPeers(account, page);
        AndroidUtilities.runOnUIThread(() -> {
            ArrayList<MessageObject> result = new ArrayList<>();
            if (UserConfig.getInstance(account).getClientUserId() == userId && accountGeneration.getOrDefault(userId, 0L) == generation) {
                MessagesController controller = MessagesController.getInstance(account);
                controller.putUsers(page.users, true);
                controller.putChats(page.chats, true);
                for (TLRPC.Message message : messages) if (!com.radolyn.ayugram.lock.ChatLocks.closed(account, MessageObject.getDialogId(message))) result.add(new MessageObject(account, message, true, true));
            }
            callback.accept(result);
        });
    }

    public static final class DisplayPage {
        public final ArrayList<TLRPC.Message> messages;
        public final ArrayList<TLGen_User> users = new ArrayList<>();
        public final ArrayList<TLGen_Chat> chats = new ArrayList<>();
        public boolean hasMore;
        public DisplayPage(ArrayList<TLRPC.Message> messages) { this.messages = messages; }
    }

    /** Produces a separate display list, without writing archived messages into Telegram's cache. */
    public static DisplayPage mergeDeleted(int account, long dialogId, long topicId, long threadId,
            ArrayList<TLRPC.Message> live, int loadType, int anchor, int count, boolean isCache) {
        ArrayList<TLRPC.Message> result = new ArrayList<>(live);
        DisplayPage display = new DisplayPage(result);
        if (Looper.myLooper() == Looper.getMainLooper()) return display;
        long userId = UserConfig.getInstance(account).getClientUserId();
        long generation = accountGeneration.getOrDefault(userId, 0L);
        try {
            MessageSnapshotDao dao = AyuDatabase.getInstance().messages();
            ArrayList<Integer> liveIds = new ArrayList<>();
            for (TLRPC.Message message : live) liveIds.add(message.id);
            for (int id : dao.ids(userId, dialogId, 0, liveIds)) if (accountGeneration.getOrDefault(userId, 0L) == generation && !isPurging(userId, dialogId, id)) deletedIds.add(key(userId, dialogId, id));
            for (int id : dao.ids(userId, dialogId, 1, liveIds)) if (accountGeneration.getOrDefault(userId, 0L) == generation && !isPurging(userId, dialogId, id)) revisionIds.add(key(userId, dialogId, id));
            if (!AyuExclusions.saveDeleted(account, dialogId)) return display;
            boolean encrypted = DialogObject.isEncryptedDialog(dialogId);
            AyuHistoryPagination.Direction direction = loadType == MessagesController.LOAD_FORWARD
                    ? AyuHistoryPagination.Direction.FORWARD
                    : loadType == MessagesController.LOAD_BACKWARD ? AyuHistoryPagination.Direction.BACKWARD
                    : AyuHistoryPagination.Direction.AROUND;
            int minId = Integer.MAX_VALUE;
            int maxId = Integer.MIN_VALUE;
            for (TLRPC.Message message : live) {
                if (encrypted ? message.id < 0 : message.id > 0) {
                    minId = Math.min(minId, message.id);
                    maxId = Math.max(maxId, message.id);
                }
            }
            if (minId > maxId && isCache && !encrypted) return display;
            boolean atEdge = minId > maxId || !isCache && live.size() < count;
            if (atEdge) {
                minId = encrypted ? Integer.MIN_VALUE : 1;
                maxId = encrypted ? -1 : Integer.MAX_VALUE;
            }
            if (direction == AyuHistoryPagination.Direction.BACKWARD) {
                if (encrypted) minId = anchor < 0 && anchor < -1 ? anchor + 1 : Integer.MIN_VALUE;
                else maxId = anchor > 0 ? anchor - 1 : Integer.MAX_VALUE;
            } else if (direction == AyuHistoryPagination.Direction.FORWARD) {
                if (encrypted) maxId = anchor < 0 ? anchor : -1;
                else minId = anchor > 0 ? anchor : 1;
            } else if (anchor == 0 && !live.isEmpty()) {
                anchor = live.get(live.size() / 2).id;
            }
            AyuHistoryPagination.Source<MessageSnapshot> source = (min, max, limit, ascending) -> ascending
                    ? dao.deletedAscending(userId, dialogId, topicId, threadId, min, max, limit)
                    : dao.deletedDescending(userId, dialogId, topicId, threadId, min, max, limit);
            AyuHistoryPagination.Page<MessageSnapshot> page = encrypted
                    ? AyuHistoryPagination.loadEncrypted(direction, anchor, minId, maxId, count, source, m -> m.messageId, m -> true)
                    : AyuHistoryPagination.load(direction, anchor, minId, maxId, count, source, m -> m.messageId, m -> true);
            display.hasMore = direction == AyuHistoryPagination.Direction.FORWARD ? page.hasMoreNewer
                    : direction == AyuHistoryPagination.Direction.BACKWARD ? page.hasMoreOlder : page.hasMoreOlder || page.hasMoreNewer;
            if (!page.messages.isEmpty()) {
                result.removeIf(message -> !page.contains(message.id));
                ArrayList<TLRPC.Message> injected = new ArrayList<>();
                for (MessageSnapshot row : page.messages) {
                    if (accountGeneration.getOrDefault(userId, 0L) != generation || isPurging(userId, row.dialogId, row.messageId)) continue;
                    TLRPC.Message message = restore(row);
                    if (message != null) {
                        deletedIds.add(key(userId, dialogId, row.messageId));
                        result.removeIf(existing -> existing.id == row.messageId);
                        injected.add(message);
                    }
                }
                AyuHistoryMerge.mergeInjected(result, injected, encrypted, m -> m.id, m -> m.date);
                loadPeers(account, display);
            }
        } catch (Exception e) { FileLog.e(e); }
        return accountGeneration.getOrDefault(userId, 0L) == generation ? display : new DisplayPage(new ArrayList<>(live));
    }

    private static void loadPeers(int account, DisplayPage page) {
        ArrayList<Long> users = new ArrayList<>();
        ArrayList<Long> chats = new ArrayList<>();
        for (TLRPC.Message message : page.messages) MessagesStorage.addUsersAndChatsFromMessage(message, users, chats, null);
        MessagesController controller = MessagesController.getInstance(account);
        users.removeIf(id -> {
            TLGen_User user = controller.getUser(id);
            if (user == null) return false;
            page.users.add(user);
            return true;
        });
        chats.removeIf(id -> {
            TLGen_Chat chat = controller.getChat(id);
            if (chat == null) return false;
            page.chats.add(chat);
            return true;
        });
        if (users.isEmpty() && chats.isEmpty()) return;
        MessagesStorage storage = MessagesStorage.getInstance(account);
        Runnable read = () -> {
            page.users.addAll(storage.getUsers(users));
            page.chats.addAll(storage.getChats(chats));
        };
        if (Thread.currentThread() == storage.getStorageQueue()) {
            read.run();
        } else {
            CountDownLatch latch = new CountDownLatch(1);
            storage.getStorageQueue().postRunnable(() -> {
                try { read.run(); }
                finally { latch.countDown(); }
            });
            try { latch.await(); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
    }

    public static boolean isManagedAttachment(File file) {
        if (file == null) return false;
        try {
            return file.getCanonicalPath().startsWith(new File(ApplicationLoader.applicationContext.getFilesDir(), "ayu-attachments").getCanonicalPath() + File.separator);
        } catch (IOException e) { return false; }
    }

    public static void onAttachmentLoaded(int account, String name, File file, Object parent) {
        if (!(parent instanceof MessageObject) || file == null || !validName(name)) return;
        MessageObject message = (MessageObject) parent;
        if (!isDeleted(account, message.getDialogId(), message.getId()) && !hasHistory(account, message.getDialogId(), message.getId())) return;
        long userId = UserConfig.getInstance(account).getClientUserId();
        synchronized (AyuMessagesController.class) { copy(file, new File(attachments(userId), name)); }
    }

    private static int forumFlags(int account, long dialogId) {
        TLGen_Chat chat = MessagesController.getInstance(account).getChat(-dialogId);
        TLGen_User user = MessagesController.getInstance(account).getUser(dialogId);
        // A group may not be loaded since the start when its messages expire. Its General topic is known only from the group.
        MessagesStorage storage = MessagesStorage.getInstance(account);
        if (chat == null && dialogId < 0 && Thread.currentThread() == storage.getStorageQueue()) chat = storage.getChat(-dialogId);
        int flags = 0;
        if (chat != null && chat.forum) flags |= MessagesStorage.FORUM_TYPE_CHAT;
        if (chat != null && chat.monoforum) flags |= MessagesStorage.FORUM_TYPE_DIRECT;
        if (user != null && user.bot_forum_view) flags |= MessagesStorage.FORUM_TYPE_BOT;
        return flags;
    }

    static void imported(long userId) {
        attachmentIndex.remove(userId);
        AyuArchiveBudget.imported(userId);
        checkArchiveLimit(userId);
    }

    static File attachments(long userId) {
        return new File(ApplicationLoader.applicationContext.getFilesDir(), "ayu-attachments/" + userId);
    }

    public static File getSavedAttachment(int account, String name) {
        return getSavedAttachmentForUser(UserConfig.getInstance(account).getClientUserId(), name);
    }

    private static File getSavedAttachmentForUser(long userId, String name) {
        File saved = userId != 0 && validName(name) ? attachmentsByName(userId).get(name) : null;
        return saved != null && saved.isFile() ? saved : null;
    }

    private static boolean validName(String name) {
        return name != null && !name.isEmpty() && !name.equals(".") && !name.equals("..") && name.indexOf('/') < 0;
    }

    private static ConcurrentHashMap<String, File> attachmentsByName(long userId) {
        return attachmentIndex.computeIfAbsent(userId, id -> {
            ConcurrentHashMap<String, File> files = new ConcurrentHashMap<>();
            File[] existing = attachments(id).listFiles();
            if (existing != null) for (File file : existing) if (file.isFile() && !AyuMediaStore.isTemporary(file)) files.put(file.getName(), file);
            return files;
        });
    }

    private static void preserveMedia(int account, long userId, TLRPC.Message message) {
        FileLoader loader = FileLoader.getInstance(account);
        for (TLObject file : AyuMediaOwnership.files(message)) preserve(account, userId, loader, file);
        if (message.attachPath != null && !message.attachPath.isEmpty()) {
            String name = MessageObject.getFileName(message);
            if (validName(name)) copy(new File(message.attachPath), new File(attachments(userId), name));
        }
    }

    private static void preserve(int account, long userId, FileLoader loader, TLObject attachment) {
        String name = FileLoader.getAttachFileName(attachment);
        if (!validName(name)) return;
        File destination = new File(attachments(userId), name);
        copy(loader.getPathToAttach(attachment), destination);
        if (!destination.isFile()) copy(loader.getPathToAttach(attachment, true), destination);
    }

    private static void copy(File source, File destination) {
        boolean encrypted = source.getName().endsWith(".enc");
        if (!source.isFile()) {
            File encoded = new File(source.getPath() + ".enc");
            if (!encoded.isFile()) return;
            source = encoded;
            encrypted = true;
        }
        long userId = Long.parseLong(destination.getParentFile().getName());
        String name = destination.getName();
        if (userId == 0 || source.equals(destination) || AyuArchiveBudget.skipped(userId, name)
                || !AyuArchiveBudget.safe(attachments(userId), destination)) return;
        if (!AyuArchiveLimit.accepts(source.length(), AyuArchiveBudget.limit(userId))) {
            if (!destination.exists()) AyuArchiveBudget.prefs(userId).edit().putBoolean("skip:" + name, true).apply();
            return;
        }
        final boolean decrypt = encrypted;
        try {
            AyuMediaStore.Result result = mediaStore.capture(source, destination, input -> decrypt
                            ? new EncryptedFileInputStream(input, new File(FileLoader.getInternalCacheDir(), input.getName() + ".key"))
                            : new FileInputStream(input),
                    decrypt ? null : (from, to) -> Os.link(from.getPath(), to.getPath()),
                    task -> mediaQueue.execute(() -> {
                        try { task.run(); }
                        finally { checkArchiveLimit(userId); } // transfer has released its pending entry
                    }), AyuMessagesController::commitMedia);
            // Include pending names so purge can cancel a copy before publication.
            attachmentsByName(userId).put(name, destination);
            if (result == AyuMediaStore.Result.LINKED) {
                AyuArchiveBudget.published(userId, destination);
                checkArchiveLimit(userId);
            }
        } catch (Exception e) { FileLog.e(e); }
    }

    private static synchronized boolean commitMedia(File temporary, File target) throws Exception {
        long userId = Long.parseLong(target.getParentFile().getName());
        if (!ownsMedia(userId, target.getName()) || !AyuArchiveBudget.safe(attachments(userId), target)) return false;
        if (!AyuArchiveLimit.accepts(temporary.length(), AyuArchiveBudget.limit(userId))) {
            AyuArchiveBudget.prefs(userId).edit().putBoolean("skip:" + target.getName(), true).apply();
            return false;
        }
        if (!target.isFile() && !temporary.renameTo(target)) return false;
        attachmentsByName(userId).put(target.getName(), target);
        AyuArchiveBudget.published(userId, target);
        checkArchiveLimit(userId);
        return true;
    }

    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) result.append(String.format(java.util.Locale.US, "%02x", value & 255));
        return result.toString();
    }
}
