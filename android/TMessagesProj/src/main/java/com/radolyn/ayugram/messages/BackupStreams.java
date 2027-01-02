package com.radolyn.ayugram.messages;

import com.google.crypto.tink.subtle.AesGcmHkdfStreaming;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.Arrays;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

final class BackupStreams {
    private static final int MAGIC = 0x48514201;
    private static AesGcmHkdfStreaming cipher(char[] password, byte[] salt) throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(password, salt, 650000, 256);
        try {
            byte[] key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).getEncoded();
            try { return new AesGcmHkdfStreaming(key, "HmacSha256", 32, 65536, 0); }
            finally { Arrays.fill(key, (byte)0); }
        } finally { spec.clearPassword(); }
    }
    static DataOutputStream output(OutputStream raw, char[] password) throws Exception {
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(raw));
        out.writeInt(MAGIC);
        out.writeBoolean(password.length > 0);
        if (password.length == 0) return out;
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        out.write(salt);
        return new DataOutputStream(cipher(password, salt).newEncryptingStream(out, salt));
    }
    static DataInputStream input(InputStream raw, char[] password) throws Exception {
        DataInputStream in = new DataInputStream(new BufferedInputStream(raw));
        if (in.readInt() != MAGIC || in.readUnsignedByte() != (password.length == 0 ? 0 : 1)) throw new IOException();
        if (password.length == 0) return in;
        byte[] salt = new byte[16];
        in.readFully(salt);
        return new DataInputStream(cipher(password, salt).newDecryptingStream(in, salt));
    }
    /** One path element. The extension comes from the sender in any language, so only what FileLoader.fixFileName removes is refused. */
    static boolean safeName(String name) {
        return name.matches("[^.\\x00-\\x1f\\x7f\\u202e<>:\"/\\\\|?*][^\\x00-\\x1f\\x7f\\u202e<>:\"/\\\\|?*]*")
                && !name.contains("..") && name.getBytes(StandardCharsets.UTF_8).length <= 255;
    }
}
