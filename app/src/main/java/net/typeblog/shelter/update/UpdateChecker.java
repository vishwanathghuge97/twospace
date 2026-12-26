package net.typeblog.shelter.update;

import android.util.Log;

import net.typeblog.shelter.R;

import java.io.IOException;
import java.net.HttpURLConnection;

/**
 * One small GET, only after the user explicitly asks. There is deliberately no
 * periodic worker, no launch check and no cached "update available" banner.
 */
final class UpdateChecker {
    private static final String TAG = "twospace-update";
    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 20000;

    static final int KIND_AVAILABLE = 0;
    static final int KIND_UP_TO_DATE = 1;
    static final int KIND_FAILED = 2;

    static final class CheckResult {
        final int kind;
        final UpdateManifest manifest;
        final int messageRes;
        final boolean retryable;

        private CheckResult(int kind, UpdateManifest manifest, int messageRes, boolean retryable) {
            this.kind = kind;
            this.manifest = manifest;
            this.messageRes = messageRes;
            this.retryable = retryable;
        }

        static CheckResult available(UpdateManifest manifest) {
            return new CheckResult(KIND_AVAILABLE, manifest, 0, false);
        }

        static CheckResult upToDate() {
            return new CheckResult(KIND_UP_TO_DATE, null, 0, false);
        }

        static CheckResult failed(int messageRes, boolean retryable) {
            return new CheckResult(KIND_FAILED, null, messageRes, retryable);
        }
    }

    private UpdateChecker() {
    }

    static CheckResult check(String manifestUrl, int currentVersionCode, UpdateTrust trust) {
        if (manifestUrl == null || manifestUrl.trim().isEmpty()) {
            return CheckResult.failed(R.string.update_not_available_here, false);
        }
        String url = manifestUrl.trim();
        try {
            UpdateHttpClient.requireHttps(url);
        } catch (IOException e) {
            return CheckResult.failed(R.string.update_not_set_up, false);
        }

        // GitHub Pages is fronted by a CDN; a unique query string keeps a
        // just-published manifest from being hidden by a stale cached copy.
        String requestUrl = url + (url.contains("?") ? "&" : "?") + "t=" + System.currentTimeMillis();
        HttpURLConnection conn = null;
        try {
            conn = UpdateHttpClient.open(requestUrl, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
            String raw = UpdateHttpClient.readManifest(conn);
            conn = null;

            SignedUpdateManifest.Result verified = SignedUpdateManifest.verify(raw, trust);
            if (!verified.verified()) {
                Log.w(TAG, "update manifest rejected: " + verified.reason);
                return CheckResult.failed(verified.retryable
                        ? R.string.update_unsafe_retry
                        : R.string.update_signature_error, verified.retryable);
            }
            if (verified.manifest.isNewerThan(currentVersionCode)) {
                return CheckResult.available(verified.manifest);
            }
            return CheckResult.upToDate();
        } catch (UpdateHttpClient.HttpStatusException e) {
            Log.w(TAG, "update check failed: HTTP " + e.code);
            return CheckResult.failed(R.string.update_network_error, true);
        } catch (IOException e) {
            Log.w(TAG, "update check failed: " + e.getMessage());
            return CheckResult.failed(R.string.update_network_error, true);
        } catch (RuntimeException e) {
            Log.w(TAG, "update check failed", e);
            return CheckResult.failed(R.string.update_check_error, true);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
