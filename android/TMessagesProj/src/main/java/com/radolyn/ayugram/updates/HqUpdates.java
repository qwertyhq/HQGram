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
    public static boolean checking, downloading, verifying, paused;
    public static int percent;
    public static TLRPC.TL_help_appUpdate update;
    public static long loaded;
    private static String digest;

    public static boolean enabled() { return prefs.getBoolean("enabled", true); }
    public static void toggle() { prefs.edit().putBoolean("enabled", !enabled()).apply(); }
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
        long now = System.currentTimeMillis();
        boolean fetch = manual || ReleasePolicy.due(now, prefs.getLong("last", 0), enabled());
        if (!manual) reportInstalled();
        if (manual && downloading) show();
        if (checking || downloading || (!fetch && (update != null || !enabled()))) {
            if (progress != null) progress.end();
            return;
        }
        checking = true;
        if (manual) notifyBar();
        if (progress != null) progress.init();
        if (fetch) prefs.edit().putLong("last", now).apply();
        io.execute(() -> {
            try {
                File[] files = dir.listFiles();
                if (files != null) for (File f : files) {
                    if (f.getName().endsWith(".part") || ReleasePolicy.version(f.getName()) <= SharedConfig.buildVersion()) f.delete();
                }
                Release release = latest(fetch);
                AndroidUtilities.runOnUIThread(() -> {
                    update = release.item;
                    digest = release.digest;
                    notifyBar();
                    if (manual) {
                        if (update == null) toast(R.string.YourVersionIsLatest);
                        else show();
                    }
                });
            } catch (Exception e) {
                if (manual) AndroidUtilities.runOnUIThread(() -> toast(R.string.HqCheckFailed));
            } finally {
                AndroidUtilities.runOnUIThread(() -> {
                    checking = false;
                    if (manual) notifyBar();
                    if (progress != null) progress.end();
                });
            }
        });
    }
    public static void show() {
        LaunchActivity a = LaunchActivity.instance;
        if (a != null && !a.isFinishing() && update != null)
            new HqUpdateSheet(a, update, UserConfig.selectedAccount).show();
    }
    /** Says once that the new build is running. */
    private static void reportInstalled() {
        int now = SharedConfig.buildVersion(), before = prefs.getInt("build", 0);
        if (before == now) return;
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
                            loaded = done;
                            percent = (int) (done * 100 / item.document.size);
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
        if (item != update || checking || downloading) return;
        final String expected = digest;
        downloading = true;
        paused = false;
        percent = 0;
        loaded = 0;
        notifyBar();
        io.execute(() -> {
            dir.mkdirs();
            File apk = new File(dir, item.url.substring(item.url.lastIndexOf('/') + 1));
            File tmp = new File(dir, apk.getName() + ".part");
            boolean checked = false;
            try {
                if (!apk.exists()) {
                    download(item, tmp);
                    if (!tmp.renameTo(apk)) throw new IOException();
                }
                checked = true;
                AndroidUtilities.runOnUIThread(() -> { verifying = true; notifyBar(); });
                if (!verified(apk, expected, item.id)) throw new IOException();
                AndroidUtilities.runOnUIThread(() -> {
                    try {
                        context.startActivity(new Intent(Intent.ACTION_VIEW)
                            .setDataAndType(FileProvider.getUriForFile(context, context.getPackageName() + ".provider", apk),
                                "application/vnd.android.package-archive")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK));
                    } catch (Exception e) { toast(R.string.HqInstallFailed); }
                });
            } catch (Exception e) {
                tmp.delete();
                apk.delete();
                boolean invalid = checked;
                AndroidUtilities.runOnUIThread(() -> {
                    paused = true;
                    toast(invalid ? R.string.HqInvalidApk : R.string.HqPaused);
                });
            } finally {
                AndroidUtilities.runOnUIThread(() -> { downloading = verifying = false; notifyBar(); });
            }
        });
    }
}
