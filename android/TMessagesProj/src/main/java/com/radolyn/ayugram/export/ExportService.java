package com.radolyn.ayugram.export;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import android.widget.Toast;
import androidx.core.app.NotificationCompat;
import com.radolyn.ayugram.notifications.AyuNotificationIcons;
import org.telegram.messenger.*;
import org.telegram.tgnet.TLRPC.*;
import org.telegram.tlgen.*;
import java.io.*;
import java.util.*;
import java.util.zip.ZipOutputStream;
import static org.telegram.messenger.LocaleController.getString;

public final class ExportService extends Service {
    private static final int ID = 747002;
    private static final String CANCEL = "cancel";
    private static volatile ExportService active;
    private static final java.util.Set<ExportChat> screens =
        java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());
    static void register(ExportChat screen) { screens.add(screen); }
    static void unregister(ExportChat screen) { screens.remove(screen); }
    static String status() {
        ExportService service = active;
        return service == null ? null : service.message;
    }
    static void cancel() {
        ExportService service = active;
        if (service != null) {
            service.cancelled = true;
            if (service.task != null) service.task.cancelled = true;
        }
    }
    private static void refresh() {
        AndroidUtilities.runOnUIThread(() -> {
            for (ExportChat screen : new ArrayList<>(screens)) screen.refresh();
        });
    }
    private volatile String message;
    private volatile Takeout task;
    private volatile boolean cancelled;
    private volatile boolean expired;
    private volatile boolean running;
    private long shown;
    private NotificationCompat.Builder note;

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent,int flags,int startId) {
        if (intent == null || CANCEL.equals(intent.getAction())) {
            cancelled = true;
            if (task != null) task.cancelled = true;
            if (!running) stopSelf();
            return START_NOT_STICKY;
        }
        if (running) {
            Toast.makeText(this,LocaleController.getString(R.string.HqExportBusy),Toast.LENGTH_SHORT).show();
            return START_NOT_STICKY;
        }
        running = true;
        message = LocaleController.getString(R.string.HqExportBusy);
        active = this;
        refresh();
        cancelled = false;
        NotificationsController.checkOtherNotificationsChannel();
        PendingIntent stop = PendingIntent.getService(this,ID,new Intent(this,ExportService.class).setAction(CANCEL),
            PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        note = new NotificationCompat.Builder(this,NotificationsController.OTHER_NOTIFICATIONS_CHANNEL)
            .setSmallIcon(AyuNotificationIcons.smallIcon()).setContentTitle(LocaleController.getString(R.string.HqChatExport))
            .setSilent(true).setOnlyAlertOnce(true).setOngoing(true).setProgress(0,0,true)
            .addAction(0,LocaleController.getString(R.string.Cancel),stop);
        startForeground(ID,note.build());
        new Thread(() -> run(intent),"HQGram export").start();
        return START_NOT_STICKY;
    }

    private void progress(String text, boolean force) {
        long now = SystemClock.elapsedRealtime();
        if (!force && now-shown < 1000) return;
        shown = now;
        message = text;
        refresh();
        try { getSystemService(NotificationManager.class).notify(ID,note.setContentText(text).build()); }
        catch (SecurityException unavailable) { }
    }

    private void run(Intent intent) {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
        PowerManager.WakeLock wake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"HQGram:Export");
        File cache = new File(getCacheDir(),"chat-export");
        Uri partial = intent.getData();
        String result = LocaleController.getString(R.string.HqExportFailed);
        try {
            wake.acquire(6*3600000L);
            int a = intent.getIntExtra("account",-1);
            long id = intent.getLongExtra("peer",0);
            long owner = intent.getLongExtra("owner",0);
            task = new Takeout(a,owner,id,new Takeout.Progress() {
                @Override public void waiting(int seconds) {
                    progress(LocaleController.formatString(R.string.HqExportWait,LocaleController.formatTTLString(seconds)),true);
                }
                @Override public void offline() { progress(getString(R.string.HqExportOffline),true); }
            });
            task.cancelled = cancelled;
            task.check();
            cache.mkdirs();
            if (cache.getUsableSpace() < 32L*1024*1024) throw new IOException();
            int mask = intent.getIntExtra("mask",0);
            long limit = mask == 0 ? 0 : intent.getLongExtra("limit",0);
            if (partial == null) throw new IOException();
            boolean success = false;
            int missing = 0;
            try {
                task.start(limit);
                task.check();
                try (OutputStream stream = getContentResolver().openOutputStream(partial,"wt");
                     ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(stream));
                     ExportPage page = new ExportPage(task,cache,zip,intent.getStringExtra("title"),intent.getStringExtra("type"),
                         intent.getIntExtra("format",3),mask,limit)) {
                    zip.setLevel(1); // photos and videos do not shrink anyway
                    export(page,intent.getIntExtra("from",0),intent.getIntExtra("until",Integer.MAX_VALUE));
                    page.finish();
                    missing = page.missing;
                }
                task.check();
                success = true;
            } finally {
                // The archive is already complete here, so a failed goodbye does not spoil it.
                try { task.finish(success); } catch (Exception failure) { FileLog.e(failure); }
            }
            partial = null;
            result = missing == 0 ? getString(R.string.HqExportDone) : LocaleController.formatString(R.string.HqExportMissing,missing);
        } catch (Takeout.Delay delay) {
            result = LocaleController.formatString(R.string.HqExportDelay,LocaleController.formatTTLString(delay.seconds));
        } catch (Exception failure) {
            FileLog.e(failure);
            if (expired) result = getString(R.string.HqExportTooLong);
            else if (cancelled || failure instanceof InterruptedIOException) result = LocaleController.getString(R.string.HqExportCancel);
        } finally {
            if (partial != null) try { DocumentsContract.deleteDocument(getContentResolver(),partial); } catch (Exception ignored) {}
            new File(cache,"messages.html").delete();
            new File(cache,"result.json").delete();
            cache.delete();
            if (wake.isHeld()) wake.release();
            String message = result;
            AndroidUtilities.runOnUIThread(() -> {
                Toast.makeText(this,message,Toast.LENGTH_LONG).show();
                stopForeground(true);
                running = false;
                active = null;
                refresh();
                stopSelf();
            });
        }
    }

    private void export(ExportPage page,int from,int until) throws Exception {
        int last = 0;
        for (TLGen_MessageRange range : task.ranges()) {
            int next = 0;
            while (true) {
                task.check();
                TLGen_messages_Messages batch = task.page(range,next,from);
                Map<Long,String> names = new HashMap<>();
                for (TLGen_User user : batch.users) names.put(user.id,UserObject.getUserName(user));
                for (TLGen_Chat chat : batch.chats) names.put(-chat.id,chat.title);
                ArrayList<org.telegram.tgnet.TLRPC.Message> messages = new ArrayList<>(batch.messages);
                int first = Math.max(1,next);
                messages.removeIf(message -> message.id < first);
                if (messages.isEmpty()) break;
                messages.sort(Comparator.comparingInt(message -> message.id));
                for (org.telegram.tgnet.TLRPC.Message message : messages) {
                    next = message.id + 1;
                    if (message.id <= last || message instanceof TL_messageEmpty) continue;
                    last = message.id;
                    if (message.date >= until) return;
                    if (!ExportFormat.include(message.date,from,until)) continue;
                    page.write(message,names);
                    progress(LocaleController.formatString(R.string.HqExportCount,page.count),false);
                }
            }
        }
    }

    /** Android 15 and newer lets such work run for six hours a day and then demands to stop at once. */
    @Override public void onTimeout(int startId, int type) {
        expired = cancelled = true;
        if (task != null) task.cancelled = true;
        stopForeground(true);
        stopSelf();
    }

    @Override public void onDestroy() {
        cancelled = true;
        if (task != null) task.cancelled = true;
        if (active == this) { active = null; refresh(); }
        super.onDestroy();
    }
}
