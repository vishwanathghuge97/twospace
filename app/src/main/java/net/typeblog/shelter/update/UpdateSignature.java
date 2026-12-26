package net.typeblog.shelter.update;

import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PSSParameterSpec;
import java.security.spec.X509EncodedKeySpec;

/**
 * Fixed-algorithm RSA-PSS verification for update manifests.
 *
 * The algorithm and PSS parameters are hardcoded and never taken from the
 * manifest, so a compromised download host cannot choose weaker parameters.
 * SHA256withRSA/PSS is available on Android API 23+; desktop JVMs (unit tests)
 * name the same scheme RSASSA-PSS.
 */
final class UpdateSignature {
    private static final String ALGORITHM = "SHA256withRSA/PSS";
    private static final String JVM_FALLBACK_ALGORITHM = "RSASSA-PSS";
    private static final PSSParameterSpec PSS_PARAMS = new PSSParameterSpec(
            "SHA-256", "MGF1", MGF1ParameterSpec.SHA256, 32, 1);

    /** 3072-bit RSA SubjectPublicKeyInfo DER. */
    static final int PUBLIC_KEY_DER_BYTES = 422;
    /** 3072 / 8. */
    static final int SIGNATURE_BYTES = 384;

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private UpdateSignature() {
    }

    static boolean verify(byte[] spkiDer, byte[] message, byte[] signature) {
        if (spkiDer == null || message == null || signature == null) return false;
        if (spkiDer.length != PUBLIC_KEY_DER_BYTES || signature.length != SIGNATURE_BYTES) return false;
        try {
            PublicKey key = KeyFactory.getInstance("RSA")
                    .generatePublic(new X509EncodedKeySpec(spkiDer));
            Signature verifier = newSignature();
            verifier.initVerify(key);
            // On Android, set PSS parameters after initVerify (same as apksig).
            verifier.setParameter(PSS_PARAMS);
            verifier.update(message);
            return verifier.verify(signature);
        } catch (GeneralSecurityException e) {
            return false;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static Signature newSignature() throws GeneralSecurityException {
        try {
            return Signature.getInstance(ALGORITHM);
        } catch (GeneralSecurityException e) {
            return Signature.getInstance(JVM_FALLBACK_ALGORITHM);
        }
    }

    /** First 16 lowercase hex chars of SHA-256(SPKI DER). */
    static String keyId(byte[] spkiDer) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(spkiDer);
            StringBuilder out = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                int value = digest[i] & 0xFF;
                out.append(HEX[value >>> 4]).append(HEX[value & 0x0F]);
            }
            return out.toString();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Strict standard base64 with exact decoded length, or null. */
    static byte[] decodeStrictBase64(String value, int exactBytes) {
        byte[] out = decodeBase64(value);
        return out != null && out.length == exactBytes ? out : null;
    }

    /**
     * Strict RFC 4648 standard base64 decoder (no whitespace, canonical padding
     * bits, length multiple of 4). Pure Java so it works on API 24 and JVM tests.
     */
    static byte[] decodeBase64(String value) {
        if (value == null || value.isEmpty()) return null;
        int len = value.length();
        if (len % 4 != 0) return null;
        int pad = 0;
        if (value.charAt(len - 1) == '=') pad++;
        if (len >= 2 && value.charAt(len - 2) == '=') pad++;
        if (pad > 2) return null;
        int outLen = (len / 4) * 3 - pad;
        byte[] out = new byte[outLen];
        int o = 0;
        for (int i = 0; i < len; i += 4) {
            boolean last = i + 4 == len;
            int c0 = b64(value.charAt(i));
            int c1 = b64(value.charAt(i + 1));
            char ch2 = value.charAt(i + 2);
            char ch3 = value.charAt(i + 3);
            int c2 = ch2 == '=' ? -2 : b64(ch2);
            int c3 = ch3 == '=' ? -2 : b64(ch3);
            if (c0 < 0 || c1 < 0 || c2 == -1 || c3 == -1) return null;
            if (c2 == -2 && !(last && c3 == -2)) return null;
            if (c3 == -2 && !last) return null;
            // Canonical padding: unused bits must be zero.
            if (c2 == -2 && (c1 & 0x0F) != 0) return null;
            if (c3 == -2 && c2 >= 0 && (c2 & 0x03) != 0) return null;
            int n = (c0 << 18) | (c1 << 12) | ((c2 < 0 ? 0 : c2) << 6) | (c3 < 0 ? 0 : c3);
            out[o++] = (byte) (n >> 16);
            if (c2 >= 0) out[o++] = (byte) (n >> 8);
            if (c3 >= 0) out[o++] = (byte) n;
        }
        return o == outLen ? out : null;
    }

    private static int b64(char c) {
        if (c >= 'A' && c <= 'Z') return c - 'A';
        if (c >= 'a' && c <= 'z') return c - 'a' + 26;
        if (c >= '0' && c <= '9') return c - '0' + 52;
        if (c == '+') return 62;
        if (c == '/') return 63;
        return -1;
    }
}
