package com.radolyn.ayugram.report;

import android.app.Activity;
import android.app.Application;
import android.os.*;

import org.telegram.messenger.NotificationCenter;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.INavigationLayout;
import org.telegram.ui.Components.ForegroundDetector;
import org.telegram.ui.LaunchActivity;

import java.io.IOException;

final class FreezeWatch implements ForegroundDetector.Listener {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final PowerManager power;
    private Handler worker;
    private volatile int generation;
    private volatile String screen = "unknown";
    private boolean running;

    FreezeWatch(Application app) {
        power = app.getSystemService(PowerManager.class);
    }

    void start() {
        ForegroundDetector.getInstance().addListener(this);
        NotificationCenter.getGlobalInstance().addObserver((id, account, args) -> update(), NotificationCenter.screenStateChanged);
        update();
    }

    @Override public void onBecameForeground() { update(); }
    @Override public void onBecameBackground() { update(); }

    private void update() {
        boolean active = ForegroundDetector.getInstance().isForeground() && power.isInteractive();
        if (active == running) return;
        running = active;
        int session = ++generation;
        if (!active) {
            worker.removeCallbacksAndMessages(null);
            ProblemReports.checkBulletin(null);
            return;
        }
        if (worker == null) {
            HandlerThread thread = new HandlerThread("HQGram watchdog");
            thread.start();
            worker = new Handler(thread.getLooper());
        }
        worker.post(() -> tick(session));
    }

    private void tick(int session) {
        if (session != generation) return;
        long sent = SystemClock.uptimeMillis();
        long time = System.currentTimeMillis();
        boolean measure = SystemClock.elapsedRealtime() - ProblemReports.started >= 5000 && !Debug.isDebuggerConnected();
        Runnable sample = () -> {
            if (session != generation || Debug.isDebuggerConnected() || !power.isInteractive()) return;
            StackTraceElement[] frames = main.getLooper().getThread().getStackTrace();
            String where = screen;
            main.post(() -> {
                long duration = SystemClock.uptimeMillis() - sent;
                if (session != generation || Debug.isDebuggerConnected() || !power.isInteractive()) return;
                ProblemReports.io.execute(() -> {
                    StringBuilder out = new StringBuilder("Freeze, thread: main, ");
                    out.append(duration).append(" ms, screen: ").append(Redactor.code(where));
                    Redactor.stack(out, frames);
                    try {
                        ProblemReports.store.add(new Report.Event(time, true, out.toString()));
                    } catch (IOException ignored) { }
                });
            });
        };
        if (measure) worker.postAtTime(sample, sent + 700);
        main.post(() -> {
            worker.removeCallbacks(sample);
            if (session != generation) return;
            Activity activity = ForegroundDetector.getInstance().getForegroundActivity();
            BaseFragment top = activity instanceof LaunchActivity launch ? visible(launch) : null;
            screen = top != null ? top.getClass().getSimpleName() : activity != null ? activity.getClass().getSimpleName() : "unknown";
            ProblemReports.checkBulletin(top);
            worker.postAtTime(() -> tick(session), sent + 1000);
        });
    }

    private static BaseFragment visible(LaunchActivity launch) {
        INavigationLayout layers = launch.getLayersActionBarLayout();
        if (layers != null && layers.getLastFragment() != null) return layers.getLastFragment();
        INavigationLayout right = launch.getRightActionBarLayout();
        if (right != null && right.getLastFragment() != null) return right.getLastFragment();
        return LaunchActivity.getLastFragmentIncludeMainTabs();
    }
}
