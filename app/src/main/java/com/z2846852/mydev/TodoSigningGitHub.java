package com.z2846852.mydev;

import com.goterl.lazysodium.SodiumAndroid;
import okio.BufferedSink;
import okhttp3.Authenticator;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Exact repository and endpoints, platform TLS, no redirects or transparent write retry. */
final class TodoSigningGitHub implements TodoSigningProvisioning.Api {
    private static final String ROOT = "https://api.github.com/repos/z2846852/mytodo";
    private static final String SECRETS = "/actions/secrets";
    private static final String VARIABLES = "/actions/variables";
    private static final String CANONICAL_CAPABILITY = "/contents/docs/mytodo-signing-slot-v2.txt?ref=main";
    private static final MediaType JSON = MediaType.get("application/json");
    private static final int MAX_RESPONSE = 96 * 1024;
    private final String token;
    private final OkHttpClient client = new OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false)
        .authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
        .retryOnConnectionFailure(false)
        .connectTimeout(4, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS).callTimeout(8, TimeUnit.SECONDS)
        .build();

    TodoSigningGitHub(String token) {
        if (!usableToken(token)) throw new IllegalArgumentException("GitHub credential unavailable");
        this.token = token;
    }

    static boolean usableToken(String token) {
        return token != null && token.matches("[A-Za-z0-9_]{20,512}");
    }

    @Override public TodoSigningReadiness.Reply get(TodoSigningReadiness.Endpoint endpoint) throws Exception {
        return request("GET", endpoint.suffix, null, endpoint.readBody);
    }

    @Override public TodoSigningReadiness.Reply activeBinding() throws Exception {
        return request("GET", VARIABLES + "/" + TodoSigningProvisioning.ACTIVE_VARIABLE, null, true);
    }

    @Override public TodoSigningReadiness.Reply canonicalCapability() throws Exception {
        return request("GET", CANONICAL_CAPABILITY, null, true);
    }

    @Override public TodoSigningReadiness.Reply secretNames() throws Exception {
        return request("GET", SECRETS + "?per_page=100", null, true);
    }

    @Override public TodoSigningReadiness.Reply publicKey() throws Exception {
        return request("GET", SECRETS + "/public-key", null, true);
    }

    @Override public TodoSigningReadiness.Reply secretMetadata(String name) throws Exception {
        return request("GET", exactSlotPath(name), null, true);
    }

    @Override public int putNewSecret(String name, String encrypted, String keyId) throws Exception {
        JSONObject body = new JSONObject().put("encrypted_value", encrypted).put("key_id", keyId);
        return request("PUT", exactSlotPath(name), body, false).status();
    }

    @Override public int createBinding(String value) throws Exception {
        TodoSigningProvisioning.Binding.parse(value);
        JSONObject body = new JSONObject().put("name", TodoSigningProvisioning.ACTIVE_VARIABLE)
            .put("value", value);
        return request("POST", VARIABLES, body, false).status();
    }

    private static String exactSlotPath(String name) {
        if (name == null || !name.matches("MYTODO_SIGNING_V2_[0-9A-F]{64}")) {
            throw new IllegalArgumentException("Unexpected signing destination");
        }
        return SECRETS + "/" + name;
    }

    private TodoSigningReadiness.Reply request(String method, String path, JSONObject body, boolean read)
            throws Exception {
        byte[] bytes = body == null ? null : body.toString().getBytes(StandardCharsets.UTF_8);
        try {
            Request request = new Request.Builder().url(ROOT + path)
                .header("Authorization", "Bearer " + token)
                .header("Accept", CANONICAL_CAPABILITY.equals(path)
                    ? "application/vnd.github.raw+json" : "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", "MyPlan-MyTodoSigning")
                .header("Cache-Control", "no-cache")
                .method(method, bytes == null ? null : new OnceBody(bytes)).build();
            try (Response response = client.newCall(request).execute()) {
                int code = response.code();
                if (!read || code != 200 || response.body() == null) {
                    return new TodoSigningReadiness.Reply(code, "");
                }
                try (InputStream stream = response.body().byteStream();
                     ByteArrayOutputStream result = new ByteArrayOutputStream()) {
                    byte[] buffer = new byte[4096];
                    for (int count; (count = stream.read(buffer)) != -1;) {
                        if (result.size() + count > MAX_RESPONSE) throw new IOException("Unexpected size");
                        result.write(buffer, 0, count);
                    }
                    return new TodoSigningReadiness.Reply(code,
                        new String(result.toByteArray(), StandardCharsets.UTF_8));
                }
            }
        } finally {
            if (bytes != null) Arrays.fill(bytes, (byte) 0);
        }
    }

    private static final class OnceBody extends RequestBody {
        private final AtomicBoolean attempted = new AtomicBoolean();
        private final byte[] data;

        OnceBody(byte[] data) { this.data = data; }
        @Override public MediaType contentType() { return JSON; }
        @Override public long contentLength() { return data.length; }
        @Override public boolean isOneShot() { return true; }
        @Override public void writeTo(BufferedSink sink) throws IOException {
            if (!attempted.compareAndSet(false, true)) throw new IOException("One attempt only");
            sink.write(data);
        }
    }

    private static final class NativeSodium {
        static final SodiumAndroid INSTANCE = new SodiumAndroid();
    }

    static SodiumAndroid sodium() { return NativeSodium.INSTANCE; }

    static byte[] sealedBox(byte[] plaintext, byte[] publicKey) throws IOException {
        // The library initializes libsodium itself, and owns all cryptographic primitives.
        if (publicKey.length != 32) throw new IOException("Unexpected GitHub public key");
        byte[] sealed = new byte[plaintext.length + 48];
        if (sodium().crypto_box_seal(sealed, plaintext, plaintext.length, publicKey) == 0) return sealed;
        Arrays.fill(sealed, (byte) 0);
        throw new IOException("Sealed-box unavailable");
    }
}
