package com.radolyn.ayugram.updates;

import android.content.*;
import android.content.pm.*;
import android.widget.Toast;
import androidx.core.content.FileProvider;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.Executor;
import org.json.*;
import org.telegram.messenger.*;
import org.telegram.messenger.browser.Browser;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.LaunchActivity;
import org.telegram.ui.Components.HqUpdateSheet;

public final class HqUpdates {
    private static final String API = "https://api.github.com/repos/qwertyhq/HQGram/releases/latest";
    private static final Executor io = Executors.newSingleThreadExecutor();
    private static final Context context = ApplicationLoader.applicationContext;
    private static final SharedPreferences prefs = context.getSharedPreferences("hq_updates", 0);
    private static final File dir = new File(context.getCacheDir(), "updates");
    public static boolean checking;
    public static UpdateState state = UpdateState.NONE;
    public static int failure = R.string.HqUpdateNetwork;
    private static boolean pendingSheet;
    private static boolean restored;
    private static boolean startAfterCheck;
    private static java.lang.ref.WeakReference<HqUpdateSheet> sheet = new java.lang.ref.WeakReference<>(null);
    public static int percent;
    public static TLRPC.TL_help_appUpdate update;
    public static long loaded;
    private static String digest;

    public static boolean enabled() { return prefs.getBoolean("enabled", true); }
    public static void toggle() { prefs.edit().putBoolean("enabled", !enabled()).apply(); }
    public static String label() {
        return switch (state) {
            case DOWNLOADING -> LocaleController.formatString(R.string.HqUpdatePercent,percent);
            case VERIFYING -> LocaleController.getString(R.string.HqVerifying);
            case READY -> LocaleController.getString(R.string.HqUpdateInstall);
            case FAILED -> LocaleController.getString(R.string.HqRetry);
            case AVAILABLE -> LocaleController.getString(R.string.HqUpdateTitle);
            case NONE -> checking ? LocaleController.getString(R.string.HqChecking) : null;
        };
    }

    private static void transition(UpdateState next) {
        state = next;
        UpdateNotice.changed();
        notifyBar();
    }

    public static void onDismiss() {
        if (state == UpdateState.FAILED) UpdateNotice.cancel();
    }

    public static boolean openNotification(String action) {
        if (!UpdateNotice.ACTION.equals(action)) return false;
        if (update != null) show();
        else {
            pendingSheet = true;
            check(false,null);
        }
        return true;
    }

    private static File file(TLRPC.TL_help_appUpdate item) {
        return item == null ? null : new File(dir,item.url.substring(item.url.lastIndexOf('/') + 1));
    }

    private static void notifyBar() {
        NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.appUpdateAvailable);
    }
    private static void toast(int id) {
        Toast.makeText(context, LocaleController.getString(id), Toast.LENGTH_LONG).show();
    }
    private static HttpURLConnection connect(URL url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setUseCaches(false);
        c.setRequestProperty("User-Agent", "Android");
        c.setRequestProperty("Accept-Encoding", "identity");
        return c;
    }
    private static String metadata(boolean fetch) throws Exception {
        String cached = prefs.getString("release", "");
        if (!fetch) return cached;
        HttpURLConnection c = connect(new URL(API));
        c.setRequestProperty("Accept", "application/vnd.github+json");
        try {
            String tag = prefs.getString("etag", null);
            if (tag != null && !cached.isEmpty()) c.setRequestProperty("If-None-Match", tag);
            if (c.getResponseCode() == 304) return cached;
            if (c.getResponseCode() != 200) throw new IOException();
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            try (InputStream input = c.getInputStream()) {
                byte[] buf = new byte[16384];
                for (int n; (n = input.read(buf)) != -1;) {
                    if (data.size() + n > 1048576) throw new IOException();
                    data.write(buf, 0, n);
                }
            }
            String body = data.toString("UTF-8");
            new JSONObject(body).getJSONArray("assets");
            prefs.edit().putString("etag", c.getHeaderField("ETag")).putString("release", body).apply();
            return body;
        } finally { c.disconnect(); }
    }
    static final class Release {
        final TLRPC.TL_help_appUpdate item;
        final String digest;

        Release(TLRPC.TL_help_appUpdate item, String digest) {
            this.item = item;
            this.digest = digest;
        }
    }

    static Release latest(boolean fetch) throws Exception {
        String data = metadata(fetch);
        TLRPC.TL_help_appUpdate next = null;
        String sha = null;
        if (!data.isEmpty()) {
            JSONObject release = new JSONObject(data);
            JSONArray assets = release.getJSONArray("assets");
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.getJSONObject(i);
                String name = a.getString("name");
                int code = ReleasePolicy.version(name);
                if (code <= SharedConfig.buildVersion() || next != null && next.id >= code) continue;
                String url = a.getString("browser_download_url");
                sha = a.getString("digest");
                long size = a.getLong("size");
                if (!ReleasePolicy.allowed(new URL(url), false) || !url.endsWith("/" + name)
                        || !sha.matches("sha256:[0-9a-f]{64}") || size <= 0 || size > 536870912) throw new IOException();
                next = new TLRPC.TL_help_appUpdate();
                next.id = code;
                next.version = name.split("-")[1];
                next.url = url;
                next.text = ReleasePolicy.notes(release.optString("body", ""));
                next.document = new TLRPC.TL_document();
                next.document.size = size;
            }
        }
        return new Release(next, sha);
    }

    public static void check(boolean manual, Browser.Progress progress) {
        if (!manual) reportInstalled();
        long now = System.currentTimeMillis();
        boolean fetch = manual || ReleasePolicy.due(now,prefs.getLong("last",0),enabled());
        if (manual && state.busy()) {
            show();
            if (progress != null) progress.end();
            return;
        }
        if (checking || state.busy() || !fetch && restored && !pendingSheet) {
            if (manual) pendingSheet = true;
            if (progress != null) progress.end();
            return;
        }
        checking = true;
        pendingSheet |= manual;
        if (progress != null) progress.init();
        if (manual) notifyBar();
        io.execute(() -> {
            try {
                Release selected;
                boolean offline = false;
                try {
                    selected = latest(fetch);
                    if (fetch) prefs.edit().putLong("last",now).apply();
                } catch (Exception network) {
                    selected = latest(false);
                    offline = true;
                }
                final Release release = selected;
                final boolean failed = offline;
                File apk = file(release.item);
                if (apk != null && apk.isFile()) AndroidUtilities.runOnUIThread(() -> {
                    update = release.item;
                    digest = release.digest;
                    transition(UpdateState.VERIFYING);
                });
                UpdateState result = UpdateState.restore(dir,apk,release.item == null ? 0 : release.item.document.size,
                    candidate -> verified(candidate,release.digest,release.item.id));
                AndroidUtilities.runOnUIThread(() -> {
                    update = release.item;
                    digest = release.digest;
                    checking = false;
                    restored = true;
                    percent = result == UpdateState.READY ? 100 : 0;
                    loaded = result == UpdateState.READY ? release.item.document.size : 0;
                    transition(result);
                    boolean begin = startAfterCheck;
                    startAfterCheck = false;
                    if (begin && update != null) start(update);
                    if (pendingSheet) {
                        pendingSheet = false;
                        if (update == null) toast(failed ? R.string.HqCheckFailed : R.string.YourVersionIsLatest);
                        else show();
                    }
                });
            } catch (Exception invalid) {
                AndroidUtilities.runOnUIThread(() -> {
                    checking = false;
                    startAfterCheck = false;
                    if (pendingSheet) toast(R.string.HqCheckFailed);
                    pendingSheet = false;
                    notifyBar();
                });
            } finally {
                if (progress != null) AndroidUtilities.runOnUIThread(progress::end);
            }
        });
    }

    public static void show() {
        LaunchActivity a = LaunchActivity.instance;
        HqUpdateSheet current = sheet.get();
        if (a == null || a.isFinishing() || update == null || current != null && current.isShowing()) return;
        current = new HqUpdateSheet(a,update,UserConfig.selectedAccount);
        sheet = new java.lang.ref.WeakReference<>(current);
        current.show();
    }

    /** Says once that the new build is running. */
    private static void reportInstalled() {
        int now = SharedConfig.buildVersion(), before = prefs.getInt("build", 0);
        if (before == now) return;
        UpdateNotice.cancel();
        prefs.edit().putInt("build", now).apply();
        if (before > 0 && before < now) {
            Toast.makeText(context, LocaleController.formatString(R.string.HqUpdated, now), Toast.LENGTH_LONG).show();
        }
    }
    static void download(TLRPC.TL_help_appUpdate item, File target) throws Exception {
        HttpURLConnection c = connect(new URL(item.url));
        try {
            if (c.getResponseCode() == 302) {
                URL redirect = new URL(c.getHeaderField("Location"));
                if (!ReleasePolicy.allowed(redirect, true)) throw new IOException();
                c.disconnect();
                c = connect(redirect);
            }
            if (c.getResponseCode() != 200) throw new IOException();
            try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(target)) {
                byte[] buf = new byte[65536];
                long total = 0, shown = 0;
                for (int n; (n = in.read(buf)) != -1;) {
                    total += n;
                    if (total > item.document.size) throw new IOException();
                    out.write(buf, 0, n);
                    long now = android.os.SystemClock.elapsedRealtime();
                    if (now - shown >= 100 || total == item.document.size) {
                        shown = now;
                        long done = total;
                        AndroidUtilities.runOnUIThread(() -> {
                            if (update != item || state != UpdateState.DOWNLOADING) return;
                            loaded = done;
                            percent = (int) (done * 100 / item.document.size);
                            UpdateNotice.changed();
                            notifyBar();
                        });
                    }
                }
                if (total != item.document.size) throw new IOException();
            }
        } finally { c.disconnect(); }
    }
    static boolean verified(File apk, String expected, int code) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(apk)) {
            byte[] buf = new byte[65536];
            for (int n; (n = in.read(buf)) != -1;) md.update(buf, 0, n);
        }
        StringBuilder actual = new StringBuilder("sha256:");
        for (byte b : md.digest()) actual.append(String.format(java.util.Locale.US, "%02x", b & 255));
        if (!expected.equals(actual.toString())) return false;
        PackageManager pm = context.getPackageManager();
        boolean modern = android.os.Build.VERSION.SDK_INT >= 28;
        int flags = modern ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
        PackageInfo installed = pm.getPackageInfo(context.getPackageName(), flags);
        PackageInfo candidate = pm.getPackageArchiveInfo(apk.getAbsolutePath(), flags);
        if (candidate == null || !installed.packageName.equals(candidate.packageName)) return false;
        if (modern) {
            if (candidate.getLongVersionCode() != code || code <= installed.getLongVersionCode()) return false;
        } else if (candidate.versionCode != code || code <= installed.versionCode) return false;
        Signature[] ours = modern ? installed.signingInfo.getApkContentsSigners() : installed.signatures;
        Signature[] theirs = modern ? candidate.signingInfo.getApkContentsSigners() : candidate.signatures;
        return ours != null && ours.length > 0 && Arrays.equals(ours, theirs);
    }
    public static void start(TLRPC.TL_help_appUpdate item) {
        if (item == null || item != update || state.busy()) return;
        if (checking) {
            // A check is still running: the download begins as soon as it is over.
            startAfterCheck = true;
            return;
        }
        final String expected = digest;
        final boolean installing = state == UpdateState.READY;
        percent = installing ? 100 : 0;
        loaded = installing ? item.document.size : 0;
        transition(installing ? UpdateState.VERIFYING : UpdateState.DOWNLOADING);
        io.execute(() -> {
            dir.mkdirs();
            File apk = file(item);
            File tmp = new File(dir,apk.getName()+".part");
            boolean verifying = installing;
            try {
                if (!installing) {
                    download(item,tmp);
                    if (!tmp.renameTo(apk)) throw new IOException();
                    verifying = true;
                    AndroidUtilities.runOnUIThread(() -> transition(UpdateState.VERIFYING));
                }
                if (apk.length() != item.document.size || !verified(apk,expected,item.id)) throw new IOException();
                AndroidUtilities.runOnUIThread(() -> {
                    if (update != item) return;
                    transition(UpdateState.READY);
                    LaunchActivity activity = LaunchActivity.instance;
                    if (activity == null || activity.isFinishing() || ApplicationLoader.mainInterfacePaused) return;
                    try {
                        activity.startActivity(new Intent(Intent.ACTION_VIEW)
                            .setDataAndType(FileProvider.getUriForFile(context,context.getPackageName()+".provider",apk),
                                "application/vnd.android.package-archive")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
                    } catch (Exception e) { toast(R.string.HqInstallFailed); }
                });
            } catch (Exception e) {
                tmp.delete();
                apk.delete();
                final boolean invalid = verifying;
                AndroidUtilities.runOnUIThread(() -> {
                    failure = invalid ? R.string.HqUpdateCorrupt : R.string.HqUpdateNetwork;
                    transition(installing ? UpdateState.AVAILABLE : UpdateState.FAILED);
                    if (installing) toast(R.string.HqInvalidApk);
                });
            }
        });
    }
}
