package com.z2846852.mydev;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Locale;
import com.android.apksig.ApkVerifier;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

public class TodoSigningBundleTest {
    @Test public void standardJdkReadsIndependentMyTodoSigningIdentity() throws Exception {
        try (TodoSigningBundle bundle = TodoSigningBundle.generate();
             TodoSigningBundle other = TodoSigningBundle.generate()) {
            String base64 = bundle.base64ForCopy();
            assertTrue(base64.matches("[A-Za-z0-9+/]+={0,2}"));
            assertTrue(base64.length() < 48 * 1024);
            assertTrue(bundle.passwordForCopy().matches("[A-Za-z0-9_-]{48}"));
            assertFalse(bundle.passwordForCopy().equals(other.passwordForCopy()));
            assertNotEquals(bundle.fingerprint(), other.fingerprint());

            byte[] decoded = Base64.getDecoder().decode(base64);
            char[] password = bundle.passwordForCopy().toCharArray();
            try {
                // No app-selected provider here: this is the JDK path used by Todo CI.
                KeyStore store = KeyStore.getInstance("PKCS12");
                store.load(new ByteArrayInputStream(decoded), password);
                assertEquals(Collections.singletonList("mytodo"), Collections.list(store.aliases()));
                assertTrue(store.isKeyEntry("mytodo"));
                PrivateKey key = (PrivateKey) store.getKey("mytodo", password);
                assertNotNull(key);
                X509Certificate certificate = (X509Certificate) store.getCertificate("mytodo");
                certificate.checkValidity();
                assertEquals(3072, ((RSAPublicKey) certificate.getPublicKey()).getModulus().bitLength());
                assertArrayEquals(certificate.getSubjectX500Principal().getEncoded(),
                    certificate.getIssuerX500Principal().getEncoded());
                assertTrue(certificate.getKeyUsage()[0]);
                assertEquals(-1, certificate.getBasicConstraints());
                assertFalse(certificate.getNotAfter().before(
                    new java.util.Date(System.currentTimeMillis() + TimeUnit.DAYS.toMillis(365 * 25L))));

                Signature signature = Signature.getInstance("SHA256withRSA");
                byte[] data = "synthetic Todo signing CI verification".getBytes(StandardCharsets.UTF_8);
                signature.initSign(key);
                signature.update(data);
                byte[] signed = signature.sign();
                signature.initVerify(certificate);
                signature.update(data);
                assertTrue(signature.verify(signed));
                assertEquals(hexSha256(certificate.getEncoded()), bundle.fingerprint());

                KeyStore wrongPassword = KeyStore.getInstance("PKCS12");
                assertThrows(java.io.IOException.class,
                    () -> wrongPassword.load(new ByteArrayInputStream(decoded), "wrong-password".toCharArray()));
            } finally {
                Arrays.fill(decoded, (byte) 0);
                Arrays.fill(password, '\0');
            }
        }
    }

    @Test public void localStoragePayloadRoundtripsWithoutChangingTheSigningIdentity() throws Exception {
        try (TodoSigningBundle original = TodoSigningBundle.generate()) {
            byte[] payload = original.payload();
            try (TodoSigningBundle loaded = TodoSigningBundle.fromPayload(payload)) {
                assertEquals(original.fingerprint(), loaded.fingerprint());
                // Only boolean assertions: never write the fixture passwords or bundles into reports.
                assertTrue(original.base64ForCopy().equals(loaded.base64ForCopy()));
                assertTrue(original.passwordForCopy().equals(loaded.passwordForCopy()));
                payload[0] ^= 1;
                assertThrows(java.io.IOException.class, () -> TodoSigningBundle.fromPayload(payload));
                assertThrows(java.io.IOException.class, () -> TodoSigningBundle.fromPayload(new byte[5]));
            } finally {
                Arrays.fill(payload, (byte) 0);
            }
        }
    }

    @Test public void closedBundleCannotCopy() throws Exception {
        TodoSigningBundle bundle = TodoSigningBundle.generate();
        bundle.close();
        assertThrows(IllegalStateException.class, bundle::base64ForCopy);
        assertThrows(IllegalStateException.class, bundle::passwordForCopy);
        bundle.close();
    }

    @Test public void matchesActualTodoKeytoolAndOptionalApkSigner() throws Exception {
        // Runner-only files contain fresh synthetic material from this test, never a user's key.
        // Never retain the file or the signed fixture in GitHub Actions artifacts.
        Path folder = Files.createTempDirectory(Paths.get(System.getProperty("java.io.tmpdir")),
            "todo-signer-test-");
        Path store = folder.resolve("test-signing.p12");
        Path cert = folder.resolve("test-signing.der");
        Path apk = folder.resolve("synthetic-test-signed.apk");
        try (TodoSigningBundle bundle = TodoSigningBundle.generate()) {
            byte[] decoded = Base64.getDecoder().decode(bundle.base64ForCopy());
            try {
                if (Files.getFileStore(folder).supportsFileAttributeView("posix")) {
                    Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"));
                    Files.createFile(store, PosixFilePermissions.asFileAttribute(
                        PosixFilePermissions.fromString("rw-------")));
                }
                Files.write(store, decoded);
            } finally {
                Arrays.fill(decoded, (byte) 0);
            }
            String password = bundle.passwordForCopy();
            Path keytool = Paths.get(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool");
            assertTrue(Files.isExecutable(keytool));
            command(password, keytool.toString(), "-exportcert", "-keystore", store.toString(),
                "-storetype", "PKCS12", "-storepass:env", "TODO_FIXTURE_PASSWORD",
                "-alias", "mytodo", "-file", cert.toString());
            assertEquals(bundle.fingerprint(), hexSha256(Files.readAllBytes(cert)));

            String apksigner = System.getenv("MYPLAN_TEST_APKSIGNER");
            String unsignedFixture = System.getenv("MYPLAN_TEST_APK");
            if (apksigner != null && unsignedFixture != null) {
                command(password, apksigner, "sign", "--ks", store.toString(),
                    "--ks-type", "PKCS12", "--ks-key-alias", "mytodo",
                    "--ks-pass", "env:TODO_FIXTURE_PASSWORD", "--key-pass", "env:TODO_FIXTURE_PASSWORD",
                    "--v4-signing-enabled", "false", "--out", apk.toString(), unsignedFixture);
                String verification = command(null, apksigner, "verify", "--verbose", "--print-certs", apk.toString());
                System.out.println("apksigner CLI: verified; output line count=" + verification.lines().count()
                    + ", contains SHA-256 label=" + verification.contains("SHA-256"));
                ApkVerifier.Result checked = new ApkVerifier.Builder(apk.toFile()).build().verify();
                assertTrue("Synthetic APK did not verify with Android's verifier: "
                    + checked.getAllErrors(), checked.isVerified());
                assertEquals("Verified APK must have exactly one signer", 1, checked.getSignerCertificates().size());
                assertEquals("Verified APK certificate must be the one in the generated PKCS#12",
                    bundle.fingerprint(), hexSha256(checked.getSignerCertificates().get(0).getEncoded()));
            }
        } finally {
            Files.deleteIfExists(apk);
            Files.deleteIfExists(cert);
            Files.deleteIfExists(store);
            Files.deleteIfExists(folder);
        }
    }

    private static String command(String syntheticPassword, String... args) throws Exception {
        ProcessBuilder builder = new ProcessBuilder(args).redirectErrorStream(true);
        if (syntheticPassword != null) builder.environment().put("TODO_FIXTURE_PASSWORD", syntheticPassword);
        Process process = builder.start();
        try {
            assertTrue("Interop command timed out", process.waitFor(30, TimeUnit.SECONDS));
            assertEquals("Interop command failed", 0, process.exitValue());
            try (InputStream stream = process.getInputStream()) {
                return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            }
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    private static String hexSha256(byte[] der) throws Exception {
        StringBuilder result = new StringBuilder(64);
        for (byte value : MessageDigest.getInstance("SHA-256").digest(der)) {
            result.append(String.format(Locale.ROOT, "%02x", value & 0xff));
        }
        return result.toString();
    }
}
