package net.typeblog.shelter.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.HashSet;
import java.util.Set;

public class AuthenticationCryptoTest {
    @Test
    public void generatedKeysAndTokensAreRandomHexOfExpectedSize() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 20; i++) {
            String key = AuthenticationCrypto.generateKeyHex();
            String token = AuthenticationCrypto.generateTokenHex();
            assertEquals(64, key.length());
            assertEquals(32, token.length());
            assertTrue(AuthenticationCrypto.isValidHex(key, AuthenticationCrypto.KEY_BYTES));
            assertTrue(AuthenticationCrypto.isValidHex(token, AuthenticationCrypto.TOKEN_BYTES));
            assertTrue(seen.add(key));
            assertTrue(seen.add(token));
        }
    }

    @Test
    public void signAndVerifyRoundTripAndTamperDetection() {
        String key = AuthenticationCrypto.generateKeyHex();
        String otherKey = AuthenticationCrypto.generateKeyHex();
        String nonce = AuthenticationCrypto.generateTokenHex();
        String otherNonce = AuthenticationCrypto.generateTokenHex();
        long timestamp = 1_800_000_000_000L;

        String signature = AuthenticationCrypto.signHex(key, timestamp, nonce);
        assertNotNull(signature);
        assertEquals(64, signature.length());
        assertTrue(AuthenticationCrypto.verifySignature(key, timestamp, nonce, signature));

        // Uppercase hex must verify to the same bytes
        assertTrue(AuthenticationCrypto.verifySignature(key, timestamp, nonce, signature.toUpperCase()));

        assertFalse(AuthenticationCrypto.verifySignature(otherKey, timestamp, nonce, signature));
        assertFalse(AuthenticationCrypto.verifySignature(key, timestamp + 1, nonce, signature));
        assertFalse(AuthenticationCrypto.verifySignature(key, timestamp, otherNonce, signature));

        char first = signature.charAt(0);
        String tampered = (first == '0' ? '1' : '0') + signature.substring(1);
        assertFalse(AuthenticationCrypto.verifySignature(key, timestamp, nonce, tampered));
    }

    @Test
    public void malformedInputsAreRejectedWithoutThrowing() {
        String key = AuthenticationCrypto.generateKeyHex();
        String nonce = AuthenticationCrypto.generateTokenHex();
        String signature = AuthenticationCrypto.signHex(key, 1234L, nonce);

        assertNull(AuthenticationCrypto.signHex(null, 1L, nonce));
        assertNull(AuthenticationCrypto.signHex(key, 1L, null));
        assertNull(AuthenticationCrypto.signHex("", 1L, nonce));
        assertNull(AuthenticationCrypto.signHex(key, 1L, "zz"));
        assertNull(AuthenticationCrypto.signHex(key, 1L, nonce + "00"));
        assertNull(AuthenticationCrypto.signHex(key.substring(2), 1L, nonce));

        assertFalse(AuthenticationCrypto.verifySignature(null, 1234L, nonce, signature));
        assertFalse(AuthenticationCrypto.verifySignature(key, 1234L, null, signature));
        assertFalse(AuthenticationCrypto.verifySignature(key, 1234L, nonce, null));
        assertFalse(AuthenticationCrypto.verifySignature(key, 1234L, nonce, ""));
        assertFalse(AuthenticationCrypto.verifySignature(key, 1234L, nonce, signature + "00"));
        assertFalse(AuthenticationCrypto.verifySignature(key, 1234L, nonce, "not-hex"));
        assertFalse(AuthenticationCrypto.verifySignature(key, 1234L, nonce, signature.substring(0, 63)));

        assertNull(AuthenticationCrypto.hexToBytes(null, 1));
        assertNull(AuthenticationCrypto.hexToBytes("0", 1));
        assertNull(AuthenticationCrypto.hexToBytes("0g", 1));
        assertNull(AuthenticationCrypto.hexToBytes("00", -1));
        assertNull(AuthenticationCrypto.hexToBytes("00", 2));
        assertFalse(AuthenticationCrypto.isValidHex(null, 0));
        assertFalse(AuthenticationCrypto.isValidHex("", 1));
        assertTrue(AuthenticationCrypto.isValidHex("", 0));
    }

    @Test
    public void freshnessWindowIsSymmetricAndBounded() {
        long now = 1_800_000_000_000L;
        long window = AuthenticationCrypto.FRESHNESS_WINDOW_MS;
        assertEquals(30_000L, window);

        assertTrue(AuthenticationCrypto.isFresh(now, now, window));
        assertTrue(AuthenticationCrypto.isFresh(now - window, now, window));
        assertTrue(AuthenticationCrypto.isFresh(now + window, now, window));
        assertFalse(AuthenticationCrypto.isFresh(now - window - 1, now, window));
        assertFalse(AuthenticationCrypto.isFresh(now + window + 1, now, window));
        assertFalse(AuthenticationCrypto.isFresh(0L, now, window));
        assertFalse(AuthenticationCrypto.isFresh(Long.MIN_VALUE, now, window));
        assertFalse(AuthenticationCrypto.isFresh(Long.MAX_VALUE, now, window));
        assertFalse(AuthenticationCrypto.isFresh(now, now, -1L));
    }

    @Test
    public void constantTimeEqualsHandlesNullsAndDifferentLengths() {
        assertTrue(AuthenticationCrypto.constantTimeEquals("abc123", "abc123"));
        assertFalse(AuthenticationCrypto.constantTimeEquals("abc123", "abc124"));
        assertFalse(AuthenticationCrypto.constantTimeEquals("abc", "abcd"));
        assertFalse(AuthenticationCrypto.constantTimeEquals(null, "abc"));
        assertFalse(AuthenticationCrypto.constantTimeEquals("abc", null));
        assertFalse(AuthenticationCrypto.constantTimeEquals(null, null));
        assertTrue(AuthenticationCrypto.constantTimeEquals("", ""));
    }

    @Test
    public void replayCacheRejectsReuseUntilExpiryAndIsBounded() {
        AuthenticationCrypto.ReplayCache cache = new AuthenticationCrypto.ReplayCache(2);
        long now = 1_000L;

        assertFalse(cache.checkAndStore(null, 2_000L, now));
        assertFalse(cache.checkAndStore("", 2_000L, now));
        assertTrue(cache.checkAndStore("a", 2_000L, now));
        assertFalse(cache.checkAndStore("a", 5_000L, now));
        assertTrue(cache.checkAndStore("b", 2_000L, now));
        assertEquals(2, cache.size());

        // Evicts the oldest entry once full
        assertTrue(cache.checkAndStore("c", 2_000L, now));
        assertEquals(2, cache.size());
        assertTrue(cache.checkAndStore("a", 5_000L, now));

        // Entries expiring at "now" are pruned
        assertTrue(cache.checkAndStore("d", now + 10L, now));
        assertTrue(cache.checkAndStore("d", now + 20L, now + 10L));
        assertEquals(2, cache.size());

        cache.clear();
        assertEquals(0, cache.size());
        assertTrue(cache.checkAndStore("d", now + 30L, now));
    }
}
