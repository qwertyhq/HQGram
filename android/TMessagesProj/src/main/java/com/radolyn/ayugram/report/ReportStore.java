package com.radolyn.ayugram.report;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

final class ReportStore {
    static final int MAX_ENTRY = 11 * 1024;
    static final String NAME = "hqgram-report.txt";
    static final long KEEP = 30L * 86400000;
    private final File dir;
    private final File pending;

    ReportStore(File dir) {
        this.dir = dir;
        dir.mkdirs();
        pending = new File(dir, "pending");
    }

    // Only the dying thread writes this slot. No executor, locks or directory scans.
    void crash(Thread thread, Throwable error) throws IOException {
        write(pending, Redactor.crash(thread.getName(), error));
    }

    void recover() throws IOException {
        if (pending.isFile()) {
            long time = pending.lastModified();
            if (time >= System.currentTimeMillis() - KEEP && pending.length() > 0) {
                add(new Report.Event(time, false, read(pending)));
            }
            pending.delete();
        }
        prune();
    }

    private static void write(File file, String text) throws IOException {
        try (FileOutputStream stream = new FileOutputStream(file)) {
            stream.write(Report.limit(text, MAX_ENTRY).getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String read(File file) throws IOException {
        byte[] data = new byte[(int)Math.min(file.length(), MAX_ENTRY)];
        try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
            in.readFully(data);
        }
        return new String(data, StandardCharsets.UTF_8);
    }

    void add(Report.Event event) throws IOException {
        if (event.time < System.currentTimeMillis() - KEEP) return;
        write(new File(dir, (event.freeze ? "f" : "c") + event.time), event.text);
        prune();
    }

    private File[] prune() {
        File[] files = dir.listFiles((d, name) -> name.matches("[cf][0-9]{13}"));
        if (files == null) return new File[0];
        Arrays.sort(files, (a, b) -> b.getName().compareTo(a.getName()));
        int crashes = 0, freezes = 0;
        long oldest = System.currentTimeMillis() - KEEP;
        for (File file : files) {
            String name = file.getName();
            if (Long.parseLong(name.substring(1)) < oldest ||
                    (name.startsWith("f") ? ++freezes > Report.FREEZES : ++crashes > Report.CRASHES)) file.delete();
        }
        return files;
    }

    List<Report.Event> read() throws IOException {
        List<Report.Event> events = new ArrayList<>();
        for (File file : prune()) {
            if (!file.isFile()) continue;
            String name = file.getName();
            events.add(new Report.Event(Long.parseLong(name.substring(1)), name.startsWith("f"), read(file)));
        }
        return events;
    }

    long unseenCrash() {
        long shown = cursor("shown");
        for (File file : prune()) {
            String name = file.getName();
            if (!name.startsWith("c") || !file.isFile()) continue;
            long time = Long.parseLong(name.substring(1));
            if (time > shown) return time;
        }
        return 0;
    }

    void shown(long time) throws IOException {
        mark("shown", time);
    }

    long cursor(String name) {
        try {
            return Long.parseLong(read(new File(dir, name)));
        } catch (IOException | NumberFormatException ignored) {
            return 0;
        }
    }

    void mark(String name, long time) throws IOException {
        write(new File(dir, name), Long.toString(time));
    }

    void clear() throws IOException {
        mark("imported", System.currentTimeMillis());
        for (File file : prune()) {
            if (file.exists() && !file.delete()) throw new IOException();
        }
        if (pending.exists() && !pending.delete()) throw new IOException();
    }

    static void cleanShares(File cache, boolean all) {
        File[] dirs = new File(cache, "report-share").listFiles();
        if (dirs == null) return;
        for (File folder : dirs) {
            File file = new File(folder, NAME);
            if (all || file.lastModified() < System.currentTimeMillis() - KEEP) {
                file.delete();
                folder.delete();
            }
        }
    }

    static void export(File file, String snapshot) throws IOException {
        try (FileOutputStream stream = new FileOutputStream(file)) {
            stream.write(snapshot.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            file.delete();
            throw e;
        }
    }
}
