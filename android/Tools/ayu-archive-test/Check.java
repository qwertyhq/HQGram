package com.hqgram.bench;

import android.app.Instrumentation;
import com.radolyn.ayugram.ghost.AyuExclusions;
import com.radolyn.ayugram.ghost.AyuGhost;
import com.radolyn.ayugram.ghost.StoryPrivacy;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_stories;
import java.util.Arrays;
import android.os.Bundle;
import java.io.InputStream;
import com.radolyn.ayugram.database.AyuMediaBurstTest;
import com.radolyn.ayugram.database.AyuOwnershipMigrationTest;

public class Check extends Instrumentation {
    private int slots;
    private boolean prepare;
    public void onCreate(Bundle b) {
        super.onCreate(b);
        prepare = "yes".equals(b.getString("prepare"));
        slots = Integer.parseInt(b.getString("slots", "0"));
        start();
    }

    private int instances(Class<?> type) throws Exception {
        java.lang.reflect.Field field = type.getDeclaredField("Instance");
        field.setAccessible(true);
        int n = 0;
        for (Object value : (Object[])field.get(null)) if (value != null) n++;
        return n;
    }

    private void measure(Bundle result) throws Exception {
        android.content.Context context = getTargetContext();
        if ((slots != 1 && slots != 16) || android.os.Process.myUid() < 100000 ||
                android.provider.Settings.Global.getInt(context.getContentResolver(), "airplane_mode_on", 0) != 1)
            throw new IllegalStateException("Use an isolated secondary emulator user in airplane mode");
        if (prepare) {
            for (int i = 0; i < 16; i++) {
                android.content.SharedPreferences prefs = context.getSharedPreferences(i == 0 ? "userconfing" : "userconfig" + i, 0);
                if (prefs.contains("user")) throw new IllegalStateException("Nonempty profile");
            }
            for (int i = 0; i < slots; i++) {
                org.telegram.tgnet.TLRPC.TL_user fake = new org.telegram.tgnet.TLRPC.TL_user();
                fake.id = 900000000000L + i;
                fake.self = true;
                fake.flags = 2;
                fake.first_name = "Slot " + i;
                org.telegram.tgnet.SerializedData bytes = new org.telegram.tgnet.SerializedData();
                fake.serializeToStream(bytes);
                context.getSharedPreferences(i == 0 ? "userconfing" : "userconfig" + i, 0).edit()
                        .putString("user", android.util.Base64.encodeToString(bytes.toByteArray(), 0)).commit();
                bytes.cleanup();
            }
            result.putString("prepared", Integer.toString(slots));
            return;
        }
        int[] initial = new int[1];
        long started = android.os.SystemClock.elapsedRealtime();
        runOnMainSync(() -> {
            org.telegram.messenger.ApplicationLoader.postInitApplication();
            initial[0] = org.telegram.messenger.UserConfig.getActivatedAccountsCount();
        });
        long elapsed = android.os.SystemClock.elapsedRealtime() - started;
        android.os.SystemClock.sleep(2500);
        String missing = "";
        for (int i = 0; i < slots; i++) if (!org.telegram.messenger.UserConfig.isValidAccount(i)) missing += i + ",";
        result.putString("slots", "active=" + initial[0] + " missingAfter=" + missing
                + " initMs=" + elapsed + " pssKiB=" + android.os.Debug.getPss()
                + " storage=" + instances(org.telegram.messenger.MessagesStorage.class)
                + " connections=" + instances(org.telegram.tgnet.ConnectionsManager.class)
                + " loaders=" + instances(org.telegram.messenger.FileLoader.class)
                + " threads=" + new java.io.File("/proc/self/task").list().length);
    }
    private void ghost(Bundle result) {
        long user = org.telegram.messenger.UserConfig.getInstance(15).getClientUserId();
        if (user != 900000000015L) throw new AssertionError("Synthetic account required");
        AyuExclusions.setAll(15, Arrays.asList(42L, -7L), 1);
        AyuExclusions.setAll(14, Arrays.asList(42L), 2);
        if (!AyuExclusions.hideRead(15, 42) || AyuExclusions.hideRead(14, 42)
                || !StoryPrivacy.hidden(15, 42) || StoryPrivacy.hidden(14, 42)) throw new AssertionError("Rule precedence");
        TLRPC.TL_inputPeerUser peer = new TLRPC.TL_inputPeerUser();
        peer.user_id = 42;
        TLRPC.TL_messages_readHistory read = new TLRPC.TL_messages_readHistory();
        read.peer = peer;
        AyuGhost.captureOwner(15, read);
        if (!AyuGhost.intercept(14, read, null, null)) throw new AssertionError("Pending request changed owner");
        TL_stories.TL_stories_readStories cumulative = new TL_stories.TL_stories_readStories();
        cumulative.peer = peer;
        cumulative.max_id = 7;
        AyuGhost.captureOwner(15, cumulative);
        AyuExclusions.setAll(15, Arrays.asList(42L), 2);
        if (!AyuGhost.intercept(15, cumulative, null, null)) throw new AssertionError("Cumulative replay");
        TL_stories.TL_stories_incrementStoryViews views = new TL_stories.TL_stories_incrementStoryViews();
        views.peer = peer;
        views.id.addAll(Arrays.asList(7, 8, 7, 9));
        if (AyuGhost.intercept(15, views, null, null) || !views.id.equals(Arrays.asList(8, 9))) throw new AssertionError("Mixed story views");
        if (StoryPrivacy.gap(14, 42)) throw new AssertionError("Another account affected");
        AyuExclusions.migrate(15, -7, -9);
        if (AyuExclusions.state(15, -9) != 1 || AyuExclusions.state(15, -7) != 0) throw new AssertionError("Migration");
        result.putString("ghost", "rules, account isolation, pending reads, cumulative and mixed views, migration passed");
    }
    private boolean transfer(java.io.File file, int account, boolean importing, String password) throws Exception {
        java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        boolean[] success = new boolean[1];
        new com.radolyn.ayugram.messages.ArchiveTransfer(account).run(android.net.Uri.fromFile(file), importing, true,
                password.toCharArray(), n -> {}, ok -> { success[0] = ok; latch.countDown(); });
        if (!latch.await(60, java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("Transfer timeout");
        return success[0];
    }
    private void roundTrip(Bundle result) throws Exception {
        long user = org.telegram.messenger.UserConfig.getInstance(15).getClientUserId();
        if (user != 900000000015L || !org.telegram.messenger.UserConfig.isValidAccount(14)) throw new AssertionError("Missing fixture owner");
        com.radolyn.ayugram.database.AyuDatabase db = com.radolyn.ayugram.database.AyuDatabase.getInstance();
        com.radolyn.ayugram.database.MessageSnapshot row = new com.radolyn.ayugram.database.MessageSnapshot();
        row.userId = user;
        row.dialogId = 7;
        row.messageId = 1;
        row.data = AyuOwnershipMigrationTest.document(10);
        if (!db.storeSnapshot(row)) throw new AssertionError("Fixture collision");
        java.io.File file = new java.io.File(getTargetContext().getCacheDir(), "check.hqb");
        java.io.File media = new java.io.File(getTargetContext().getFilesDir(), "ayu-attachments/" + user + "/4_10.mp4");
        media.getParentFile().mkdirs();
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(media)) { out.write(new byte[131072]); }
        if (!transfer(file, 15, false, "пароль")) throw new AssertionError("Export");
        db.messages().removeAccount(user);
        if (!media.delete()) throw new AssertionError("Delete fixture");
        if (transfer(file, 15, true, "wrong")) throw new AssertionError("Password");
        if (transfer(file, 14, true, "пароль")) throw new AssertionError("Owner");
        if (!db.messages().accountRows(user, 0, 5).isEmpty()) throw new AssertionError("Partial import");
        if (!transfer(file, 15, true, "пароль") || !transfer(file, 15, true, "пароль")) throw new AssertionError("Import");
        if (media.length() != 131072 || db.messages().search(user, 7, 0, 0, Long.MAX_VALUE, "ёжик", 5, 0).size() != 1)
            throw new AssertionError("Media, deduplication or search");
        result.putString("backup", "encrypted round trip, wrong password, account, media, deduplication and search passed");
    }
    private void stress(Bundle result) throws Exception {
        long user = org.telegram.messenger.UserConfig.getInstance(15).getClientUserId();
        if (user != 900000000015L) throw new AssertionError("Synthetic account required");
        java.io.File file = new java.io.File(getTargetContext().getCacheDir(), "stress.hqb");
        try (java.io.DataOutputStream out = new java.io.DataOutputStream(
                new java.io.BufferedOutputStream(new java.io.FileOutputStream(file)))) {
            out.writeInt(0x48514201);
            out.writeBoolean(false);
            out.writeLong(user);
            for (int i = 0; i < 20000; i++) {
                byte[] blob = AyuOwnershipMigrationTest.document(100 + i % 128);
                out.writeBoolean(true);
                out.writeLong(1000 + i);
                out.writeInt(1);
                out.writeInt(0);
                out.writeUTF("");
                out.writeLong(0);
                out.writeLong(0);
                out.writeInt(100);
                out.writeInt(0);
                out.writeLong(i);
                out.writeInt(blob.length);
                out.write(blob);
            }
            out.writeBoolean(false);
            byte[] attachment = new byte[65536];
            for (int i = 100; i < 228; i++) {
                out.writeUTF("4_" + i + ".mp4");
                out.writeLong(attachment.length);
                out.write(attachment);
            }
            out.writeUTF("");
            out.writeInt(0x454e4421);
        }
        com.radolyn.ayugram.database.AyuDatabase db = com.radolyn.ayugram.database.AyuDatabase.getInstance();
        try (java.io.RandomAccessFile corrupt = new java.io.RandomAccessFile(file, "rw")) {
            long length = corrupt.length();
            corrupt.seek(length);
            corrupt.write(1);
            if (transfer(file, 15, true, "") || !db.messages().senders(user, 1000).isEmpty()
                    || new java.io.File(getTargetContext().getFilesDir(), "hq-import-" + user).exists())
                throw new AssertionError("Trailing bytes or leaked stage");
            corrupt.setLength(length);
        }
        AyuExclusions.set(15, 7, AyuExclusions.SAVE, AyuExclusions.ALWAYS);
        TLRPC.TL_message msg = new TLRPC.TL_message();
        msg.peer_id = new TLRPC.TL_peerUser();
        msg.peer_id.user_id = 7;
        msg.dialog_id = 7;
        msg.id = 500;
        msg.message = "visible";
        org.telegram.messenger.MessageObject visible = new org.telegram.messenger.MessageObject(15, msg, false, false);
        java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        boolean[] ok = new boolean[1];
        long start = System.nanoTime(), max = 0, dispatch = 0;
        int calls = 0;
        new com.radolyn.ayugram.messages.ArchiveTransfer(15).run(android.net.Uri.fromFile(file), true, true,
                new char[0], n -> {}, success -> { ok[0] = success; latch.countDown(); });
        while (!latch.await(16, java.util.concurrent.TimeUnit.MILLISECONDS)) {
            long[] times = new long[2];
            long posted = System.nanoTime();
            runOnMainSync(() -> {
                times[0] = System.nanoTime();
                msg.id++;
                com.radolyn.ayugram.messages.AyuMessagesController.saveDeletedVisible(15, visible);
                times[1] = System.nanoTime();
            });
            max = Math.max(max, times[1] - times[0]);
            dispatch = Math.max(dispatch, times[1] - posted);
            calls++;
            if (System.nanoTime() - start > 120000000000L) throw new AssertionError("Stress timeout");
        }
        long elapsed = (System.nanoTime() - start) / 1000000;
        // document() encodes the same peer 7 in every TL message, across different archive dialogs.
        java.util.List<com.radolyn.ayugram.database.MessageSnapshotDao.Sender> local = db.messages().senders(user, 1000);
        java.util.List<com.radolyn.ayugram.database.MessageSnapshotDao.Sender> all = db.messages().senders(user, 0);
        if (local.size() != 1 || local.get(0).count != 1 || local.get(0).senderId != 7
                || all.isEmpty() || all.get(0).senderId != 7 || all.get(0).count < 20001)
            throw new AssertionError("Sender scope: local=" + local.size() + ", all=" + all.size());
        if (!ok[0] || calls == 0 || !com.radolyn.ayugram.messages.AyuMessagesController.isDeleted(15, 7, 501)
                || db.messages().search(user, 0, 0, 0, Long.MAX_VALUE, "ёжик", 1, 20000).size() != 1
                || new java.io.File(getTargetContext().getFilesDir(), "hq-import-" + user).exists())
            throw new AssertionError("Stress import");
        for (int i = 100; i < 228; i++)
            if (new java.io.File(getTargetContext().getFilesDir(), "ayu-attachments/" + user + "/4_" + i + ".mp4").length() != 65536)
                throw new AssertionError("Missing attachment");
        result.putString("stress", "20000 rows, 128 attachments, ms=" + elapsed + ", calls=" + calls
                + ", maxSaveUs=" + max / 1000 + ", maxPostToReturnUs=" + dispatch / 1000);
    }
    public void onStart() {
        Bundle result=new Bundle();
        if (slots != 0) {
            try { measure(result); if (!prepare && slots == 16) { ghost(result); roundTrip(result); stress(result); } }
            catch (Throwable failure) { result.putString("failure", android.util.Log.getStackTraceString(failure)); }
            finish(0, result);
            return;
        }
        try (InputStream fixture=getContext().getAssets().open("1.json")) {
            result.putString("migration",AyuOwnershipMigrationTest.run(getTargetContext(),fixture));
            result.putString("burst",AyuMediaBurstTest.run(getTargetContext()));
        } catch(Throwable failure) {
            result.putString("failure",android.util.Log.getStackTraceString(failure));
        }
        finish(0,result);
    }
}
