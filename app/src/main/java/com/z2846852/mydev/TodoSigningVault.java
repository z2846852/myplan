package com.z2846852.mydev;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** One signing identity, excluded from backup and protected by the device's Android Keystore. */
final class TodoSigningVault {
    private static final String KEY_ALIAS = "myplan_mytodo_signer_v1";
    private static final byte[] AAD = "myplan:mytodo:signer:v1".getBytes(StandardCharsets.US_ASCII);
    private static final Object LOCK = new Object();
    private static final int IV_SIZE = 12;
    private static final int MAX_RECORD = 16 * 1024;
    private final AtomicFile record;

    TodoSigningVault(Context context) {
        record = new AtomicFile(new File(context.getNoBackupFilesDir(), "mytodo-signer-v1"));
    }

    TodoSigningBundle load() throws Exception {
        synchronized (LOCK) {
            return loadLocked();
        }
    }

    TodoSigningBundle loadOrCreate() throws Exception {
        synchronized (LOCK) {
            TodoSigningBundle current = loadLocked();
            if (current != null) return current; // Also guards concurrent UI recreation.
            try (TodoSigningBundle fresh = TodoSigningBundle.generate()) {
                persist(fresh);
                TodoSigningBundle persisted = loadLocked();
                if (persisted == null) throw new IOException("Signing record was not committed");
                if (!persisted.fingerprint().equals(fresh.fingerprint())) {
                    persisted.close();
                    throw new IOException("Signing record did not roundtrip");
                }
                return persisted;
            }
        }
    }

    private TodoSigningBundle loadLocked() throws Exception {
        byte[] encrypted;
        try (FileInputStream file = record.openRead();
             ByteArrayOutputStream data = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096]; // Ciphertext, not key material.
            for (int count; (count = file.read(buffer)) != -1; ) {
                if (data.size() + count > MAX_RECORD) throw new IOException("Signing record too large");
                data.write(buffer, 0, count);
            }
            encrypted = data.toByteArray();
        } catch (FileNotFoundException absent) {
            File base = record.getBaseFile();
            // Missing is different from an existing record that became unreadable.
            if (base.exists() || new File(base.getPath() + ".bak").exists()) throw absent;
            return null;
        }
        if (encrypted.length < IV_SIZE + 16) throw new IOException("Invalid signing record");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(128, encrypted, 0, IV_SIZE));
        cipher.updateAAD(AAD);
        byte[] plaintext = cipher.doFinal(encrypted, IV_SIZE, encrypted.length - IV_SIZE);
        try {
            return TodoSigningBundle.fromPayload(plaintext);
        } finally {
            Arrays.fill(plaintext, (byte) 0);
        }
    }

    private void persist(TodoSigningBundle bundle) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key(true)); // Android Keystore allocates a fresh IV.
        cipher.updateAAD(AAD);
        byte[] iv = cipher.getIV();
        if (iv == null || iv.length != IV_SIZE) throw new IOException("Unexpected GCM IV length");
        byte[] plaintext = bundle.payload();
        byte[] encrypted;
        try {
            encrypted = cipher.doFinal(plaintext);
        } finally {
            Arrays.fill(plaintext, (byte) 0);
        }
        FileOutputStream file = null;
        try {
            file = record.startWrite();
            file.write(iv);
            file.write(encrypted);
            record.finishWrite(file);
        } catch (Exception failed) {
            if (file != null) record.failWrite(file);
            throw failed;
        }
    }

    private SecretKey key(boolean allowCreate) throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey old = (SecretKey) store.getKey(KEY_ALIAS, null);
        if (old != null) return old;
        if (!allowCreate) throw new IOException("Local signing storage key unavailable");
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build());
        return generator.generateKey();
    }
}
