package net.typeblog.shelter.update;

import net.typeblog.shelter.BuildConfig;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The set of update-signing keys this build trusts.
 *
 * Production pins exactly one RSA-3072 public key (SPKI DER, base64) from
 * BuildConfig. The list exists so a key rotation can ship the old and new keys
 * in one release and drop the old one in the next. An empty list rejects every
 * update instead of accepting an unsigned one.
 */
final class UpdateTrust {
    static final class Key {
        final byte[] spkiDer;
        final String keyId;

        Key(byte[] spkiDer) {
            this.spkiDer = spkiDer;
            this.keyId = UpdateSignature.keyId(spkiDer);
        }
    }

    private final List<Key> mKeys;

    UpdateTrust(List<String> publicKeysBase64) {
        List<Key> keys = new ArrayList<>();
        for (String b64 : publicKeysBase64) {
            if (b64 == null) continue;
            byte[] der = UpdateSignature.decodeStrictBase64(b64.trim(), UpdateSignature.PUBLIC_KEY_DER_BYTES);
            if (der != null) keys.add(new Key(der));
        }
        mKeys = Collections.unmodifiableList(keys);
    }

    Key keyFor(String keyId) {
        for (Key key : mKeys) {
            if (key.keyId.equals(keyId)) return key;
        }
        return null;
    }

    static UpdateTrust pinned() {
        String pin = BuildConfig.UPDATE_SIGNING_PUBLIC_KEY;
        if (pin == null || pin.trim().isEmpty()) {
            return new UpdateTrust(Collections.<String>emptyList());
        }
        return new UpdateTrust(Collections.singletonList(pin));
    }
}
