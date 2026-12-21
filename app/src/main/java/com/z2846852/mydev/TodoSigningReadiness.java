package com.z2846852.mydev;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import javax.net.ssl.HttpsURLConnection;

/** Read-only GitHub metadata check for the one fixed My Todo repository. */
final class TodoSigningReadiness {
    private static final String ROOT = "https://api.github.com/repos/z2846852/mytodo";
    private static final long REPOSITORY_ID = 1505253177L;
    private static final String REPOSITORY_NAME = "z2846852/mytodo";
    private static final int MAX_RESPONSE = 96 * 1024;
    private static final int TIMEOUT_MS = 3500;

    enum State {
        EMPTY, MATCHES_LOCAL_PIN, PARTIAL_MATCHING_PIN, PARTIAL_UNVERIFIED, PIN_MISMATCH, ACTIVE_V2_EXISTS,
        NO_CREDENTIAL, UNAUTHORIZED, WRONG_REPOSITORY, UNAVAILABLE
    }

    // No secret values, pin values, PAT, response body, or exception may escape this API.
    record Result(State state, boolean keystorePresent, boolean passwordPresent,
                  boolean pinPresent, boolean anyRelease, boolean activeV2Present) {
        boolean mayStart() { return state == State.EMPTY && !anyRelease; }
    }

    // Every entry used by app code has a fixed official URL. Never consume pagination or redirects.
    enum Endpoint {
        REPOSITORY("", true),
        RELEASES("/releases?per_page=1", true),
        SECRETS_ACCESS("/actions/secrets?per_page=1", false),
        VARIABLES_ACCESS("/actions/variables?per_page=1", false),
        KEYSTORE("/actions/secrets/" + TodoSigningBundle.KEYSTORE_FIELD, true),
        PASSWORD("/actions/secrets/" + TodoSigningBundle.PASSWORD_FIELD, true),
        PIN("/actions/variables/" + TodoSigningBundle.FINGERPRINT_FIELD, true),
        ACTIVE("/actions/variables/" + TodoSigningProvisioning.ACTIVE_VARIABLE, true);

        final String suffix;
        final boolean readBody;
        Endpoint(String suffix, boolean readBody) {
            this.suffix = suffix;
            this.readBody = readBody;
        }
    }

    // Package-level test seam. Real credentials only enter the production HTTPS path below.
    interface Reader { Reply get(Endpoint endpoint) throws Exception; }
    interface ConnectionFactory { HttpsURLConnection open(URL url) throws Exception; }
    record Reply(int status, String body) { }

    static Result lookUp(String token, String localPin) {
        if (token == null || token.isEmpty()) return unknown(State.NO_CREDENTIAL);
        if (!token.matches("[A-Za-z0-9_]{20,512}")) return unknown(State.UNAUTHORIZED);
        return classify(endpoint -> get(endpoint, token,
                url -> (HttpsURLConnection) url.openConnection()), localPin);
    }

    static Result classify(Reader api, String localPin) {
        boolean anyRelease = false;
        boolean hasKey = false, hasPass = false, hasPin = false, hasV2 = false;
        try {
            JSONObject repo = new JSONObject(ok(api.get(Endpoint.REPOSITORY), true));
            if (!REPOSITORY_NAME.equalsIgnoreCase(repo.optString("full_name"))
                    || repo.optLong("id", -1L) != REPOSITORY_ID
                    || repo.optBoolean("archived", true)) {
                return unknown(State.WRONG_REPOSITORY);
            }

            // Non-empty includes drafts and prereleases visible to this same token; no replacement.
            JSONArray releases = new JSONArray(ok(api.get(Endpoint.RELEASES), false));
            if (releases.length() > 0) {
                if (!(releases.get(0) instanceof JSONObject)) return unknown(State.UNAVAILABLE);
                anyRelease = true;
            }

            // A named 404 can be an access denial. First demand positive authenticated access
            // to both types, and discard list bodies rather than reading unrelated variables.
            ok(api.get(Endpoint.SECRETS_ACCESS), true);
            ok(api.get(Endpoint.VARIABLES_ACCESS), true);
            Reply v2 = api.get(Endpoint.ACTIVE);
            // Any existing v2 variable disables manual legacy setup, even if its value is bad.
            hasV2 = v2.status == 200;
            if (v2.status != 404) ok(v2, true);
            hasKey = item(api.get(Endpoint.KEYSTORE), TodoSigningBundle.KEYSTORE_FIELD) != null;
            hasPass = item(api.get(Endpoint.PASSWORD), TodoSigningBundle.PASSWORD_FIELD) != null;
            JSONObject pin = item(api.get(Endpoint.PIN), TodoSigningBundle.FINGERPRINT_FIELD);
            hasPin = pin != null;
            if (hasV2) return new Result(State.ACTIVE_V2_EXISTS, hasKey, hasPass, hasPin, anyRelease, true);

            State state;
            if (pin != null) {
                Object raw = pin.get("value");
                String actual = raw instanceof String ? normalizedPin((String) raw) : "";
                if (actual.isEmpty()) state = State.PIN_MISMATCH;
                else if (localPin == null) state = State.PARTIAL_UNVERIFIED;
                else if (!actual.equals(normalizedPin(localPin))) state = State.PIN_MISMATCH;
                else state = hasKey && hasPass
                    ? State.MATCHES_LOCAL_PIN : State.PARTIAL_MATCHING_PIN;
            } else {
                state = hasKey || hasPass
                    ? State.PARTIAL_UNVERIFIED : State.EMPTY;
            }
            return new Result(state, hasKey, hasPass, hasPin, anyRelease, hasV2);
        } catch (Unusable e) {
            return new Result(e.state, hasKey, hasPass, hasPin, anyRelease, hasV2);
        } catch (Exception e) {
            return new Result(State.UNAVAILABLE, hasKey, hasPass, hasPin, anyRelease, hasV2);
        }
    }

    private static String normalizedPin(String raw) {
        if (raw.length() > 192) return "";
        String value = raw.replaceAll("[\\s:]", "").toLowerCase(Locale.ROOT);
        return value.matches("[a-f0-9]{64}") ? value : "";
    }

    private static JSONObject item(Reply response, String exactName) throws Exception {
        if (response.status == 404) return null;
        JSONObject item = new JSONObject(ok(response, true));
        // GitHub normalizes names to uppercase. Never accept another object as a match.
        if (!exactName.equals(item.getString("name"))) throw new Unusable(State.UNAVAILABLE);
        return item;
    }

    private static String ok(Reply response, boolean authBoundary) throws Unusable {
        if (response.status == 200) return response.body;
        if (response.status == 401 || response.status == 403
                || (authBoundary && response.status == 404)) {
            throw new Unusable(State.UNAUTHORIZED);
        }
        throw new Unusable(State.UNAVAILABLE);
    }

    private static Result unknown(State state) {
        return new Result(state, false, false, false, false, false);
    }

    private static final class Unusable extends Exception {
        final State state;
        Unusable(State state) { this.state = state; }
    }

    static Reply get(Endpoint endpoint, String token, ConnectionFactory factory) throws Exception {
        HttpsURLConnection connection = factory.open(new URL(ROOT + endpoint.suffix));
        try {
            connection.setRequestMethod("GET");
            connection.setInstanceFollowRedirects(false);
            connection.setDoOutput(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            connection.setRequestProperty("User-Agent", "MyPlan-MyTodoSigningReadiness");
            connection.setRequestProperty("Accept", "application/vnd.github+json");
            connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            connection.setRequestProperty("Cache-Control", "no-cache");
            connection.setRequestProperty("Authorization", "Bearer " + token);
            int status = connection.getResponseCode();
            if (status != 200 || !endpoint.readBody) return new Reply(status, "");
            try (InputStream body = connection.getInputStream();
                 ByteArrayOutputStream data = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[4096];
                for (int count; (count = body.read(buffer)) != -1; ) {
                    if (data.size() + count > MAX_RESPONSE) throw new Unusable(State.UNAVAILABLE);
                    data.write(buffer, 0, count);
                }
                return new Reply(status, new String(data.toByteArray(), StandardCharsets.UTF_8));
            }
        } finally {
            connection.disconnect();
        }
    }
}
