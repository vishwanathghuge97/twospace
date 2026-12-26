package net.typeblog.shelter.update;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;

/**
 * Minimal HTTPS-only HTTP client on top of HttpURLConnection.
 *
 * Redirects are followed manually (max 5 hops) and every hop must be HTTPS, so
 * a redirect can never downgrade the connection to cleartext. TLS trust is the
 * platform default; no custom TrustManager or hostname verifier is installed.
 */
final class UpdateHttpClient {
    static final int MAX_REDIRECTS = 5;
    static final int MAX_MANIFEST_BYTES = 64 * 1024;
    private static final String USER_AGENT = "TwoSpace-Updater";

    private UpdateHttpClient() {
    }

    static final class HttpStatusException extends IOException {
        final int code;

        HttpStatusException(int code) {
            super("HTTP " + code);
            this.code = code;
        }
    }

    /**
     * Opens a GET connection, following up to {@link #MAX_REDIRECTS} redirects.
     * The caller owns the returned connection and must disconnect it.
     */
    static HttpURLConnection open(String url, int connectTimeoutMs, int readTimeoutMs) throws IOException {
        String current = url;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            requireHttps(current);
            URLConnection raw = new URL(current).openConnection();
            if (!(raw instanceof HttpURLConnection)) {
                throw new IOException("not an HTTP connection");
            }
            HttpURLConnection conn = (HttpURLConnection) raw;
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Cache-Control", "no-cache");
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setUseCaches(false);
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String location = conn.getHeaderField("Location");
                conn.disconnect();
                if (location == null || location.trim().isEmpty()) {
                    throw new IOException("redirect without location");
                }
                String next = resolve(current, location.trim());
                requireHttps(next);
                current = next;
                continue;
            }
            return conn;
        }
        throw new IOException("too many redirects");
    }

    private static String resolve(String base, String location) throws IOException {
        try {
            return URI.create(base).resolve(location).toString();
        } catch (IllegalArgumentException e) {
            throw new IOException("bad redirect", e);
        }
    }

    static void requireHttps(String url) throws IOException {
        try {
            URI uri = URI.create(url);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || !scheme.equalsIgnoreCase("https") || host == null || host.isEmpty()) {
                throw new IOException("not an HTTPS URL");
            }
        } catch (IllegalArgumentException e) {
            throw new IOException("bad URL", e);
        }
    }

    /** Reads a 200 response body capped at {@link #MAX_MANIFEST_BYTES}, then disconnects. */
    static String readManifest(HttpURLConnection conn) throws IOException {
        try {
            int code = conn.getResponseCode();
            if (code != 200) throw new HttpStatusException(code);
            long declared = conn.getContentLengthLong();
            if (declared > MAX_MANIFEST_BYTES) throw new IOException("manifest too large");
            InputStream in = conn.getInputStream();
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
                byte[] buffer = new byte[8192];
                int total = 0;
                int read;
                while ((read = in.read(buffer)) >= 0) {
                    total += read;
                    if (total > MAX_MANIFEST_BYTES) throw new IOException("manifest too large");
                    out.write(buffer, 0, read);
                }
                return new String(out.toByteArray(), StandardCharsets.UTF_8);
            } finally {
                in.close();
            }
        } finally {
            conn.disconnect();
        }
    }
}
