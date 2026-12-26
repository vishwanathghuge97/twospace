package net.typeblog.shelter.update;

import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;

/**
 * Downloads the verified manifest's APK into the app's private cache.
 *
 * The download is bounded by the signed size, retried with backoff on
 * transient failures (never on permanent 4xx), and any partial file is deleted
 * on failure or cancel.
 */
final class UpdateDownloader {
    interface ProgressListener {
        void onProgress(long bytes, long total);
    }

    interface CancelSignal {
        boolean isCancelled();

        void setConnection(HttpURLConnection connection);
    }

    static final class DownloadException extends Exception {
        final boolean retryable;

        DownloadException(String message, boolean retryable) {
            super(message);
            this.retryable = retryable;
        }
    }

    private static final String TAG = "twospace-update";
    private static final String UPDATE_DIR = "twospace-updates";
    private static final int BUFFER_BYTES = 64 * 1024;
    private static final long PROGRESS_STEP_BYTES = 256 * 1024L;
    private static final int MAX_ATTEMPTS = 3;
    private static final long RETRY_BASE_DELAY_MS = 1500L;
    private static final long RETRY_MAX_DELAY_MS = 6000L;
    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 60000;

    private UpdateDownloader() {
    }

    static File download(File cacheDir, UpdateManifest manifest,
                         ProgressListener listener, CancelSignal cancel) throws DownloadException {
        File dir = new File(cacheDir, UPDATE_DIR);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new DownloadException("could not create the update folder", false);
        }
        // A previous attempt (or an old version) is never reused.
        deleteChildren(dir);

        File target = new File(dir, "twospace-" + manifest.versionCode + ".apk");
        File partial = new File(dir, target.getName() + ".part");
        //noinspection ResultOfMethodCallIgnored
        target.delete();

        boolean completed = false;
        try {
            int attempt = 0;
            while (true) {
                attempt++;
                //noinspection ResultOfMethodCallIgnored
                partial.delete();
                if (cancel.isCancelled()) throw new DownloadException("cancelled", false);
                try {
                    downloadAttempt(manifest, partial, listener, cancel);
                    if (!partial.renameTo(target)) {
                        //noinspection ResultOfMethodCallIgnored
                        target.delete();
                        if (!partial.renameTo(target)) {
                            throw new IOException("could not keep the downloaded update");
                        }
                    }
                    completed = true;
                    return target;
                } catch (IOException e) {
                    //noinspection ResultOfMethodCallIgnored
                    partial.delete();
                    if (cancel.isCancelled()) throw new DownloadException("cancelled", false);
                    boolean retryable = isRetryable(e);
                    if (!retryable || attempt >= MAX_ATTEMPTS) {
                        Log.e(TAG, "update download failed after " + attempt + " attempt(s): " + e.getMessage());
                        throw new DownloadException("download failed", retryable);
                    }
                    long waitMs = Math.min(RETRY_BASE_DELAY_MS * (1L << (attempt - 1)), RETRY_MAX_DELAY_MS);
                    Log.w(TAG, "update download attempt " + attempt + "/" + MAX_ATTEMPTS
                            + " failed: " + e.getMessage() + "; retrying in " + waitMs + "ms");
                    try {
                        Thread.sleep(waitMs);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new DownloadException("cancelled", false);
                    }
                }
            }
        } finally {
            if (!completed) {
                //noinspection ResultOfMethodCallIgnored
                partial.delete();
                //noinspection ResultOfMethodCallIgnored
                target.delete();
            }
        }
    }

    private static void downloadAttempt(UpdateManifest manifest, File partial,
                                        ProgressListener listener, CancelSignal cancel) throws IOException {
        HttpURLConnection conn = null;
        try {
            conn = UpdateHttpClient.open(manifest.apkUrl, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
            cancel.setConnection(conn);
            if (cancel.isCancelled()) throw new IOException("cancelled");
            int code = conn.getResponseCode();
            if (code != 200) throw new UpdateHttpClient.HttpStatusException(code);
            long declared = conn.getContentLengthLong();
            if (declared >= 0 && declared != manifest.sizeBytes) {
                throw new IOException("unexpected content length " + declared);
            }

            long total = 0;
            long lastReported = -1;
            InputStream in = conn.getInputStream();
            try {
                FileOutputStream out = new FileOutputStream(partial);
                try {
                    byte[] buffer = new byte[BUFFER_BYTES];
                    while (true) {
                        if (cancel.isCancelled()) throw new IOException("cancelled");
                        int read = in.read(buffer);
                        if (read < 0) break;
                        total += read;
                        if (total > manifest.sizeBytes) {
                            throw new IOException("update is larger than expected");
                        }
                        out.write(buffer, 0, read);
                        if (total - lastReported >= PROGRESS_STEP_BYTES || total == manifest.sizeBytes) {
                            if (listener != null) listener.onProgress(total, manifest.sizeBytes);
                            lastReported = total;
                        }
                    }
                    out.flush();
                    out.getFD().sync();
                } finally {
                    out.close();
                }
            } finally {
                in.close();
            }
            if (total != manifest.sizeBytes) {
                throw new IOException("update is " + total + " bytes, expected " + manifest.sizeBytes);
            }
        } finally {
            cancel.setConnection(null);
            if (conn != null) conn.disconnect();
        }
    }

    private static boolean isRetryable(IOException e) {
        if (e instanceof UpdateHttpClient.HttpStatusException) {
            int code = ((UpdateHttpClient.HttpStatusException) e).code;
            return code == 408 || code == 429 || (code >= 500 && code <= 599);
        }
        // Timeouts, resets, DNS failures, truncated bodies and similar
        // transport problems are all worth one more attempt.
        return true;
    }

    static void deleteChildren(File dir) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File file : files) deleteRecursively(file);
    }

    private static void deleteRecursively(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) deleteRecursively(child);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    static void cleanup(File cacheDir) {
        deleteChildren(new File(cacheDir, UPDATE_DIR));
    }
}
