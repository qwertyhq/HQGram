package com.radolyn.ayugram.updates;

import android.app.Instrumentation;
import android.os.Bundle;
import java.io.File;
import org.telegram.messenger.SharedConfig;

/** Runs in the signed app process. Stop before ACTION_VIEW. */
public final class CheckRelease extends Instrumentation {
    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        File apk = null;
        try {
            if (SharedConfig.buildVersion() != 74599) throw new AssertionError("Expected 74599");
            HqUpdates.Release release = HqUpdates.latest(true);
            if (release.item == null) {
                result.putString("release", "Обновлений нет");
            } else {
                apk = File.createTempFile("hq-update-", ".apk", getTargetContext().getCacheDir());
                HqUpdates.download(release.item, apk);
                if (!HqUpdates.verified(apk, release.digest, release.item.id)) {
                    throw new AssertionError("Rejected by HQGram verifier");
                }
                result.putString("release", "Найдена " + release.item.id
                        + ". SHA-256, пакет, версия и подпись проверены. Установщик не запущен.");
            }
        } catch (Throwable failure) {
            result.putString("failure", failure.getClass().getName() + " at " + failure.getStackTrace()[0]);
        } finally {
            if (apk != null) apk.delete();
            finish(0, result);
        }
    }
}
