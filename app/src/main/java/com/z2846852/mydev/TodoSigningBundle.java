package com.z2846852.mydev;

import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.Provider;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.security.spec.RSAKeyGenParameterSpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.concurrent.TimeUnit;

import javax.security.auth.x500.X500Principal;

/** In-memory material for My Todo's first APK signing identity only. */
final class TodoSigningBundle implements AutoCloseable {
    static final String ALIAS = "mytodo";
    static final String KEYSTORE_FIELD = "MYTODO_KEYSTORE_B64";
    static final String PASSWORD_FIELD = "MYTODO_KEY_PASSWORD";
    static final String FINGERPRINT_FIELD = "MYTODO_SIGNER_SHA256";
    private static final String HEX = "0123456789abcdef";
    private static final int PAYLOAD_VERSION = 1;
    private static final int PASSWORD_LENGTH = 48;
    private static final int FINGERPRINT_LENGTH = 64;
    private static final int MAX_KEYSTORE_LENGTH = 12000;
    private final byte[] pkcs12;
    private final char[] password;
    private final String fingerprint;
    private boolean closed;

    private TodoSigningBundle(byte[] pkcs12, char[] password, String fingerprint) {
        this.pkcs12 = pkcs12;
        this.password = password;
        this.fingerprint = fingerprint;
    }

    static TodoSigningBundle generate() throws Exception {
        // An explicit provider instance avoids the platform's built-in "BC" name collision
        // without changing the provider order for anything else in My Plan.
        Provider provider = new BouncyCastleProvider();
        SecureRandom random = new SecureRandom();
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA", provider);
        generator.initialize(new RSAKeyGenParameterSpec(3072, RSAKeyGenParameterSpec.F4), random);
        KeyPair keyPair = generator.generateKeyPair();

        long now = System.currentTimeMillis();
        X500Principal subject = new X500Principal("CN=My Todo APK Signing");
        X509Certificate certificate = new JcaX509CertificateConverter().setProvider(provider)
            .getCertificate(new JcaX509v3CertificateBuilder(subject,
                new BigInteger(159, random).setBit(158),
                new Date(now - TimeUnit.DAYS.toMillis(7)),
                new Date(now + TimeUnit.DAYS.toMillis(365 * 35L)), subject, keyPair.getPublic())
                .addExtension(Extension.basicConstraints, true, new BasicConstraints(false))
                .addExtension(Extension.keyUsage, true, new KeyUsage(KeyUsage.digitalSignature))
                .build(new JcaContentSignerBuilder("SHA256withRSA").setProvider(provider)
                    .setSecureRandom(random).build(keyPair.getPrivate())));
        certificate.checkValidity(new Date(now));
        certificate.verify(keyPair.getPublic(), provider);

        // Single-line 48-character password (~288 bits from CSPRNG) safe to paste in
        // Actions Secrets. Use the same value for the store and its one key entry.
        byte[] entropy = new byte[36];
        byte[] passwordBytes = null;
        char[] password = new char[PASSWORD_LENGTH];
        boolean resultOwnsPassword = false;
        try (WipeableOutput stream = new WipeableOutput()) {
            random.nextBytes(entropy);
            passwordBytes = Base64.getUrlEncoder().withoutPadding().encode(entropy);
            for (int i = 0; i < passwordBytes.length; i++) {
                password[i] = (char) passwordBytes[i];
            }
            KeyStore keyStore = KeyStore.getInstance("PKCS12-AES256-AES128", provider);
            keyStore.load(null, null);
            keyStore.setKeyEntry(ALIAS, keyPair.getPrivate(), password, new Certificate[] {certificate});
            keyStore.store(stream, password);
            String fingerprint = sha256(certificate.getEncoded());
            TodoSigningBundle result = new TodoSigningBundle(stream.toByteArray(), password, fingerprint);
            resultOwnsPassword = true;
            return result;
        } finally {
            Arrays.fill(entropy, (byte) 0);
            if (passwordBytes != null) Arrays.fill(passwordBytes, (byte) 0);
            if (!resultOwnsPassword) Arrays.fill(password, '\0');
        }
    }

    private static String sha256(byte[] der) throws Exception {
        StringBuilder hex = new StringBuilder(64);
        for (byte value : MessageDigest.getInstance("SHA-256").digest(der)) {
            hex.append(HEX.charAt((value & 0xff) >>> 4)).append(HEX.charAt(value & 0x0f));
        }
        return hex.toString();
    }

    // Android ClipboardManager needs text; only allocate secret Strings on explicit copy.
    String base64ForCopy() {
        checkOpen();
        return Base64.getEncoder().encodeToString(pkcs12);
    }

    String passwordForCopy() {
        checkOpen();
        return new String(password);
    }

    String fingerprint() {
        checkOpen();
        return fingerprint;
    }

    // Automatic setup avoids materializing plaintext keystore/password Strings.
    // Encoded bytes are valid inside these fixed JSON string literals.
    byte[] githubPayload() {
        checkOpen();
        byte[] key = Base64.getEncoder().encode(pkcs12);
        try (WipeableOutput data = new WipeableOutput()) {
            append(data, "{\"v\":2,\"keystore\":\"".getBytes(StandardCharsets.US_ASCII));
            append(data, key);
            append(data, "\",\"password\":\"".getBytes(StandardCharsets.US_ASCII));
            for (char value : password) data.write(value);
            append(data, "\"}".getBytes(StandardCharsets.US_ASCII));
            return data.toByteArray();
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    private static void append(ByteArrayOutputStream output, byte[] bytes) {
        output.write(bytes, 0, bytes.length);
    }

    // Only the vault consumes this payload. It must be encrypted before any disk write.
    byte[] payload() {
        checkOpen();
        if (pkcs12.length == 0 || pkcs12.length > MAX_KEYSTORE_LENGTH) {
            throw new IllegalStateException("Unsupported signing bundle size");
        }
        ByteBuffer out = ByteBuffer.allocate(4 + PASSWORD_LENGTH + FINGERPRINT_LENGTH + pkcs12.length);
        out.putInt(PAYLOAD_VERSION);
        for (char c : password) out.put((byte)c);
        out.put(fingerprint.getBytes(StandardCharsets.US_ASCII));
        out.put(pkcs12);
        return out.array();
    }

    static TodoSigningBundle fromPayload(byte[] payload) throws IOException {
        int keyLength = payload.length - 4 - PASSWORD_LENGTH - FINGERPRINT_LENGTH;
        if (keyLength <= 0 || keyLength > MAX_KEYSTORE_LENGTH) throw new IOException("Invalid signing bundle size");
        ByteBuffer in = ByteBuffer.wrap(payload);
        if (in.getInt() != PAYLOAD_VERSION) throw new IOException("Unsupported signing bundle version");
        for (int i = 0; i < PASSWORD_LENGTH; i++) {
            int c = payload[4 + i] & 0xff;
            if (!(c >= '0' && c <= '9' || c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c == '_' || c == '-')) {
                throw new IOException("Invalid signing bundle password format");
            }
        }
        String fingerprint = new String(payload, 4 + PASSWORD_LENGTH, FINGERPRINT_LENGTH, StandardCharsets.US_ASCII);
        if (!fingerprint.matches("[0-9a-f]{64}")) throw new IOException("Invalid signing bundle fingerprint");
        char[] password = new char[PASSWORD_LENGTH];
        for (int i = 0; i < password.length; i++) password[i] = (char)in.get();
        in.position(4 + PASSWORD_LENGTH + FINGERPRINT_LENGTH);
        byte[] pkcs12 = new byte[keyLength];
        in.get(pkcs12);
        return new TodoSigningBundle(pkcs12, password, fingerprint);
    }

    private void checkOpen() {
        if (closed) throw new IllegalStateException("Signing session ended");
    }

    @Override public void close() {
        closed = true;
        Arrays.fill(pkcs12, (byte) 0);
        Arrays.fill(password, '\0');
    }

    private static final class WipeableOutput extends ByteArrayOutputStream {
        WipeableOutput() { super(8192); }
        @Override public void close() { Arrays.fill(buf, (byte) 0); }
    }
}
