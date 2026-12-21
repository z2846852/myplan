package com.z2846852.mydev;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONObject;
import org.junit.Test;

public class TodoSigningProvisioningTest {
    private static final String TS = "2026-12-21T03:04:05Z";
    private static final String DIFFERENT_TS = "2026-12-21T03:05:05Z";
    private static final String REPO = "{\"id\":1505253177,\"full_name\":\"z2846852/mytodo\",\"archived\":false}";

    @Test public void firstTimeWorkflowOnlyUploadsAndActivatesOnceAcrossReentry() throws Exception {
        try (Local local = new Local()) {
            Fake api = new Fake();
            assertEquals(TodoSigningProvisioning.Status.ACTIVE_METADATA_CONFIRMED, act(api, local));
            assertEquals(1, api.puts.size());
            assertEquals(1, api.posts);
            assertEquals(List.of("PUT", "POST"), api.operations);
            assertEquals(local.signer.fingerprint(), TodoSigningProvisioning.Binding.parse(api.active).pin());
            assertEquals(TodoSigningProvisioning.Status.ACTIVE_METADATA_CONFIRMED, act(api, local));
            assertEquals(1, api.puts.size());
            assertEquals(1, api.posts);
        }
    }

    @Test public void uncertainPutNeverReusesSlotEvenIfFirstCallArrived() throws Exception {
        try (Local local = new Local()) {
            Fake api = new Fake();
            api.uncertainPut = true;
            assertEquals(TodoSigningProvisioning.Status.PUT_UNKNOWN, act(api, local));
            assertNull(local.receipt);
            assertEquals(0, api.posts);
            String slot = api.puts.get(0);
            api.uncertainPut = false;
            assertEquals(TodoSigningProvisioning.Status.ACTIVE_METADATA_CONFIRMED, act(api, local));
            assertNotEquals(slot, api.puts.get(1));
            assertEquals(1, api.posts);
        }
    }

    @Test public void persist201AllowsActivationRetryWithoutWritingAnotherSecret() throws Exception {
        try (Local local = new Local()) {
            Fake api = new Fake();
            api.variableAuthorized = false;
            assertEquals(TodoSigningProvisioning.Status.ACTIVATION_AUTH_REQUIRED, act(api, local));
            assertNotNull(local.receipt);
            assertNull(api.active);
            api.variableAuthorized = true;
            assertEquals(TodoSigningProvisioning.Status.ACTIVE_METADATA_CONFIRMED, act(api, local));
            assertEquals(1, api.puts.size());
            assertEquals(2, api.posts);
        }
    }

    @Test public void uncertainActivationWithExactReadbackIsConfirmedWithoutRepeat() throws Exception {
        try (Local local = new Local()) {
            Fake api = new Fake();
            api.uncertainPost = true;
            assertEquals(TodoSigningProvisioning.Status.ACTIVE_METADATA_CONFIRMED, act(api, local));
            assertEquals(1, api.puts.size());
            assertEquals(1, api.posts);
        }
    }

    @Test public void postRaceNeverReplacesWinner() throws Exception {
        try (Local local = new Local()) {
            Fake api = new Fake();
            api.racingWinner = new TodoSigningProvisioning.Binding("F".repeat(64), "f".repeat(64)).value();
            assertEquals(TodoSigningProvisioning.Status.CONFLICT, act(api, local));
            assertEquals(api.racingWinner, api.active);
            assertEquals(1, api.puts.size());
            assertEquals(1, api.posts);
        }
    }

    @Test public void observed204NeverCreatesReceiptOrActivation() throws Exception {
        try (Local local = new Local()) {
            Fake api = new Fake();
            api.updateStatus = 204;
            assertEquals(TodoSigningProvisioning.Status.PUT_COLLISION, act(api, local));
            assertNull(local.receipt);
            assertEquals(0, api.posts);
        }
    }

    @Test public void existingLegacyPinReleaseOrPartialMetadataAccessNeverWrites() throws Exception {
        for (int fixture = 0; fixture < 3; fixture++) {
            try (Local local = new Local()) {
                Fake api = new Fake();
                if (fixture == 0) api.legacy = true;
                if (fixture == 1) api.published = true;
                if (fixture == 2) api.readDenied = true;
                TodoSigningProvisioning.Status expected = switch (fixture) {
                    case 0 -> TodoSigningProvisioning.Status.LEGACY_CONFIG_EXISTS;
                    case 1 -> TodoSigningProvisioning.Status.PUBLISHED;
                    default -> TodoSigningProvisioning.Status.AUTH_REQUIRED;
                };
                assertEquals(expected, act(api, local));
                assertTrue(api.operations.isEmpty());
                assertNull(local.signer);
            }
        }
    }

    @Test public void changedPendingMetadataOrDifferentLocalIdentityNeverActivates() throws Exception {
        try (Local local = new Local()) {
            Fake api = new Fake();
            api.variableAuthorized = false;
            assertEquals(TodoSigningProvisioning.Status.ACTIVATION_AUTH_REQUIRED, act(api, local));
            api.signatureMetadataTime = DIFFERENT_TS;
            api.variableAuthorized = true;
            assertEquals(TodoSigningProvisioning.Status.CONFLICT, act(api, local));
            assertEquals(1, api.puts.size());
            assertEquals(1, api.posts);
        }
    }

    @Test public void unavailableSealerOrIncompleteSecretListingNeverWrites() throws Exception {
        try (Local local = new Local()) {
            Fake api = new Fake();
            api.lieAboutCount = true;
            assertEquals(TodoSigningProvisioning.Status.UNAVAILABLE, act(api, local));
            api.lieAboutCount = false;
            assertEquals(TodoSigningProvisioning.Status.SEALING_UNAVAILABLE,
                TodoSigningProvisioning.run(api, local, (plain, publicKey) -> { throw new UnsatisfiedLinkError(); }));
            assertTrue(api.operations.isEmpty());
        }
    }

    @Test public void canonicalMainCapabilityMustExistBeforeAnyLocalSignerOrUpload() throws Exception {
        try (Local local = new Local()) {
            Fake api = new Fake();
            api.workflowSupportsSlot = false;
            assertEquals(TodoSigningProvisioning.Status.WORKFLOW_NOT_READY, act(api, local));
            assertNull(local.signer);
            assertTrue(api.operations.isEmpty());
        }
    }

    private static TodoSigningProvisioning.Status act(Fake api, Local local) {
        return TodoSigningProvisioning.run(api, local, (plain, publicKey) -> {
            // Real bundle built in memory, fake opaque encrypted response. This does not test the
            // native Android binding. The fake service never receives any real plaintext.
            JSONObject secret = new JSONObject(new String(plain, java.nio.charset.StandardCharsets.US_ASCII));
            assertEquals(3, secret.length());
            assertEquals(2, secret.getInt("v"));
            assertTrue(secret.getString("password").matches("[A-Za-z0-9_-]{48}"));
            byte[] pkcs = Base64.getDecoder().decode(secret.getString("keystore"));
            assertTrue(pkcs.length > 500 && pkcs.length <= 12000);
            assertEquals(32, publicKey.length);
            return new byte[plain.length + 48];
        }, bytes -> Arrays.fill(bytes, (byte) ++api.rng));
    }

    private static final class Local implements TodoSigningProvisioning.Local, AutoCloseable {
        TodoSigningProvisioning.Receipt receipt;
        TodoSigningBundle signer;
        @Override public String currentPin() { return signer == null ? null : signer.fingerprint(); }
        @Override public TodoSigningBundle loadOrCreate() throws Exception {
            if (signer == null) signer = TodoSigningBundle.generate();
            byte[] data = signer.payload();
            try { return TodoSigningBundle.fromPayload(data); }
            finally { Arrays.fill(data, (byte) 0); }
        }
        @Override public TodoSigningProvisioning.Receipt readReceipt() { return receipt; }
        @Override public void writeReceipt(TodoSigningProvisioning.Receipt value) { receipt = value; }
        @Override public void close() { if (signer != null) signer.close(); }
    }

    private static final class Fake implements TodoSigningProvisioning.Api {
        final List<String> operations = new ArrayList<>();
        final List<String> puts = new ArrayList<>();
        final Set<String> names = new LinkedHashSet<>();
        String active;
        String racingWinner;
        int posts;
        int rng;
        int updateStatus = 201;
        boolean published, legacy, uncertainPut, uncertainPost, readDenied, lieAboutCount;
        boolean variableAuthorized = true, workflowSupportsSlot = true;
        String signatureMetadataTime = TS;

        @Override public TodoSigningReadiness.Reply get(TodoSigningReadiness.Endpoint endpoint) throws Exception {
            return switch (endpoint) {
                case REPOSITORY -> reply(200, REPO);
                case RELEASES -> reply(200, published ? "[{}]" : "[]");
                case SECRETS_ACCESS, VARIABLES_ACCESS -> reply(readDenied ? 403 : 200, "");
                case KEYSTORE -> legacy ? reply(200, named(TodoSigningBundle.KEYSTORE_FIELD)) : reply(404, "");
                case PIN, PASSWORD -> reply(404, "");
                case ACTIVE -> activeBinding();
            };
        }

        @Override public TodoSigningReadiness.Reply activeBinding() throws Exception {
            return active == null ? reply(404, "") : reply(200,
                new JSONObject().put("name", TodoSigningProvisioning.ACTIVE_VARIABLE).put("value", active).toString());
        }
        @Override public TodoSigningReadiness.Reply canonicalCapability() {
            return workflowSupportsSlot ? reply(200, TodoSigningProvisioning.CAPABILITY) : reply(404, "");
        }
        @Override public TodoSigningReadiness.Reply secretNames() throws Exception {
            org.json.JSONArray entries = new org.json.JSONArray();
            for (String name : names) entries.put(new JSONObject().put("name", name));
            return reply(200, new JSONObject().put("total_count", names.size() + (lieAboutCount ? 1 : 0))
                .put("secrets", entries).toString());
        }
        @Override public TodoSigningReadiness.Reply publicKey() throws Exception {
            return reply(200, new JSONObject().put("key_id", "synthetic")
                .put("key", Base64.getEncoder().encodeToString(new byte[32])).toString());
        }
        @Override public TodoSigningReadiness.Reply secretMetadata(String name) throws Exception {
            assertTrue("Slot must first be shared via PUT", puts.contains(name));
            return names.contains(name) ? reply(200, new JSONObject().put("name", name)
                .put("created_at", TS).put("updated_at", signatureMetadataTime).toString()) : reply(404, "");
        }
        @Override public int putNewSecret(String name, String encrypted, String keyId) throws Exception {
            assertTrue("Only a fresh slot name is used", names.add(name));
            assertTrue(name.matches("MYTODO_SIGNING_V2_[0-9A-F]{64}"));
            assertEquals("synthetic", keyId);
            assertTrue(Base64.getDecoder().decode(encrypted).length > 500);
            puts.add(name);
            operations.add("PUT");
            if (uncertainPut) throw new java.io.IOException();
            return updateStatus;
        }
        @Override public int createBinding(String value) throws Exception {
            TodoSigningProvisioning.Binding binding = TodoSigningProvisioning.Binding.parse(value);
            assertTrue("The manifest only references an observed Secret", names.contains(binding.secretName()));
            posts++;
            operations.add("POST");
            if (!variableAuthorized) return 403;
            if (racingWinner != null) {
                active = racingWinner;
                return 409;
            }
            assertNull("No replacing existing variables", active);
            active = value;
            if (uncertainPost) throw new java.io.IOException();
            return 201;
        }
        private static String named(String name) throws Exception { return new JSONObject().put("name", name).toString(); }
        private static TodoSigningReadiness.Reply reply(int status, String body) {
            return new TodoSigningReadiness.Reply(status, body);
        }
    }
}
