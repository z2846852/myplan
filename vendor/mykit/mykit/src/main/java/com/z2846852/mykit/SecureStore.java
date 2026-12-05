package com.z2846852.mykit;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** App-private credential storage backed by Android Keystore AES-GCM. Never export these preferences or store the plaintext in Git. */
public final class SecureStore {
    private final String alias;
    private static final int IV_BYTES = 12;
    private final SharedPreferences prefs;

    public SecureStore(Context context, String prefsName, String alias) {
        if (prefsName == null || prefsName.isEmpty() || alias == null || alias.isEmpty()) throw new IllegalArgumentException("Missing vault name");
        this.alias = alias;
        prefs = context.getApplicationContext().getSharedPreferences(prefsName, Context.MODE_PRIVATE);
    }
    public boolean contains(String name) { return prefs.contains(name); }

    private SecretKey key() throws Exception {
        synchronized (SecureStore.class) {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey existing = (SecretKey) store.getKey(alias, null);
        if (existing != null) return existing;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(alias,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build());
        return generator.generateKey();
        }
    }

    public synchronized void write(String name, String value) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        // Android Keystore keys with randomizedEncryptionRequired=true forbid a
        // caller-provided IV on encryption. Keystore must generate it.
        cipher.init(Cipher.ENCRYPT_MODE, key());
        cipher.updateAAD(name.getBytes(StandardCharsets.UTF_8));
        byte[] ct = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
        byte[] iv = cipher.getIV();
        // Store the random IV followed by authenticated ciphertext.
        if (iv == null || iv.length != IV_BYTES) {
            throw new IllegalStateException("Unexpected Android Keystore GCM IV length");
        }
        byte[] all = new byte[iv.length + ct.length];
        System.arraycopy(iv, 0, all, 0, iv.length);
        System.arraycopy(ct, 0, all, iv.length, ct.length);
        if (!prefs.edit().putString(name, Base64.encodeToString(all, Base64.NO_WRAP)).commit()) throw new IllegalStateException("Cannot persist encrypted credential");
    }

    public synchronized String read(String name) throws Exception {
        String encoded = prefs.getString(name, null);
        if (encoded == null) return null;
        byte[] all = Base64.decode(encoded, Base64.DEFAULT);
        if (all.length < IV_BYTES + 16) throw new IllegalStateException("Corrupt local data");
        byte[] iv = new byte[IV_BYTES];
        byte[] ct = new byte[all.length - IV_BYTES];
        System.arraycopy(all, 0, iv, 0, IV_BYTES);
        System.arraycopy(all, IV_BYTES, ct, 0, ct.length);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, iv));
        cipher.updateAAD(name.getBytes(StandardCharsets.UTF_8));
        return new String(cipher.doFinal(ct), StandardCharsets.UTF_8);
    }

    public synchronized void delete(String name) {
        prefs.edit().remove(name).apply();
    }

    public synchronized void clear() {
        prefs.edit().clear().apply();
    }
}
