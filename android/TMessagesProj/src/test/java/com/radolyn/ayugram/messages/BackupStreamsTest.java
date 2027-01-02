package com.radolyn.ayugram.messages;

import java.io.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class BackupStreamsTest {
    @Test public void paths() {
        for (String s : new String[]{"../a","/etc/file","a/../b","..","a\\b","*"}) assertFalse(BackupStreams.safeName(s));
        assertTrue(BackupStreams.safeName("4_10.mp4"));
    }
    @Test public void extensionsInAnyLanguageAreKept() {
        for (String s : new String[]{"2_5.док","2_5.03 итог","2_5.pdf (1)","-7_12.jpg","2_5"}) assertTrue(s, BackupStreams.safeName(s));
        for (String s : new String[]{"",".rows","a\u0000b","a\nb","a\u202Eb","a:b","2_5." + "д".repeat(130)}) assertFalse(s, BackupStreams.safeName(s));
    }
    @Test public void encryptedStream() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = BackupStreams.output(bytes, "password".toCharArray())) {
            out.write(new byte[131072]);
            out.writeUTF("Ёж");
        }
        byte[] data = bytes.toByteArray();
        try (DataInputStream in = BackupStreams.input(new ByteArrayInputStream(data), "password".toCharArray())) {
            in.readFully(new byte[131072]);
            assertEquals("Ёж", in.readUTF());
            assertEquals(-1, in.read());
        }
        for (String password : new String[]{"wrong","password"}) {
            if (password.equals("password")) data[data.length-1] ^= 1;
            try (DataInputStream in = BackupStreams.input(new ByteArrayInputStream(data), password.toCharArray())) {
                in.readFully(new byte[131072]);
                fail();
            } catch (IOException expected) {}
        }
    }
}
