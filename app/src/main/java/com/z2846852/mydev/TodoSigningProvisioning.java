package com.z2846852.mydev;

import org.json.JSONArray;
import org.json.JSONObject;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.Set;

/** First-time provisioning state machine. Remote Secret contents are never available to it. */
final class TodoSigningProvisioning {
    static final String ACTIVE_VARIABLE = "MYTODO_SIGNING_SLOT_V2";
    static final String CAPABILITY = "mytodo-signing-slot-v2:1505253177\n";
    private static final String SLOT_PREFIX = "MYTODO_SIGNING_V2_";
    private static final String REPO_ID = "1505253177";
    private static final int SLOT_BYTES = 32;
    private static final String HEX = "0123456789ABCDEF";
    private static final Object DEVICE_LOCK = new Object();

    enum Status {
        ACTIVE_METADATA_CONFIRMED, LEGACY_CONFIG_EXISTS, PUBLISHED, CONFLICT, AUTH_REQUIRED,
        SEALING_UNAVAILABLE, PUT_UNKNOWN, PUT_COLLISION, ACTIVATION_PENDING,
        ACTIVATION_AUTH_REQUIRED, WORKFLOW_NOT_READY, UNAVAILABLE
    }

    record Binding(String slot, String pin) {
        Binding {
            if (!slot.matches("[0-9A-F]{64}") || !pin.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Invalid signing manifest");
            }
        }

        static Binding parse(String value) {
            if (value == null || !value.matches("v2:" + REPO_ID + ":[0-9A-F]{64}:[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Invalid signing manifest");
            }
            String[] fields = value.split(":");
            return new Binding(fields[2], fields[3]);
        }

        String value() { return "v2:" + REPO_ID + ":" + slot + ":" + pin; }
        String secretName() { return SLOT_PREFIX + slot; }
    }

    record Receipt(Binding binding, String createdAt, String updatedAt) {
        Receipt {
            if (!validTime(createdAt) || !validTime(updatedAt)) {
                throw new IllegalArgumentException("Missing signing metadata");
            }
        }

        private static boolean validTime(String value) {
            return value != null && value.matches("[0-9TtZz:.+\\-]{15,40}");
        }
    }

    interface Api extends TodoSigningReadiness.Reader {
        TodoSigningReadiness.Reply activeBinding() throws Exception;
        TodoSigningReadiness.Reply canonicalCapability() throws Exception;
        TodoSigningReadiness.Reply secretNames() throws Exception;
        TodoSigningReadiness.Reply publicKey() throws Exception;
        TodoSigningReadiness.Reply secretMetadata(String slotName) throws Exception;
        int putNewSecret(String slotName, String encryptedValue, String keyId) throws Exception;
        int createBinding(String value) throws Exception;
    }

    interface Local {
        String currentPin() throws Exception;
        TodoSigningBundle loadOrCreate() throws Exception;
        Receipt readReceipt() throws Exception;
        void writeReceipt(Receipt receipt) throws Exception;
    }

    interface Sealer { byte[] seal(byte[] plaintext, byte[] publicKey) throws Exception; }
    interface SlotRandom { void random(byte[] output); }

    static Status run(Api api, Local local, Sealer sealer) {
        return run(api, local, sealer, new SecureRandom()::nextBytes);
    }

    static Status run(Api api, Local local, Sealer sealer, SlotRandom random) {
        synchronized (DEVICE_LOCK) {
            try {
                return runLocked(api, local, sealer, random);
            } catch (Auth denied) {
                return Status.AUTH_REQUIRED;
            } catch (Exception invalidOrUnavailable) {
                return Status.UNAVAILABLE;
            }
        }
    }

    private static Status runLocked(Api api, Local local, Sealer sealer, SlotRandom random) throws Exception {
        String localPin = local.currentPin();
        Probe initial = probe(api, localPin);
        if (initial.active != null) return verifyActive(api, initial, localPin);
        if (hasLegacy(initial)) return Status.LEGACY_CONFIG_EXISTS;
        if (initial.readiness.anyRelease()) return Status.PUBLISHED;
        if (!initial.readiness.mayStart()) return unknownState(initial.readiness);
        if (!supportedMain(api)) return Status.WORKFLOW_NOT_READY;

        Receipt staged = local.readReceipt();
        try (TodoSigningBundle signer = local.loadOrCreate()) {
            String localIdentity = signer.fingerprint();
            if (localPin != null && !localIdentity.equals(localPin)) return Status.CONFLICT;
            if (staged != null && !localIdentity.equals(staged.binding.pin)) return Status.CONFLICT;
            if (staged == null) {
                // Read all repository Secret names WITHOUT transmitting our candidate name.
                // A Secret name first leaves this device in ONE network write.
                Set<String> names = readNames(api.secretNames());
                Binding binding = chooseBinding(random, localIdentity, names);
                JSONObject key = new JSONObject(ok(api.publicKey()));
                String keyId = key.getString("key_id");
                if (!keyId.matches("[A-Za-z0-9_.-]{1,128}")) return Status.UNAVAILABLE;
                byte[] publicKey = Base64.getDecoder().decode(key.getString("key"));
                if (publicKey.length != 32) return Status.UNAVAILABLE;
                byte[] clear = signer.githubPayload();
                byte[] sealed = null;
                final String encrypted;
                try {
                    sealed = sealer.seal(clear, publicKey);
                    if (sealed.length != clear.length + 48) return Status.SEALING_UNAVAILABLE;
                    encrypted = Base64.getEncoder().encodeToString(sealed);
                } catch (Exception | LinkageError e) {
                    return Status.SEALING_UNAVAILABLE;
                } finally {
                    Arrays.fill(clear, (byte) 0);
                    if (sealed != null) Arrays.fill(sealed, (byte) 0);
                }

                Probe beforeUpload = probe(api, localIdentity);
                if (beforeUpload.active != null) return verifyActive(api, beforeUpload, localIdentity);
                if (hasLegacy(beforeUpload)) return Status.LEGACY_CONFIG_EXISTS;
                if (beforeUpload.readiness.anyRelease()) return Status.PUBLISHED;
                if (!beforeUpload.readiness.mayStart()) return unknownState(beforeUpload.readiness);
                final int stored;
                try {
                    stored = api.putNewSecret(binding.secretName(), encrypted, keyId);
                } catch (Exception uncertain) {
                    return Status.PUT_UNKNOWN; // The next click chooses a fresh unused name.
                }
                if (stored == 204) return Status.PUT_COLLISION; // Never activate an updated entry.
                if (isAuth(stored)) return Status.AUTH_REQUIRED;
                if (stored != 201) return Status.PUT_UNKNOWN;

                // Freeze the observed identity before activation. A crash before this receipt
                // leaves an inactive orphan and never causes a retry of the same PUT.
                try {
                    staged = exactSecret(api, binding);
                    if (staged == null) return Status.PUT_UNKNOWN;
                    local.writeReceipt(staged);
                } catch (Exception uncertain) {
                    return Status.PUT_UNKNOWN;
                }
            }

            Probe beforeActivation = probe(api, localIdentity);
            if (beforeActivation.active != null) {
                return verifyActive(api, beforeActivation, localIdentity);
            }
            if (hasLegacy(beforeActivation)) return Status.LEGACY_CONFIG_EXISTS;
            if (beforeActivation.readiness.anyRelease()) return Status.PUBLISHED;
            if (!beforeActivation.readiness.mayStart()) return unknownState(beforeActivation.readiness);
            if (!staged.equals(exactSecret(api, staged.binding))) return Status.CONFLICT;
            if (!supportedMain(api)) return Status.WORKFLOW_NOT_READY;
            // No PATCH or PUT ever targets the manifest. POST must create only. After uncertainty,
            // inspect the manifest and Secret metadata; a later click can retry activation only.
            int activationStatus = 0;
            try { activationStatus = api.createBinding(staged.binding.value()); }
            catch (Exception uncertain) { /* Readback only; never repeat the POST in this invocation. */ }
            Probe afterActivation = probe(api, localIdentity);
            if (afterActivation.active == null) return isAuth(activationStatus)
                ? Status.ACTIVATION_AUTH_REQUIRED : Status.ACTIVATION_PENDING;
            if (!afterActivation.active.equals(staged.binding)) return Status.CONFLICT;
            if (!staged.equals(exactSecret(api, staged.binding))) return Status.CONFLICT;
            return verifyActive(api, afterActivation, localIdentity);
        }
    }

    private static boolean supportedMain(Api api) throws Exception {
        TodoSigningReadiness.Reply marker = api.canonicalCapability();
        return marker.status() == 200 && CAPABILITY.equals(marker.body());
    }

    private static Status verifyActive(Api api, Probe probe, String localPin) throws Exception {
        if (hasLegacy(probe) || localPin == null || !localPin.equals(probe.active.pin)
                || exactSecret(api, probe.active) == null) return Status.CONFLICT;
        return Status.ACTIVE_METADATA_CONFIRMED;
    }

    private static boolean hasLegacy(Probe probe) {
        TodoSigningReadiness.Result state = probe.readiness;
        return state.keystorePresent() || state.passwordPresent() || state.pinPresent();
    }

    private static Status unknownState(TodoSigningReadiness.Result readiness) {
        return switch (readiness.state()) {
            case NO_CREDENTIAL, UNAUTHORIZED -> Status.AUTH_REQUIRED;
            case WRONG_REPOSITORY, PIN_MISMATCH, PARTIAL_UNVERIFIED, ACTIVE_V2_EXISTS,
                 PARTIAL_MATCHING_PIN, MATCHES_LOCAL_PIN -> Status.CONFLICT;
            default -> Status.UNAVAILABLE;
        };
    }

    private record Probe(TodoSigningReadiness.Result readiness, Binding active) { }

    private static Probe probe(Api api, String localPin) throws Exception {
        TodoSigningReadiness.Result before = TodoSigningReadiness.classify(api, localPin);
        if (before.state() == TodoSigningReadiness.State.UNAUTHORIZED) throw new Auth();
        if (before.state() == TodoSigningReadiness.State.UNAVAILABLE
                || before.state() == TodoSigningReadiness.State.WRONG_REPOSITORY) {
            return new Probe(before, null); // No named 404 without positive repository and list access.
        }
        TodoSigningReadiness.Reply reply = api.activeBinding();
        if (reply.status() == 404) return new Probe(before, null);
        JSONObject object = new JSONObject(ok(reply));
        if (!ACTIVE_VARIABLE.equals(object.getString("name"))) {
            throw new IllegalArgumentException("Invalid variable identity");
        }
        return new Probe(before, Binding.parse(object.getString("value")));
    }

    private static Receipt exactSecret(Api api, Binding binding) throws Exception {
        TodoSigningReadiness.Reply reply = api.secretMetadata(binding.secretName());
        if (reply.status() == 404) return null;
        JSONObject metadata = new JSONObject(ok(reply));
        if (!binding.secretName().equals(metadata.getString("name"))) {
            throw new IllegalArgumentException("Invalid secret metadata");
        }
        return new Receipt(binding, metadata.getString("created_at"), metadata.getString("updated_at"));
    }

    private static Set<String> readNames(TodoSigningReadiness.Reply reply) throws Exception {
        JSONObject listing = new JSONObject(ok(reply));
        JSONArray all = listing.getJSONArray("secrets");
        if (all.length() > 100 || listing.getInt("total_count") != all.length()) {
            throw new IllegalArgumentException("Incomplete secret listing");
        }
        Set<String> names = new HashSet<>();
        for (int i = 0; i < all.length(); i++) names.add(all.getJSONObject(i).getString("name"));
        if (names.size() != all.length()) throw new IllegalArgumentException("Invalid secret listing");
        return names;
    }

    private static Binding chooseBinding(SlotRandom random, String pin, Set<String> knownNames) {
        for (int attempt = 0; attempt < 6; attempt++) {
            byte[] randomBytes = new byte[SLOT_BYTES];
            random.random(randomBytes);
            StringBuilder name = new StringBuilder(SLOT_BYTES * 2);
            for (byte value : randomBytes) {
                name.append(HEX.charAt((value & 255) >>> 4)).append(HEX.charAt(value & 15));
            }
            Binding binding = new Binding(name.toString(), pin);
            if (!knownNames.contains(binding.secretName())) return binding;
        }
        throw new IllegalArgumentException("Could not allocate a fresh slot");
    }

    private static String ok(TodoSigningReadiness.Reply reply) throws Exception {
        if (reply.status() == 200) return reply.body();
        if (isAuth(reply.status())) throw new Auth();
        throw new IllegalArgumentException("Unexpected GitHub response");
    }

    private static boolean isAuth(int status) { return status == 401 || status == 403 || status == 404; }

    private static final class Auth extends Exception { }
}
