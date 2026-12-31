package com.radolyn.ayugram.report;

import android.app.ActivityManager;
import android.app.Application;
import android.app.ApplicationExitInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.R;
import org.telegram.messenger.SharedConfig;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.Bulletin;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.DialogsActivity;
import org.telegram.ui.LaunchActivity;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.telegram.messenger.LocaleController.getString;

public final class ProblemReports {
    static final Executor io = Executors.newSingleThreadExecutor();
    static final long started = SystemClock.elapsedRealtime();
    static ReportStore store;
    private static volatile long pending;
    private static long chatsSince;

    public static void install(Application app) {
        try {
            store = new ReportStore(new File(app.getNoBackupFilesDir(), "reports"));
            Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
            AtomicBoolean writing = new AtomicBoolean();
            Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
                try {
                    if (writing.compareAndSet(false, true)) store.crash(thread, error);
                } catch (Throwable ignored) {
                } finally {
                    if (previous != null) previous.uncaughtException(thread, error);
                }
            });
            io.execute(() -> load(app));
            new Handler(Looper.getMainLooper()).post(() -> new FreezeWatch(app).start());
        } catch (RuntimeException ignored) { }
    }

    private static void load(Application app) {
        try {
            ReportStore.cleanShares(app.getCacheDir(), false);
            store.recover();
            if (Build.VERSION.SDK_INT >= 30) importExits(app);
            pending = store.unseenCrash();
        } catch (IOException | RuntimeException ignored) { }
    }

    @androidx.annotation.RequiresApi(30)
    private static void importExits(Application app) throws IOException {
        long since = Math.max(store.cursor("imported"), System.currentTimeMillis() - ReportStore.KEEP);
        long latest = since;
        try {
            ActivityManager manager = app.getSystemService(ActivityManager.class);
            int count = 0;
            for (ApplicationExitInfo exit : manager.getHistoricalProcessExitReasons(null, 0, 0)) {
                long time = exit.getTimestamp();
                if (time <= since || !app.getPackageName().equals(exit.getProcessName())) continue;
                latest = Math.max(latest, time);
                boolean anr = exit.getReason() == ApplicationExitInfo.REASON_ANR;
                if (!anr && exit.getReason() != ApplicationExitInfo.REASON_CRASH_NATIVE) continue;
                if (++count > Report.CRASHES) break;
                String detail = "";
                if (anr || Build.VERSION.SDK_INT >= 31) {
                    try (InputStream trace = exit.getTraceInputStream()) {
                        if (trace != null) detail = anr ? Traces.anr(trace) : Traces.nativeCrash(trace);
                    } catch (IOException | RuntimeException ignored) { }
                }
                store.add(new Report.Event(time, false, (anr ? "ANR, thread: main" : "Native crash, faulting thread\n") + detail));
            }
            store.mark("imported", latest);
        } catch (RuntimeException ignored) { }
    }

    static boolean unlocked() {
        return !SharedConfig.appLocked && !SharedConfig.isWaitingForPasscodeEnter;
    }

    static void clear() throws IOException {
        store.clear();
        pending = 0;
    }

    static void checkBulletin(BaseFragment screen) {
        long crash = pending;
        if (crash == 0 || !(screen instanceof DialogsActivity chats) || !chats.isMainDialogList()
                || chats.getType() != DialogsActivity.DIALOGS_TYPE_DEFAULT || chats.isArchive() || chats.isCommunity()
                || chats.isPaused() || !unlocked()
                || ApplicationLoader.mainInterfacePaused || !BulletinFactory.canShowBulletin(chats)
                || !chats.getParentActivity().hasWindowFocus()) {
            chatsSince = 0;
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (chatsSince == 0) chatsSince = now;
        if (now - chatsSince < 3000 || Bulletin.getVisibleBulletin() != null) return;
        BulletinFactory.of(chats).createSimpleBulletin(R.raw.info, getString(R.string.HqReportCrash),
                getString(R.string.HqReportDetails), () -> {
                    if (!unlocked() || chats.isPaused() || LaunchActivity.getLastFragmentIncludeMainTabs() != chats) return;
                    ReportActivity page = new ReportActivity();
                    page.setCurrentAccount(chats.getCurrentAccount());
                    chats.presentFragment(page);
                }).show();
        pending = 0;
        io.execute(() -> {
            try {
                store.shown(crash);
            } catch (IOException ignored) { }
        });
    }
}
