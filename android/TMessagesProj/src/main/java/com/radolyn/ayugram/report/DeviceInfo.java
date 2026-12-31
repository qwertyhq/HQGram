package com.radolyn.ayugram.report;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.*;
import android.view.View;

import com.radolyn.ayugram.AyuConfig;
import com.radolyn.ayugram.ai.Assistant;
import com.radolyn.ayugram.messages.ArchivePolicy;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.SharedConfig;

import java.util.Locale;
import java.util.function.Consumer;

final class DeviceInfo {
    static void fold(Activity activity, Consumer<String> result) {
        if (Build.VERSION.SDK_INT < 30 || !AndroidUtilities.isFold()) {
            result.accept("no");
            return;
        }
        SensorManager manager = activity.getSystemService(SensorManager.class);
        if (manager == null) {
            result.accept("unknown");
            return;
        }
        class Reading implements SensorEventListener, Runnable {
            boolean done;
            @Override public void onAccuracyChanged(Sensor sensor, int accuracy) { }
            @Override public void onSensorChanged(SensorEvent event) {
                finish(event.values[0] < 15 ? "yes" : event.values[0] < 165 ? "partial" : "no");
            }
            @Override public void run() { finish("unknown"); }
            void finish(String state) {
                if (done) return;
                done = true;
                manager.unregisterListener(this);
                result.accept(state);
            }
        }
        Reading reading = new Reading();
        try {
            Sensor hinge = manager.getDefaultSensor(Sensor.TYPE_HINGE_ANGLE);
            if (hinge != null && manager.registerListener(reading, hinge, SensorManager.SENSOR_DELAY_NORMAL)) {
                new Handler(Looper.getMainLooper()).postDelayed(reading, 600);
                return;
            }
        } catch (SecurityException ignored) { }
        reading.run();
    }

    static String header(Activity activity, int account, String folded) {
        try {
            return device(activity, account, folded);
        } catch (RuntimeException ignored) {
            return "HQGram (build " + SharedConfig.buildVersion() + "), Telegram " + BuildVars.BUILD_VERSION_STRING;
        }
    }

    private static String device(Activity activity, int account, String folded) {
        String version = BuildVars.BUILD_VERSION_STRING;
        try {
            PackageInfo info = activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0);
            version = info.versionName;
        } catch (PackageManager.NameNotFoundException ignored) { }
        View window = activity.getWindow().getDecorView();
        ActivityManager.MemoryInfo ram = new ActivityManager.MemoryInfo();
        activity.getSystemService(ActivityManager.class).getMemoryInfo(ram);
        StatFs disk = new StatFs(activity.getNoBackupFilesDir().getPath());
        int mib = 1024 * 1024;
        boolean archive = false;
        for (int i = 0; i < 4; i++) archive |= ArchivePolicy.enabled(account, i);
        archive &= AyuConfig.saveDeleted(account) || AyuConfig.saveHistory(account);
        return String.format(Locale.US, "HQGram %s (build %d), Telegram %s\n"
                        + "Android %s (API %d), %s %s, %s\n"
                        + "Window: %d x %d px, folded: %s, density: %.2f, font scale: %.2f\n"
                        + "RAM: %d MiB total, %d MiB available\nStorage: %d MiB total, %d MiB available\n"
                        + "Language: %s, uptime: %d s\nGhost: %s, archive: %s, assistant: %s, proxy: %s, power saver: %s",
                version, SharedConfig.buildVersion(), BuildVars.BUILD_VERSION_STRING,
                Build.VERSION.RELEASE, Build.VERSION.SDK_INT, Build.MANUFACTURER, Build.MODEL, Build.SUPPORTED_ABIS[0],
                window.getWidth(), window.getHeight(), folded, activity.getResources().getDisplayMetrics().density,
                activity.getResources().getConfiguration().fontScale, ram.totalMem / mib, ram.availMem / mib,
                disk.getTotalBytes() / mib, disk.getAvailableBytes() / mib,
                LocaleController.getInstance().getCurrentLocale().toLanguageTag(),
                (SystemClock.elapsedRealtime() - ProblemReports.started) / 1000,
                yes(AyuConfig.enabled(account)), yes(archive), yes(Assistant.enabled()), yes(SharedConfig.isProxyEnabled()),
                yes(activity.getSystemService(PowerManager.class).isPowerSaveMode()));
    }

    private static String yes(boolean value) { return value ? "yes" : "no"; }
}
