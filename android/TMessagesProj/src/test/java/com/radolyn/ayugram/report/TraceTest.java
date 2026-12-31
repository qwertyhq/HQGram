package com.radolyn.ayugram.report;

import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import static org.junit.Assert.*;

public class TraceTest {
    @Test public void anrTakesOnlyMainFrames() throws Exception {
        String trace = "Cmd line: private\n\"worker\" tid=2\n  at test.Bad.before(Bad.java:1)\n\n"
                + "\"main\" prio=5 tid=1 Native\n  | group=\"private\"\n"
                + "  native: #00 pc 123456 /system/lib/libsecret.so (private)\n"
                + "  at android.os.Looper.loop(Looper.java:123)\n  - locked <private>\n"
                + "  at example.Main.run(Native method)\n\"private\" tid=3\n  at example.Bad.after(Bad.java:2)";
        String result = Traces.anr(new ByteArrayInputStream(bytes(trace)));
        assertTrue(result.contains("android.os.Looper.loop:123"));
        assertTrue(result.contains("example.Main.run"));
        assertFalse(result.contains("private") || result.contains("Bad") || result.contains("/system"));
    }

    @Test public void tombstoneUsesOnlyCrashingThreadAndRelativePc() throws Exception {
        byte[] frame = join(num(1, 42), num(2, 55), field(4, bytes("test::run")), field(6, bytes("/data/private/libtest.so")));
        byte[] target = join(field(2, bytes("private")), field(4, frame));
        byte[] trace = join(field(14, bytes("private")), field(16, join(num(1, 4), field(2, target))),
                num(6, 4), field(10, field(2, bytes("SIGABRT"))),
                field(16, join(num(1, 5), field(2, field(4, field(6, bytes("libother.so")))))));
        String result = Traces.nativeCrash(new ByteArrayInputStream(trace));
        assertTrue(result.contains("SIGABRT"));
        assertTrue(result.contains("libtest.so + 0x2a test::run"));
        assertFalse(result.contains("private") || result.contains("libother") || result.contains("0x37"));
    }

    @Test(expected = IOException.class) public void rejectsTruncatedTombstone() throws Exception {
        Traces.nativeCrash(new ByteArrayInputStream(new byte[]{82, 127, 0}));
    }

    @Test public void noFallbackToOtherThreadsOrAbortMessage() throws Exception {
        assertEquals("", Traces.anr(new ByteArrayInputStream(bytes("\"worker\" tid=2\n  at test.Bad.before(Bad.java:1)"))));
        byte[] trace = join(field(10, num(1, 11)), field(14, bytes("private")),
                field(16, join(num(1, 3), field(2, field(4, field(6, bytes("libother.so")))))));
        assertEquals("signal 11", Traces.nativeCrash(new ByteArrayInputStream(trace)));
    }

    @Test public void rejectsInvalidSymbolsAndPrivateFileNames() throws Exception {
        byte[] hidden = join(field(4, bytes("private@example.org")), field(6, bytes("/data/owner/private.txt")));
        byte[] shown = join(field(4, bytes("https://private.org")), field(6, bytes("/data/owner/libok.so")));
        byte[] thread = join(field(4, hidden), field(4, shown));
        byte[] trace = join(num(6, 8), field(16, join(num(1, 8), field(2, thread))));
        assertEquals("\n  libok.so + 0x0", Traces.nativeCrash(new ByteArrayInputStream(trace)));
    }

    private static byte[] bytes(String s) { return s.getBytes(StandardCharsets.UTF_8); }
    private static byte[] num(int id, int value) { return new byte[]{(byte)(id << 3), (byte)value}; }
    private static byte[] field(int id, byte[] value) throws Exception {
        int tag = (id << 3) | 2;
        return join(tag < 128 ? new byte[]{(byte)tag} : new byte[]{(byte)tag, 1}, new byte[]{(byte)value.length}, value);
    }
    private static byte[] join(byte[]... parts) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) out.write(part);
        return out.toByteArray();
    }
}
