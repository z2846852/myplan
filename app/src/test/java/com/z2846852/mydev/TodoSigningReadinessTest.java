package com.z2846852.mydev;

import static com.z2846852.mydev.TodoSigningReadiness.Endpoint;
import static com.z2846852.mydev.TodoSigningReadiness.Reply;
import static com.z2846852.mydev.TodoSigningReadiness.Result;
import static com.z2846852.mydev.TodoSigningReadiness.State;
import static org.junit.Assert.*;

import java.io.InputStream;
import java.net.URL;
import java.security.cert.Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import javax.net.ssl.HttpsURLConnection;
import org.junit.Test;

public class TodoSigningReadinessTest {
    private static final String PIN = "a0".repeat(32);
    private static final String EMPTY_REPLY = "[]";
    private static final String REPO = "{\"id\":1505253177,\"full_name\":\"z2846852/mytodo\",\"archived\":false}";
    private static final String TEST_TOKEN = "fake_token_for_test_only_no_network";

    @Test public void oneLocalSignerAcrossTheWholeSyntheticManualSetup() throws Exception {
        Fixture fake = new Fixture();
        assertTrue(fake.result(null).mayStart());
        // Real app bundle generation. The fake service receives only metadata and a public pin.
        try (TodoSigningBundle local = TodoSigningBundle.generate()) {
            assertTrue(fake.result(local.fingerprint()).mayStart());
            fake.ok(Endpoint.KEYSTORE, named(TodoSigningBundle.KEYSTORE_FIELD));
            assertEquals(State.PARTIAL_UNVERIFIED, fake.result(local.fingerprint()).state());
            fake.ok(Endpoint.PIN, variable(local.fingerprint()));
            final Result partial = fake.result(local.fingerprint());
            assertEquals(State.PARTIAL_MATCHING_PIN, partial.state());
            assertTrue(partial.keystorePresent());
            assertFalse(partial.passwordPresent());

            fake.ok(Endpoint.PASSWORD, named(TodoSigningBundle.PASSWORD_FIELD));
            final Result complete = fake.result(local.fingerprint());
            assertEquals(State.MATCHES_LOCAL_PIN, complete.state());
            assertTrue(complete.passwordPresent());
            assertFalse(complete.mayStart());
            assertEquals(State.PARTIAL_UNVERIFIED, fake.result(null).state());
        }
    }

    @Test public void deniedListingIsNotAbsenceAndNoNamedLookupsFollow() {
        for (Endpoint endpoint : List.of(Endpoint.SECRETS_ACCESS, Endpoint.VARIABLES_ACCESS)) {
            for (int status : new int[]{401, 403, 404}) {
                Fixture fake = new Fixture();
                fake.responses.put(endpoint, new Reply(status, "do not reflect"));
                Result result = fake.result(PIN);
                assertFalse(result.mayStart());
                assertEquals(State.UNAUTHORIZED, result.state());
                assertFalse(fake.lastVisited.contains(Endpoint.KEYSTORE));
            }
        }
    }

    @Test public void noTokenDoesNotLookUpAnything() {
        assertEquals(State.NO_CREDENTIAL, TodoSigningReadiness.lookUp(null, PIN).state());
        assertEquals(State.UNAUTHORIZED, TodoSigningReadiness.lookUp("bad\r\ninjection", PIN).state());
    }

    @Test public void renamedRecreatedOrArchivedRepositoryStopsBeforeAnyMetadataReads() {
        for (String repo : List.of(
            REPO.replace("3177", "3111"),
            REPO.replace("mytodo", "not-todo"),
            REPO.replace("false", "true")
        )) {
            Fixture fake = new Fixture();
            fake.ok(Endpoint.REPOSITORY, repo);
            assertEquals(State.WRONG_REPOSITORY, fake.result(PIN).state());
            assertEquals(List.of(Endpoint.REPOSITORY), fake.lastVisited);
        }
    }

    @Test public void unrelatedMetadataStatusWrongResourceAndRateLimitAllFailClosed() {
        Fixture fake = new Fixture();
        fake.ok(Endpoint.KEYSTORE, named("SOME_OTHER_SECRET"));
        assertEquals(State.UNAVAILABLE, fake.result(PIN).state());
        for (int status : new int[]{301, 302, 307, 308, 429, 500}) {
            fake = new Fixture();
            fake.responses.put(Endpoint.VARIABLES_ACCESS, new Reply(status, ""));
            assertEquals(State.UNAVAILABLE, fake.result(PIN).state());
        }
    }

    @Test public void publicPinComparisonRequiresWholeFingerprint() {
        Fixture fake = new Fixture();
        fake.ok(Endpoint.PIN, variable(PIN.substring(0, 63)));
        assertEquals(State.PIN_MISMATCH, fake.result(PIN).state());
        fake.ok(Endpoint.PIN, variable("f".repeat(64)));
        assertEquals(State.PIN_MISMATCH, fake.result(PIN).state());
        fake.ok(Endpoint.PIN, variable(String.join(":", java.util.Collections.nCopies(32, "A0"))));
        assertEquals(State.PARTIAL_MATCHING_PIN, fake.result(PIN).state());
    }

    @Test public void anyPublishedOrDraftReleaseInhibitsGenerationEvenIfSettingsAreEmpty() {
        Fixture fake = new Fixture();
        fake.ok(Endpoint.RELEASES, "[{\"draft\":true}]");
        Result result = fake.result(null);
        assertEquals(State.EMPTY, result.state());
        assertTrue(result.anyRelease());
        assertFalse(result.mayStart());

        fake.responses.put(Endpoint.SECRETS_ACCESS, new Reply(404, ""));
        Result deniedAfterRelease = fake.result(null);
        assertTrue(deniedAfterRelease.anyRelease());
        assertEquals(State.UNAUTHORIZED, deniedAfterRelease.state());
    }

    @Test public void nonRedirectingReadOnlyTransportChecksOfficialScopeAndIgnoresUnrelatedValues() throws Exception {
        for (Endpoint endpoint : Endpoint.values()) {
            final int[] calls = {0};
            final int status = endpoint.readBody ? 302 : 200;
            final Reply reply = TodoSigningReadiness.get(endpoint, TEST_TOKEN, url -> {
                calls[0]++;
                assertEquals("https", url.getProtocol());
                assertEquals("api.github.com", url.getHost());
                assertTrue(url.getPath().startsWith("/repos/z2846852/mytodo"));
                return new MockConnection(url, status);
            });
            assertEquals(1, calls[0]);
            assertEquals(status, reply.status());
            assertEquals("", reply.body());
        }
    }

    private static String named(String name) { return "{\"name\":\"" + name + "\"}"; }

    private static String variable(String pin) {
        return "{\"name\":\"" + TodoSigningBundle.FINGERPRINT_FIELD + "\",\"value\":\"" + pin + "\"}";
    }

    private static final class Fixture {
        final EnumMap<Endpoint, Reply> responses = new EnumMap<>(Endpoint.class);
        final List<Endpoint> lastVisited = new ArrayList<>();

        Fixture() {
            ok(Endpoint.REPOSITORY, REPO);
            ok(Endpoint.RELEASES, EMPTY_REPLY);
            ok(Endpoint.SECRETS_ACCESS, "");
            ok(Endpoint.VARIABLES_ACCESS, "");
            for (Endpoint endpoint : Arrays.asList(Endpoint.KEYSTORE, Endpoint.PASSWORD, Endpoint.PIN, Endpoint.ACTIVE)) {
                responses.put(endpoint, new Reply(404, "Not found"));
            }
        }

        void ok(Endpoint endpoint, String body) {
            responses.put(endpoint, new Reply(200, body));
        }

        Result result(String pin) {
            lastVisited.clear();
            return TodoSigningReadiness.classify(endpoint -> {
                lastVisited.add(endpoint);
                return responses.get(endpoint);
            }, pin);
        }
    }

    private static final class MockConnection extends HttpsURLConnection {
        private final int status;

        MockConnection(URL url, int status) { super(url); this.status = status; }

        @Override public int getResponseCode() {
            assertEquals("GET", getRequestMethod());
            assertFalse(getInstanceFollowRedirects());
            assertFalse(getDoOutput());
            assertFalse(getUseCaches());
            assertEquals("Bearer " + TEST_TOKEN, getRequestProperty("Authorization"));
            return status;
        }
        @Override public InputStream getInputStream() { throw new AssertionError("Unexpected body"); }
        @Override public void connect() { throw new AssertionError("Unexpected connection"); }
        @Override public void disconnect() { }
        @Override public boolean usingProxy() { return false; }
        @Override public String getCipherSuite() { return "not-used"; }
        @Override public Certificate[] getLocalCertificates() { return null; }
        @Override public Certificate[] getServerCertificates() { return null; }
    }
}
