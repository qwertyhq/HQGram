package com.radolyn.ayugram.updates;

import java.io.*;
import java.net.HttpURLConnection;

/** Network work that survives a lost connection: a VPN may swallow one, a fresh one usually works. */
final class ResumingFetch {
    static final int ATTEMPTS = 5;

    interface Call<T> { T run() throws Exception; }
    interface Source { HttpURLConnection open(long from) throws IOException; }
    interface Progress { void at(long total); }

    static <T> T retry(long pause, Call<T> call) throws Exception {
        for (int attempt = 1;; attempt++) {
            try { return call.run(); }
            catch (IOException lost) {
                if (attempt >= ATTEMPTS) throw lost;
                Thread.sleep(pause);
            }
        }
    }

    /** Goes on from where the last connection stopped, gives up after several in a row without new bytes. */
    static void file(Source source, File target, long size, long pause, Progress progress) throws Exception {
        long from = 0, best = 0;
        for (int failed = 0;;) {
            try {
                part(source, target, from, size, progress);
                return;
            } catch (IOException lost) {
                from = target.length();
                if (from > best) {
                    best = from;
                    failed = 0;
                }
                if (++failed >= ATTEMPTS) throw lost;
                Thread.sleep(pause);
            }
        }
    }

    private static void part(Source source, File target, long from, long size, Progress progress) throws IOException {
        HttpURLConnection c = source.open(from);
        try {
            int status = c.getResponseCode();
            boolean resumed = from > 0 && status == 206
                    && ("bytes " + from + "-" + (size - 1) + "/" + size).equals(c.getHeaderField("Content-Range"));
            if (!resumed && status != 200) throw new IOException();
            long total = resumed ? from : 0;
            try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(target, resumed)) {
                byte[] buf = new byte[65536];
                for (int n; (n = in.read(buf)) != -1;) {
                    if (total + n > size) throw new IOException();
                    out.write(buf, 0, n);
                    total += n;
                    progress.at(total);
                }
            }
            if (total != size) throw new IOException();
        } finally { c.disconnect(); }
    }

    private ResumingFetch() {}
}
