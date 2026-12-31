package com.radolyn.ayugram.updates;

import java.io.*;
import java.net.*;
import java.nio.file.Files;
import java.util.*;
import org.junit.*;
import static org.junit.Assert.*;

public class ResumingFetchTest {
    private final byte[] data = new byte[300000];
    private final List<String> ranges = Collections.synchronizedList(new ArrayList<>());
    private ServerSocket server;
    private File target;
    /** How many bytes each connection gives before it breaks, the last one repeats. */
    private int[] cuts;
    private boolean ignoreRange, wrongRange;

    @Before public void start() throws Exception {
        new Random(7).nextBytes(data);
        target = File.createTempFile("fetch", ".part");
        server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        Thread thread = new Thread(() -> {
            while (!server.isClosed()) {
                try (Socket s = server.accept()) { answer(s); } catch (IOException closed) { /* The next one. */ }
            }
        });
        thread.setDaemon(true);
        thread.start();
    }

    private void answer(Socket s) throws IOException {
        BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), "US-ASCII"));
        String range = null;
        for (String line; (line = in.readLine()) != null && !line.isEmpty();) {
            if (line.startsWith("Range: ")) range = line.substring(7);
        }
        int from = range == null || ignoreRange ? 0 : Integer.parseInt(range.substring(6, range.length() - 1));
        int cut = cuts[Math.min(ranges.size(), cuts.length - 1)];
        ranges.add(String.valueOf(range));
        String head = "HTTP/1.1 " + (from > 0 ? "206 Partial" : "200 OK") + "\r\nConnection: close\r\nContent-Length: " + (data.length - from);
        if (from > 0) head += "\r\nContent-Range: bytes " + (wrongRange ? from + 1 : from) + "-" + (data.length - 1) + "/" + data.length;
        OutputStream out = s.getOutputStream();
        out.write((head + "\r\n\r\n").getBytes("US-ASCII"));
        out.write(data, from, Math.min(cut, data.length - from));
        out.flush();
    }

    @After public void stop() throws Exception {
        server.close();
        target.delete();
    }

    private void fetch() throws Exception {
        ResumingFetch.file(from -> {
            HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + server.getLocalPort() + "/f").openConnection();
            if (from > 0) c.setRequestProperty("Range", "bytes=" + from + "-");
            return c;
        }, target, data.length, 1, total -> {});
    }

    @Test public void goesOnAfterLostConnections() throws Exception {
        cuts = new int[]{100000, 50000, 50000, 50000, 50000};
        fetch();
        assertArrayEquals(data, Files.readAllBytes(target.toPath()));
        assertEquals(5, ranges.size());
        assertEquals("null", ranges.get(0));
        for (int i = 1; i < 5; i++) assertTrue(ranges.get(i).startsWith("bytes="));
    }

    @Test public void startsAgainWithoutRanges() throws Exception {
        ignoreRange = true;
        cuts = new int[]{100000, data.length};
        fetch();
        assertArrayEquals(data, Files.readAllBytes(target.toPath()));
    }

    @Test public void givesUpWithoutNewBytes() throws Exception {
        cuts = new int[]{0};
        try { fetch(); fail(); } catch (IOException expected) { }
        assertEquals(ResumingFetch.ATTEMPTS, ranges.size());
        ranges.clear();
        ignoreRange = true;
        cuts = new int[]{100000};
        try { fetch(); fail(); } catch (IOException expected) { }
        assertEquals("the same 100000 bytes are not progress", ResumingFetch.ATTEMPTS, ranges.size());
    }

    @Test public void refusesAnotherPlace() throws Exception {
        wrongRange = true;
        cuts = new int[]{100000, data.length};
        try { fetch(); fail(); } catch (IOException expected) { }
        assertEquals(100000, target.length());
    }

    @Test public void retriesOnlyLostConnections() throws Exception {
        int[] calls = {0};
        assertEquals("ok", ResumingFetch.retry(1, () -> {
            if (++calls[0] < 3) throw new SocketTimeoutException();
            return "ok";
        }));
        calls[0] = 0;
        try { ResumingFetch.retry(1, () -> { calls[0]++; throw new IOException(); }); fail(); } catch (IOException expected) { }
        assertEquals(ResumingFetch.ATTEMPTS, calls[0]);
        calls[0] = 0;
        try { ResumingFetch.retry(1, () -> { calls[0]++; throw new IllegalStateException(); }); fail(); } catch (IllegalStateException expected) { }
        assertEquals(1, calls[0]);
    }
}
