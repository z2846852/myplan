package com.z2846852.mydev;

import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

import java.io.ByteArrayOutputStream;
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
        char[] password = new char[48];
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
