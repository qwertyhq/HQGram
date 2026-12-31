package com.radolyn.ayugram.report;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

public class ReportTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void privateValuesAreMasked() {
        for (String value : new String[]{"12345", "-100123456789", "+7 (999) 123-45-67", "/data/user/0/files/a.txt",
                "C:\\Users\\John\\file", "user@example.org", "https://example.org/a?b=1", "proxy.example.com:443",
                "127.0.0.1:8080", "[2001:db8::1]", "tg://resolve?domain=test", "A1bcdefghijklmnopqrstuvwxyz",
                "\"Chat name\"", "'Alice'", "«John Smith»", "“private”", "@user", "token=abc", "Alice", "hello world"}) {
            assertEquals(value, "<…>", Redactor.message(value));
        }
        assertEquals("Invalid index <…>", Redactor.message("Invalid index 123456"));
    }

    @Test public void crashContainsOnlyCodeAndSafeDetails() {
        Throwable inner = new IllegalArgumentException("Invalid index 987654");
        Throwable outer = new IllegalStateException("journal of Alice", inner);
        StackTraceElement[] frames = new StackTraceElement[70];
        java.util.Arrays.fill(frames, new StackTraceElement("com.example.Test", "run", "/data/Alice.java", 17));
        outer.setStackTrace(frames);
        inner.setStackTrace(frames);
        String result = Redactor.crash("Alice 123456", outer);
        assertTrue(result.contains("Caused by: java.lang.IllegalArgumentException"));
        assertTrue(result.contains("Invalid index <…>"));
        assertFalse(result.contains("Alice"));
        assertFalse(result.contains("123456"));
        assertEquals(120, result.split("Test.run", -1).length - 1);
    }

    @Test public void reportFitsUtf8AndKeepsNewestOfEachKind() {
        List<Report.Event> events = new ArrayList<>();
        for (int i = 1; i <= 16; i++) {
            for (boolean freeze : new boolean[]{true, false}) {
                events.add(new Report.Event(i * 1000L, freeze, (freeze ? "stall" : "crash") + i + " " + "…".repeat(9000)));
            }
        }
        Collections.shuffle(events);
        String text = Report.build("HQGram 1\n", events);
        assertTrue(text.startsWith("HQGram 1"));
        assertTrue(text.getBytes(StandardCharsets.UTF_8).length <= 65536);
        assertTrue(text.contains("crash12 ") && text.contains("stall7 "));
        assertFalse(text.contains("crash11 ") || text.contains("stall6 "));
        assertTrue(text.indexOf("crash16 ") < text.indexOf("crash15 "));
        assertFalse(text.contains("\ufffd"));
    }

    @Test public void storagePrunesAndDoesNotReplayClearedCrashes() throws Exception {
        File dir = temp.newFolder();
        ReportStore store = new ReportStore(dir);
        long now = System.currentTimeMillis();
        store.add(new Report.Event(now - 31L * 86400000, false, "expired"));
        assertTrue(store.read().isEmpty());
        for (int i = 0; i < 20; i++) {
            store.add(new Report.Event(now - i, false, "x".repeat(20000)));
            store.add(new Report.Event(now - i, true, "y".repeat(20000)));
        }
        assertEquals(15, store.read().size());
        long bytes = 0;
        for (File file : dir.listFiles()) bytes += file.length();
        assertTrue(bytes <= 256 * 1024);
        store.clear();
        assertTrue(store.read().isEmpty());
        assertTrue(new ReportStore(dir).cursor("imported") >= now);
    }

    @Test public void sanitizesBeforeSavingAndShowsOnceAcrossRestarts() throws Exception {
        File dir = temp.newFolder();
        ReportStore store = new ReportStore(dir);
        store.crash(new Thread("Alice"), new RuntimeException("Alice private@example.org /data/secret"));
        String raw = new String(Files.readAllBytes(new File(dir, "pending").toPath()), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(raw.contains("RuntimeException: <…>"));
        assertFalse(raw.contains("Alice") || raw.contains("example.org") || raw.contains("/data/"));
        store = new ReportStore(dir);
        store.recover();
        long time = store.unseenCrash();
        assertTrue(time > 0);
        assertEquals(1, store.read().size());
        store.shown(time);
        store = new ReportStore(dir);
        store.recover();
        store.add(new Report.Event(time + 1, true, "freeze"));
        assertEquals(0, store.unseenCrash());
        store.add(new Report.Event(time + 2, false, "ANR"));
        assertEquals(time + 2, store.unseenCrash());
        store.clear();
        assertEquals(0, store.unseenCrash());
    }

    @Test public void sharedCopyExpiresAndCanBeCleared() throws Exception {
        File cache = temp.newFolder();
        File share = new File(cache, "report-share/session");
        assertTrue(share.mkdirs());
        File file = new File(share, ReportStore.NAME);
        assertTrue(file.createNewFile());
        ReportStore.cleanShares(cache, false);
        assertTrue(file.exists());
        assertTrue(file.setLastModified(System.currentTimeMillis() - ReportStore.KEEP - 1));
        ReportStore.cleanShares(cache, false);
        assertFalse(file.exists());
        assertTrue(share.mkdirs());
        assertTrue(file.createNewFile());
        ReportStore.cleanShares(cache, true);
        assertFalse(file.exists());
    }

    @Test public void fitsNonAsciiWithoutCuttingCodePoints() {
        assertEquals("a\n...", Report.limit("a😀bbb", 6));
        assertEquals("a😀\n...", Report.limit("a😀bbbbbb", 9));
        assertEquals("HQGram", Report.build("HQGram", Collections.emptyList()));
    }

    @Test public void exportedBytesAreExactlyThePreview() throws Exception {
        String header = "HQGram 1 (build 2), Telegram 3";
        String preview = Report.build(header, Collections.singletonList(
                new Report.Event(1000, false, "Java crash: <…>\n" + "frame\n".repeat(12000))));
        File file = temp.newFile(ReportStore.NAME);
        ReportStore.export(file, preview);
        assertArrayEquals(preview.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(file.toPath()));
        assertTrue(file.length() <= 65536 && file.length() > 64000);
        assertTrue(preview.contains("1970-01-01 00:00:01 UTC"));
    }
}
