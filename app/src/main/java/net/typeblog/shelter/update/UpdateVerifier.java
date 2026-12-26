package net.typeblog.shelter.update;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import android.util.Log;

import net.typeblog.shelter.R;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * The install gate. The manifest's SHA-256 protects the download, while the
 * package name, version code and signing certificate protect the phone from a
 * valid-looking file signed by somebody else.
 */
final class UpdateVerifier {
    private static final String TAG = "twospace-update";
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    static final class Result {
        final boolean ok;
        final int messageRes;
        /** Whether downloading again could plausibly fix this. */
        final boolean retryable;

        private Result(boolean ok, int messageRes, boolean retryable) {
            this.ok = ok;
            this.messageRes = messageRes;
            this.retryable = retryable;
        }

        static Result ok() {
            return new Result(true, 0, false);
        }

        static Result failed(int messageRes, boolean retryable) {
            return new Result(false, messageRes, retryable);
        }
    }

    private UpdateVerifier() {
    }

    static Result verify(Context context, File apk, UpdateManifest manifest, int currentVersionCode) {
        if (!apk.isFile()) return failDownload(apk, "downloaded file is missing");
        if (apk.length() != manifest.sizeBytes) {
            return failDownload(apk, "size is " + apk.length() + ", expected " + manifest.sizeBytes);
        }
        if (!sha256(apk).equals(manifest.sha256)) {
            return failDownload(apk, "SHA-256 does not match the manifest");
        }
        if (manifest.versionCode <= currentVersionCode) {
            return failIdentity(apk, "version " + manifest.versionCode + " is not newer than "
                    + currentVersionCode, R.string.update_verify_wrong_app);
        }

        PackageManager pm = context.getPackageManager();
        int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                ? PackageManager.GET_SIGNING_CERTIFICATES
                : PackageManager.GET_SIGNATURES;

        PackageInfo archive;
        try {
            archive = pm.getPackageArchiveInfo(apk.getAbsolutePath(), flags);
        } catch (RuntimeException e) {
            Log.e(TAG, "could not read the downloaded APK", e);
            archive = null;
        }
        if (archive == null) return failDownload(apk, "could not read the downloaded APK");

        if (!context.getPackageName().equals(archive.packageName)) {
            return failIdentity(apk, "package " + archive.packageName + " is not "
                    + context.getPackageName(), R.string.update_verify_wrong_app);
        }
        if (packageVersionCode(archive) != manifest.versionCode) {
            return failIdentity(apk, "APK version " + packageVersionCode(archive)
                    + " does not match " + manifest.versionCode, R.string.update_verify_wrong_app);
        }

        PackageInfo installed;
        try {
            installed = pm.getPackageInfo(context.getPackageName(), flags);
        } catch (PackageManager.NameNotFoundException e) {
            Log.e(TAG, "could not read the installed package", e);
            installed = null;
        }
        if (installed == null) return failIdentity(apk, "could not read the installed app",
                R.string.update_verify_wrong_app);

        Set<String> archiveSigners = currentSignerHashes(archive);
        Set<String> installedSigners = currentSignerHashes(installed);
        if (archiveSigners.isEmpty()) {
            return failIdentity(apk, "the downloaded APK has no signing certificate",
                    R.string.update_verify_wrong_signer);
        }
        if (installedSigners.isEmpty()) {
            return failIdentity(apk, "the installed app has no signing certificate",
                    R.string.update_verify_wrong_app);
        }
        // Current signer sets must be IDENTICAL: an APK signed by the current
        // key plus an extra key is a different signer identity to Android.
        if (!archiveSigners.equals(installedSigners)) {
            return failIdentity(apk, "the downloaded APK was signed by a different key",
                    R.string.update_verify_wrong_signer);
        }

        return Result.ok();
    }

    /** Download/file problems can be retried; identity mismatches cannot. */
    private static Result failDownload(File apk, String detail) {
        Log.e(TAG, "update verification failed: " + detail);
        //noinspection ResultOfMethodCallIgnored
        apk.delete();
        return Result.failed(R.string.update_verify_download_error, true);
    }

    private static Result failIdentity(File apk, String detail, int messageRes) {
        Log.e(TAG, "update verification failed: " + detail);
        //noinspection ResultOfMethodCallIgnored
        apk.delete();
        return Result.failed(messageRes, false);
    }

    private static long packageVersionCode(PackageInfo info) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return info.getLongVersionCode();
        }
        //noinspection deprecation
        return info.versionCode;
    }

    private static Set<String> currentSignerHashes(PackageInfo info) {
        Signature[] signatures;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            if (info.signingInfo == null) return new LinkedHashSet<>();
            // Current signers only; certificate history is not the identity
            // Android checks an update against.
            signatures = info.signingInfo.getApkContentsSigners();
        } else {
            //noinspection deprecation
            signatures = info.signatures;
        }
        Set<String> out = new LinkedHashSet<>();
        if (signatures == null) return out;
        for (Signature signature : signatures) {
            out.add(sha256(signature.toByteArray()));
        }
        return out;
    }

    static String sha256(File file) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            InputStream in = new FileInputStream(file);
            try {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) >= 0) {
                    digest.update(buffer, 0, read);
                }
            } finally {
                in.close();
            }
            return toHex(digest.digest());
        } catch (Exception e) {
            throw new IllegalStateException("could not hash the update", e);
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            return toHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            int value = b & 0xFF;
            out.append(HEX[value >>> 4]).append(HEX[value & 0x0F]);
        }
        return out.toString();
    }
}
