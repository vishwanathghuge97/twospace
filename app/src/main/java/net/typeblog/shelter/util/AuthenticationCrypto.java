package net.typeblog.shelter.util;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

// Pure crypto / encoding helpers used by AuthenticationUtility.
// Kept free of Android dependencies so they can be unit tested on the JVM.
public final class AuthenticationCrypto {
    public static final int KEY_BYTES = 32;
    public static final int TOKEN_BYTES = 16;
    public static final int SIGNATURE_BYTES = 32;
    public static final long FRESHNESS_WINDOW_MS = 30_000L;

    private static final SecureRandom sRandom = new SecureRandom();
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private AuthenticationCrypto() {
    }

    public static String generateKeyHex() {
        return generateHex(KEY_BYTES);
    }

    public static String generateTokenHex() {
        return generateHex(TOKEN_BYTES);
    }

    private static String generateHex(int byteCount) {
        byte[] bytes = new byte[byteCount];
        sRandom.nextBytes(bytes);
        return bytesToHex(bytes);
    }

    public static String bytesToHex(byte[] bytes) {
        if (bytes == null) return null;
        char[] hexChars = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            hexChars[i * 2] = HEX[v >>> 4];
            hexChars[i * 2 + 1] = HEX[v & 0x0F];
        }
        return new String(hexChars);
    }

    // Returns null if the value is not valid hex with exactly expectedBytes bytes.
    public static byte[] hexToBytes(String value, int expectedBytes) {
        if (value == null || expectedBytes < 0 || value.length() != expectedBytes * 2) {
            return null;
        }
        byte[] data = new byte[expectedBytes];
        for (int i = 0; i < data.length; i++) {
            int hi = Character.digit(value.charAt(i * 2), 16);
            int lo = Character.digit(value.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) {
                return null;
            }
            data[i] = (byte) ((hi << 4) + lo);
        }
        return data;
    }

    public static boolean isValidHex(String value, int expectedBytes) {
        return hexToBytes(value, expectedBytes) != null;
    }

    // HMAC-SHA256 over (timestamp as 8 big-endian bytes || nonce as raw bytes).
    // Returns null when any input is malformed.
    public static String signHex(String keyHex, long timestamp, String nonceHex) {
        byte[] key = hexToBytes(keyHex, KEY_BYTES);
        byte[] nonce = hexToBytes(nonceHex, TOKEN_BYTES);
        if (key == null || nonce == null) {
            return null;
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            ByteBuffer payload = ByteBuffer.allocate(Long.BYTES + nonce.length);
            payload.putLong(timestamp);
            payload.put(nonce);
            return bytesToHex(mac.doFinal(payload.array()));
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            return null;
        }
    }

    public static boolean verifySignature(String keyHex, long timestamp, String nonceHex, String signatureHex) {
        byte[] provided = hexToBytes(signatureHex, SIGNATURE_BYTES);
        if (provided == null) {
            return false;
        }
        String expectedHex = signHex(keyHex, timestamp, nonceHex);
        byte[] expected = hexToBytes(expectedHex, SIGNATURE_BYTES);
        if (expected == null) {
            return false;
        }
        return MessageDigest.isEqual(expected, provided);
    }

    // Same device so clocks should match, but allow a small window around "now".
    public static boolean isFresh(long timestamp, long now, long windowMs) {
        if (windowMs < 0) {
            return false;
        }
        if (timestamp < now - windowMs) {
            return false;
        }
        return timestamp <= now + windowMs;
    }

    public static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    // Bounded in-memory cache of recently accepted nonces to reject replays while
    // the timestamp is still inside the freshness window.
    public static final class ReplayCache {
        private final int mMaxEntries;
        private final Map<String, Long> mEntries = new LinkedHashMap<>();

        public ReplayCache(int maxEntries) {
            mMaxEntries = Math.max(1, maxEntries);
        }

        public synchronized boolean checkAndStore(String nonce, long expiresAt, long now) {
            if (nonce == null || nonce.isEmpty()) {
                return false;
            }
            prune(now);
            if (mEntries.containsKey(nonce)) {
                return false;
            }
            while (mEntries.size() >= mMaxEntries) {
                Iterator<String> it = mEntries.keySet().iterator();
                if (!it.hasNext()) break;
                it.next();
                it.remove();
            }
            mEntries.put(nonce, expiresAt);
            return true;
        }

        private void prune(long now) {
            Iterator<Map.Entry<String, Long>> it = mEntries.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, Long> entry = it.next();
                if (entry.getValue() != null && entry.getValue() <= now) {
                    it.remove();
                }
            }
        }

        public synchronized int size() {
            return mEntries.size();
        }

        public synchronized void clear() {
            mEntries.clear();
        }
    }
}
