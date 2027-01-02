package com.radolyn.ayugram.ai;

import android.security.keystore.*;
import android.util.AtomicFile;
import com.google.gson.JsonObject;
import org.telegram.messenger.ApplicationLoader;
import java.io.*;
import java.security.KeyStore;
import java.util.Arrays;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import static java.nio.charset.StandardCharsets.UTF_8;

final class Vault implements Account.Store {
    private static final String ALIAS = "HQGram.ChatGPT";
    private final AtomicFile file = new AtomicFile(new File(
        ApplicationLoader.applicationContext.getNoBackupFilesDir(), "assistant.bin"));

    private static KeyStore keys() throws Exception {
        KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        return keys;
    }

    private static SecretKey key(boolean create) throws Exception {
        SecretKey existing = (SecretKey) keys().getKey(ALIAS,null);
        if (existing != null || !create) return existing;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build());
        return generator.generateKey();
    }

    private boolean missing() {
        String base=file.getBaseFile().getPath();
        for (String path:new String[]{base,base+".bak"}) try {
            android.system.Os.stat(path);
            return false;
        } catch (android.system.ErrnoException e) {
            if (e.errno!=android.system.OsConstants.ENOENT) return false;
        }
        return true;
    }

    @Override public JsonObject load() {
        try {
            byte[] data = file.readFully();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,key(false),new GCMParameterSpec(128,Arrays.copyOf(data,12)));
            return Http.json(cipher.doFinal(data,12,data.length-12));
        } catch (FileNotFoundException empty) {
            return missing()?new JsonObject():null;
        } catch (Exception invalid) {
            // A temporarily unavailable keystore must not cost the owner their conversations.
            return null;
        }
    }

    @Override public void save(JsonObject record) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        // Never replace a temporarily inaccessible key while there is still data encrypted with it.
        cipher.init(Cipher.ENCRYPT_MODE,key(missing()));
        byte[] ciphertext = cipher.doFinal(record.toString().getBytes(UTF_8));
        FileOutputStream out = file.startWrite();
        try {
            out.write(cipher.getIV());
            out.write(ciphertext);
            out.getFD().sync();
            file.finishWrite(out);
        } catch (Exception failed) {
            file.failWrite(out);
            throw failed;
        }
    }

    @Override public void erase() {
        file.delete();
        try { keys().deleteEntry(ALIAS); } catch (Exception ignored) { }
    }
}
