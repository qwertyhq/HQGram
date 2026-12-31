package com.radolyn.ayugram.report;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class Traces {
    private static final Pattern JAVA = Pattern.compile("at ([\\w.$<>-]+)\\([^():]*+(?::(\\d{1,5}))?\\)");
    private static final Pattern NATIVE = Pattern.compile("(?:native: )?#\\d+\\s+pc\\s+([0-9a-fA-F]{1,16})\\s+(\\S+)(?:\\s+.*)?");
    private static final Pattern LIBRARY = Pattern.compile("lib[\\w.+-]{1,90}\\.so|[\\w-]{1,64}\\.oat|base\\.apk");
    private static final Pattern SYMBOL = Pattern.compile("[\\w:$~.<> ,()*&+\\[\\]-]{1,160}");

    static String anr(InputStream input) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
        StringBuilder stack = new StringBuilder();
        boolean main = false;
        int frames = 0;
        for (int i = 0; i < 8192 && frames < 60 && stack.length() < ReportStore.MAX_ENTRY; i++) {
            String line = readLine(reader);
            if (line == null) break;
            line = line.trim();
            if (!main) {
                main = line.startsWith("\"main\" ") && line.contains("tid=");
                continue;
            }
            if (line.isEmpty() || line.startsWith("\"") || line.startsWith("-----")) break;
            Matcher java = JAVA.matcher(line);
            Matcher nativeFrame = NATIVE.matcher(line);
            if (java.matches()) {
                stack.append("\n  at ").append(Redactor.code(java.group(1)));
                if (java.group(2) != null) stack.append(':').append(java.group(2));
                frames++;
            } else if (nativeFrame.matches()) {
                appendFrame(stack, nativeFrame.group(2), nativeFrame.group(1), null);
                frames++;
            }
        }
        return stack.toString();
    }

    private static String readLine(BufferedReader reader) throws IOException {
        StringBuilder line = new StringBuilder();
        while (line.length() < 4096) {
            int c = reader.read();
            if (c == -1 && line.length() == 0) return null;
            if (c == -1 || c == '\n') return line.toString();
            line.append((char)c);
        }
        return null;
    }

    private static void appendFrame(StringBuilder out, String path, String offset, String symbol) {
        String library = path.substring(path.lastIndexOf('/') + 1);
        if (!LIBRARY.matcher(library).matches()) return;
        out.append("\n  ").append(library).append(" + 0x").append(offset);
        if (symbol != null && SYMBOL.matcher(symbol).matches()) out.append(' ').append(symbol);
    }

    // debuggerd/proto/tombstone.proto. Look up the crashing tid before reading the thread map.
    static String nativeCrash(InputStream input) throws IOException {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        byte[] chunk = new byte[16384];
        for (int n; (n = input.read(chunk)) != -1;) {
            if (data.size() + n > 8 * 1024 * 1024) throw new IOException();
            data.write(chunk, 0, n);
        }
        ByteBuffer tombstone = ByteBuffer.wrap(data.toByteArray());
        long tid = 0;
        String signal = "";
        for (Proto p = new Proto(tombstone.duplicate()); p.next();) {
            if (p.tag == 6 * 8) tid = p.number;
            if (p.tag == 10 * 8 + 2) {
                for (Proto s = new Proto(p.bytes); s.next();) {
                    if (s.tag == 8 && signal.isEmpty() && s.number > 0 && s.number <= 64) signal = "signal " + s.number;
                    if (s.tag == 18 && s.text().matches("SIG[A-Z0-9]{2,12}")) signal = s.text();
                }
            }
        }
        StringBuilder result = new StringBuilder(signal);
        if (tid == 0) return signal;
        for (Proto p = new Proto(tombstone); p.next();) {
            if (p.tag != 16 * 8 + 2) continue;
            long key = 0;
            ByteBuffer thread = null;
            for (Proto entry = new Proto(p.bytes); entry.next();) {
                if (entry.tag == 8) key = entry.number;
                if (entry.tag == 18) thread = entry.bytes;
            }
            if (key != tid || thread == null) continue;
            int frames = 0;
            for (Proto t = new Proto(thread); t.next() && frames < 60 && result.length() < ReportStore.MAX_ENTRY;) {
                if (t.tag != 34) continue;
                long relativePc = 0;
                String library = "", function = "";
                for (Proto frame = new Proto(t.bytes); frame.next();) {
                    if (frame.tag == 8) relativePc = frame.number;
                    if (frame.tag == 34) function = frame.text();
                    if (frame.tag == 50) library = frame.text();
                }
                appendFrame(result, library, Long.toHexString(relativePc), function);
                frames++;
            }
            break;
        }
        return result.toString();
    }

    private static final class Proto {
        final ByteBuffer input;
        long tag, number;
        ByteBuffer bytes;

        Proto(ByteBuffer input) { this.input = input; }

        boolean next() throws IOException {
            if (!input.hasRemaining()) return false;
            tag = varint();
            if (tag < 8 || tag > 0xffffffffL) throw new IOException();
            switch ((int)tag & 7) {
                case 0 -> number = varint();
                case 1 -> skip(8);
                case 2 -> {
                    long length = varint();
                    bytes = input.slice();
                    skip(length);
                    bytes.limit((int)length);
                }
                case 5 -> skip(4);
                default -> throw new IOException();
            }
            return true;
        }

        private void skip(long count) throws IOException {
            if (count < 0 || count > input.remaining()) throw new EOFException();
            input.position(input.position() + (int)count);
        }

        private long varint() throws IOException {
            long value = 0;
            for (int shift = 0; shift < 64 && input.hasRemaining(); shift += 7) {
                int b = input.get() & 255;
                value |= (long)(b & 127) << shift;
                if (b < 128) return value;
            }
            throw new IOException();
        }

        String text() {
            return bytes.remaining() > 1024 ? "" : StandardCharsets.UTF_8.decode(bytes.duplicate()).toString();
        }
    }
}
