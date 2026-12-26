package net.typeblog.shelter.update;

import org.json.JSONException;
import org.json.JSONObject;

import java.net.URI;
import java.util.Locale;

/**
 * The signed update manifest payload. Parsing alone does not establish trust:
 * {@link SignedUpdateManifest#verify} checks the offline RSA-PSS signature
 * before this model is used.
 */
final class UpdateManifest {
    /** Hard ceiling so a bad manifest cannot make the app fill the disk. */
    static final long MAX_APK_BYTES = 200L * 1024 * 1024;
    static final int MAX_NOTES_CHARS = 1000;
    static final int MAX_VERSION_NAME_CHARS = 40;
    static final int MAX_PUBLISHED_AT_CHARS = 40;

    final int versionCode;
    final String versionName;
    final String apkUrl;
    final String sha256;
    final long sizeBytes;
    final String notes;
    final String publishedAt;

    private UpdateManifest(int versionCode, String versionName, String apkUrl,
                           String sha256, long sizeBytes, String notes, String publishedAt) {
        this.versionCode = versionCode;
        this.versionName = versionName;
        this.apkUrl = apkUrl;
        this.sha256 = sha256;
        this.sizeBytes = sizeBytes;
        this.notes = notes;
        this.publishedAt = publishedAt;
    }

    boolean isNewerThan(int currentVersionCode) {
        return versionCode > currentVersionCode;
    }

    static final class Parsed {
        final UpdateManifest manifest;
        final String error;

        private Parsed(UpdateManifest manifest, String error) {
            this.manifest = manifest;
            this.error = error;
        }

        boolean ok() {
            return manifest != null;
        }
    }

    private static Parsed invalid(String error) {
        return new Parsed(null, error);
    }

    /**
     * Strict parse: types are checked with instanceof (org.json coerces via
     * optString/getString on older Android), unknown keys are ignored.
     */
    static Parsed parse(String raw) {
        if (raw == null) return invalid("manifest is empty");
        JSONObject obj;
        try {
            obj = new JSONObject(raw);
        } catch (JSONException e) {
            return invalid("not valid JSON");
        }

        Object vc = obj.opt("versionCode");
        if (!(vc instanceof Integer)) return invalid("versionCode must be an integer");
        int versionCode = (Integer) vc;
        if (versionCode <= 0) return invalid("versionCode must be positive");

        Object vn = obj.opt("versionName");
        if (!(vn instanceof String)) return invalid("versionName is missing");
        String versionName = ((String) vn).trim();
        if (versionName.isEmpty() || versionName.length() > MAX_VERSION_NAME_CHARS) {
            return invalid("versionName is invalid");
        }

        Object au = obj.opt("apkUrl");
        if (!(au instanceof String)) return invalid("apkUrl is missing");
        String apkUrl = ((String) au).trim();
        if (!isHttpsUrl(apkUrl)) return invalid("apkUrl must be HTTPS");

        Object sh = obj.opt("sha256");
        if (!(sh instanceof String)) return invalid("sha256 is missing");
        String sha256 = ((String) sh).trim();
        if (!sha256.matches("^[0-9a-fA-F]{64}$")) return invalid("sha256 is malformed");

        Object sb = obj.opt("sizeBytes");
        if (!(sb instanceof Integer) && !(sb instanceof Long)) {
            return invalid("sizeBytes must be an integer");
        }
        long sizeBytes = ((Number) sb).longValue();
        if (sizeBytes < 1 || sizeBytes > MAX_APK_BYTES) return invalid("sizeBytes is out of range");

        String notes = "";
        Object n = obj.opt("notes");
        if (n != null && !(n instanceof String)) return invalid("notes must be a string");
        if (n instanceof String) {
            notes = ((String) n).trim();
            if (notes.length() > MAX_NOTES_CHARS) notes = notes.substring(0, MAX_NOTES_CHARS);
        }

        String publishedAt = "";
        Object p = obj.opt("publishedAt");
        if (p != null && !(p instanceof String)) return invalid("publishedAt must be a string");
        if (p instanceof String) {
            publishedAt = ((String) p).trim();
            if (publishedAt.length() > MAX_PUBLISHED_AT_CHARS) {
                publishedAt = publishedAt.substring(0, MAX_PUBLISHED_AT_CHARS);
            }
        }

        return new Parsed(new UpdateManifest(versionCode, versionName, apkUrl,
                sha256.toLowerCase(Locale.US), sizeBytes, notes, publishedAt), null);
    }

    private static boolean isHttpsUrl(String value) {
        try {
            URI uri = new URI(value);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            return "https".equalsIgnoreCase(scheme) && host != null && !host.isEmpty();
        } catch (Exception e) {
            return false;
        }
    }
}
