package com.radolyn.ayugram.messages;

import java.io.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class BackupStreamsTest {
    @Test public void paths() {
        for (String s : new String[]{"../a","/etc/file","a/../b","..","a\\b","*"}) assertFalse(BackupStreams.safeName(s));
        assertTrue(BackupStreams.safeName("4_10.mp4"));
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
