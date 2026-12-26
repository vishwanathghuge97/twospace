package net.typeblog.shelter.update;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.BeforeClass;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PSSParameterSpec;
import java.util.Base64;
import java.util.Collections;

public class SignedUpdateManifestTest {
    private static final PSSParameterSpec PSS = new PSSParameterSpec(
            "SHA-256", "MGF1", MGF1ParameterSpec.SHA256, 32, 1);

    private static KeyPair keyPair;
    private static KeyPair otherKeyPair;
    private static String pubB64;
    private static UpdateTrust trust;

    @BeforeClass
    public static void setUpKeys() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(3072);
        keyPair = generator.generateKeyPair();
        otherKeyPair = generator.generateKeyPair();
        pubB64 = Base64.getEncoder().encodeToString(keyPair.getPublic().getEncoded());
        trust = new UpdateTrust(Collections.singletonList(pubB64));
    }

    private static String payload(int versionCode, String versionName, String apkUrl,
                                  String sha256, long sizeBytes, String notes) throws Exception {
        JSONObject obj = new JSONObject();
        obj.put("versionCode", versionCode);
        obj.put("versionName", versionName);
        obj.put("apkUrl", apkUrl);
        obj.put("sha256", sha256);
        obj.put("sizeBytes", sizeBytes);
        obj.put("notes", notes);
        obj.put("publishedAt", "2026-12-26T00:00:00Z");
        return obj.toString();
    }

    private static String validPayload() throws Exception {
        return payload(600, "2.0",
                "https://github.com/vishwanathghuge97/twospace-download/releases/download/v2.0/twospace.apk",
                "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
                2280794, "Notes");
    }

    private static String sign(String payload, KeyPair pair) throws Exception {
        Signature signer = Signature.getInstance("RSASSA-PSS");
        signer.setParameter(PSS);
        signer.initSign(pair.getPrivate());
        signer.update((SignedUpdateManifest.DOMAIN + payload).getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(signer.sign());
    }

    private static String envelope(String payload, String sigB64, String alg, String keyId) throws Exception {
        JSONObject signature = new JSONObject();
        signature.put("alg", alg);
        signature.put("keyId", keyId);
        signature.put("value", sigB64);
        JSONObject root = new JSONObject();
        root.put("schema", 1);
        root.put("payload", payload);
        root.put("signature", signature);
        return root.toString();
    }

    private static String keyIdOf(KeyPair pair) {
        return UpdateSignature.keyId(pair.getPublic().getEncoded());
    }

    private static String validEnvelope() throws Exception {
        String payload = validPayload();
        return envelope(payload, sign(payload, keyPair), SignedUpdateManifest.ALGORITHM, keyIdOf(keyPair));
    }

    @Test
    public void validManifestVerifies() throws Exception {
        SignedUpdateManifest.Result result = SignedUpdateManifest.verify(validEnvelope(), trust);
        assertTrue(result.reason, result.verified());
        assertNotNull(result.manifest);
        assertEquals(600, result.manifest.versionCode);
        assertEquals("2.0", result.manifest.versionName);
        assertEquals(2280794L, result.manifest.sizeBytes);
        assertTrue(result.manifest.isNewerThan(510));
        assertFalse(result.manifest.isNewerThan(600));
    }

    @Test
    public void tamperingAnySignedFieldIsRejected() throws Exception {
        String payload = validPayload();
        String sig = sign(payload, keyPair);
        String keyId = keyIdOf(keyPair);
        String[] tampered = new String[]{
                payload(601, "2.0", "https://github.com/vishwanathghuge97/twospace-download/releases/download/v2.0/twospace.apk",
                        "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef", 2280794, "Notes"),
                payload(600, "2.1", "https://github.com/vishwanathghuge97/twospace-download/releases/download/v2.0/twospace.apk",
                        "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef", 2280794, "Notes"),
                payload(600, "2.0", "https://evil.test/x.apk",
                        "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef", 2280794, "Notes"),
                payload(600, "2.0", "https://github.com/vishwanathghuge97/twospace-download/releases/download/v2.0/twospace.apk",
                        "1123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef", 2280794, "Notes"),
                payload(600, "2.0", "https://github.com/vishwanathghuge97/twospace-download/releases/download/v2.0/twospace.apk",
                        "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef", 2280795, "Notes"),
                payload(600, "2.0", "https://github.com/vishwanathghuge97/twospace-download/releases/download/v2.0/twospace.apk",
                        "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef", 2280794, "Tampered notes"),
        };
        for (String bad : tampered) {
            SignedUpdateManifest.Result result = SignedUpdateManifest.verify(envelope(bad, sig, SignedUpdateManifest.ALGORITHM, keyId), trust);
            assertFalse("tampered payload accepted: " + bad, result.verified());
            assertFalse(result.retryable);
        }
    }

    @Test
    public void signatureFromDifferentKeyIsRejected() throws Exception {
        String payload = validPayload();
        String sig = sign(payload, otherKeyPair);
        // Signed by another key but claiming our keyId.
        String env = envelope(payload, sig, SignedUpdateManifest.ALGORITHM, keyIdOf(keyPair));
        assertFalse(SignedUpdateManifest.verify(env, trust).verified());
        // Signed by another key and claiming its own keyId (unknown to trust).
        String env2 = envelope(payload, sig, SignedUpdateManifest.ALGORITHM, keyIdOf(otherKeyPair));
        assertFalse(SignedUpdateManifest.verify(env2, trust).verified());
    }

    @Test
    public void malformedEnvelopesAreRejected() throws Exception {
        String payload = validPayload();
        String sig = sign(payload, keyPair);
        String keyId = keyIdOf(keyPair);

        // Not JSON at all -> retryable.
        SignedUpdateManifest.Result notJson = SignedUpdateManifest.verify("<html>error</html>", trust);
        assertFalse(notJson.verified());
        assertTrue(notJson.retryable);

        // Wrong schema.
        JSONObject wrongSchema = new JSONObject(validEnvelope());
        wrongSchema.put("schema", 2);
        assertFalse(SignedUpdateManifest.verify(wrongSchema.toString(), trust).verified());

        // Missing payload / signature.
        JSONObject noPayload = new JSONObject(validEnvelope());
        noPayload.remove("payload");
        assertFalse(SignedUpdateManifest.verify(noPayload.toString(), trust).verified());
        JSONObject noSig = new JSONObject(validEnvelope());
        noSig.remove("signature");
        assertFalse(SignedUpdateManifest.verify(noSig.toString(), trust).verified());

        // Unknown algorithm.
        assertFalse(SignedUpdateManifest.verify(envelope(payload, sig, "none", keyId), trust).verified());
        assertFalse(SignedUpdateManifest.verify(envelope(payload, sig, "rsa-pkcs1-sha256", keyId), trust).verified());

        // Unknown key id.
        assertFalse(SignedUpdateManifest.verify(envelope(payload, sig, SignedUpdateManifest.ALGORITHM, "0000000000000000"), trust).verified());

        // Bad base64 / wrong signature length.
        assertFalse(SignedUpdateManifest.verify(envelope(payload, "not base64!!", SignedUpdateManifest.ALGORITHM, keyId), trust).verified());
        assertFalse(SignedUpdateManifest.verify(envelope(payload, Base64.getEncoder().encodeToString(new byte[64]), SignedUpdateManifest.ALGORITHM, keyId), trust).verified());

        // Empty trust rejects everything.
        UpdateTrust empty = new UpdateTrust(Collections.<String>emptyList());
        assertFalse(SignedUpdateManifest.verify(validEnvelope(), empty).verified());
    }

    @Test
    public void invalidSignedPayloadsAreRejected() throws Exception {
        String sha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        String url = "https://github.com/vishwanathghuge97/twospace-download/releases/download/v2.0/twospace.apk";
        String[] badPayloads = new String[]{
                payload(0, "2.0", url, sha, 100, ""),
                payload(-1, "2.0", url, sha, 100, ""),
                payload(600, "", url, sha, 100, ""),
                payload(600, "2.0", "http://github.com/x.apk", sha, 100, ""),
                payload(600, "2.0", "https://", sha, 100, ""),
                payload(600, "2.0", url, "abc", 100, ""),
                payload(600, "2.0", url, sha + "a", 100, ""),
                payload(600, "2.0", url, sha, 0, ""),
                payload(600, "2.0", url, sha, UpdateManifest.MAX_APK_BYTES + 1, ""),
                "{\"versionCode\":\"600\",\"versionName\":\"2.0\",\"apkUrl\":\"" + url + "\",\"sha256\":\"" + sha + "\",\"sizeBytes\":100}",
                "not json",
                "",
        };
        for (String bad : badPayloads) {
            String env = envelope(bad, sign(bad, keyPair), SignedUpdateManifest.ALGORITHM, keyIdOf(keyPair));
            SignedUpdateManifest.Result result = SignedUpdateManifest.verify(env, trust);
            assertFalse("invalid payload accepted: " + bad, result.verified());
        }
    }

    @Test
    public void unicodeNotesAndUnknownFieldsAreAccepted() throws Exception {
        JSONObject obj = new JSONObject(validPayload());
        obj.put("notes", "Fixed bugs — नमस्ते 🚀");
        obj.put("futureField", 42);
        String payload = obj.toString();
        String env = envelope(payload, sign(payload, keyPair), SignedUpdateManifest.ALGORITHM, keyIdOf(keyPair));
        SignedUpdateManifest.Result result = SignedUpdateManifest.verify(env, trust);
        assertTrue(result.reason, result.verified());
        assertEquals("Fixed bugs — नमस्ते 🚀", result.manifest.notes);
    }

    @Test
    public void strictBase64Decoder() {
        assertNull(UpdateSignature.decodeBase64("abc"));
        assertNull(UpdateSignature.decodeBase64("ab cd"));
        assertNull(UpdateSignature.decodeBase64("ab=c"));
        assertNull(UpdateSignature.decodeBase64("===="));
        assertNull(UpdateSignature.decodeBase64(""));
        assertEquals(1, UpdateSignature.decodeBase64("YQ==").length);
        assertEquals('a', UpdateSignature.decodeBase64("YQ==")[0]);
        assertNull(UpdateSignature.decodeBase64("YQ=")); // length not a multiple of 4
        assertNull(UpdateSignature.decodeBase64("YR==")); // non-canonical padding bits
        assertEquals(3, UpdateSignature.decodeBase64("YWJj").length);
        assertNull(UpdateSignature.decodeStrictBase64("YQ==", 3));
        assertNotNull(UpdateSignature.decodeStrictBase64("YQ==", 1));
    }
}
