package net.typeblog.shelter.update;

import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;

/**
 * Verifies the signed envelope around {@link UpdateManifest}.
 *
 * Wire format:
 * <pre>
 * {
 *   "schema": 1,
 *   "payload": "&lt;compact JSON manifest&gt;",
 *   "signature": {"alg": "rsa-pss-sha256", "keyId": "&lt;16 hex&gt;", "value": "&lt;base64&gt;"}
 * }
 * </pre>
 * The signed bytes are {@code "twospace-update-v1\n"} followed by the exact
 * UTF-8 bytes of {@code payload}. The domain prefix stops this key from ever
 * being usable to sign a different protocol's message.
 */
final class SignedUpdateManifest {
    static final String DOMAIN = "twospace-update-v1\n";
    static final String ALGORITHM = "rsa-pss-sha256";
    static final int SCHEMA = 1;
    static final int MAX_PAYLOAD_BYTES = 16 * 1024;

    static final class Result {
        final UpdateManifest manifest;
        /** For logs only; the UI shows a user-safe message. */
        final String reason;
        final boolean retryable;

        private Result(UpdateManifest manifest, String reason, boolean retryable) {
            this.manifest = manifest;
            this.reason = reason;
            this.retryable = retryable;
        }

        boolean verified() {
            return manifest != null;
        }
    }

    private SignedUpdateManifest() {
    }

    private static Result rejected(String reason, boolean retryable) {
        return new Result(null, reason, retryable);
    }

    static Result verify(String raw, UpdateTrust trust) {
        if (raw == null) return rejected("manifest is empty", true);
        JSONObject root;
        try {
            root = new JSONObject(raw);
        } catch (JSONException e) {
            // A body that is not JSON at all can be a truncated response or a
            // cache/CDN error page, so it is worth one retry.
            return rejected("manifest is not a JSON object", true);
        }

        Object schema = root.opt("schema");
        if (!(schema instanceof Integer) || (Integer) schema != SCHEMA) {
            return rejected("unsupported manifest schema", false);
        }

        Object payloadObj = root.opt("payload");
        if (!(payloadObj instanceof String)) return rejected("manifest is not signed", false);
        String payload = (String) payloadObj;
        if (payload.getBytes(StandardCharsets.UTF_8).length > MAX_PAYLOAD_BYTES) {
            return rejected("signed payload is too large", false);
        }

        Object sigObj = root.opt("signature");
        if (!(sigObj instanceof JSONObject)) return rejected("manifest signature is missing", false);
        JSONObject signature = (JSONObject) sigObj;

        Object alg = signature.opt("alg");
        if (!(alg instanceof String) || !ALGORITHM.equals(alg)) {
            return rejected("unsupported signature algorithm", false);
        }
        Object keyIdObj = signature.opt("keyId");
        if (!(keyIdObj instanceof String)) return rejected("manifest signature has no key id", false);
        UpdateTrust.Key key = trust.keyFor((String) keyIdObj);
        if (key == null) return rejected("manifest is signed by an unknown key", false);

        Object valueObj = signature.opt("value");
        if (!(valueObj instanceof String)) return rejected("manifest signature is malformed", false);
        byte[] signatureBytes = UpdateSignature.decodeStrictBase64(
                (String) valueObj, UpdateSignature.SIGNATURE_BYTES);
        if (signatureBytes == null) return rejected("manifest signature is malformed", false);

        byte[] message = (DOMAIN + payload).getBytes(StandardCharsets.UTF_8);
        if (!UpdateSignature.verify(key.spkiDer, message, signatureBytes)) {
            return rejected("manifest signature is invalid", false);
        }

        UpdateManifest.Parsed parsed = UpdateManifest.parse(payload);
        if (!parsed.ok()) {
            return rejected("signed manifest is invalid: " + parsed.error, false);
        }
        return new Result(parsed.manifest, null, false);
    }
}
