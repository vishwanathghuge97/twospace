package net.typeblog.shelter.update;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;

import net.typeblog.shelter.R;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Hands the verified APK to Android's package installer through an install
 * session. The user still confirms the install in Android's own dialog; nothing
 * is installed silently.
 */
final class UpdateInstaller {
    static final int RESULT_STARTED = 0;
    static final int RESULT_PERMISSION_NEEDED = 1;
    static final int RESULT_FAILED = 2;

    static final class InstallResult {
        final int kind;
        final int messageRes;

        private InstallResult(int kind, int messageRes) {
            this.kind = kind;
            this.messageRes = messageRes;
        }

        static InstallResult started() {
            return new InstallResult(RESULT_STARTED, 0);
        }

        static InstallResult permissionNeeded() {
            return new InstallResult(RESULT_PERMISSION_NEEDED, 0);
        }

        static InstallResult failed(int messageRes) {
            return new InstallResult(RESULT_FAILED, messageRes);
        }
    }

    private static final String TAG = "twospace-update";
    private static final String SESSION_APK_NAME = "base.apk";
    private static final int COPY_BUFFER_BYTES = 64 * 1024;

    private UpdateInstaller() {
    }

    static boolean canRequestPackageInstalls(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return context.getPackageManager().canRequestPackageInstalls();
        }
        // API 24-25 use the global "Unknown sources" setting; Android prompts.
        return true;
    }

    /** Opens the per-app "install unknown apps" screen; user must flip the switch. */
    static boolean openInstallPermissionSettings(Context context) {
        Uri packageUri = Uri.parse("package:" + context.getPackageName());
        Intent[] candidates = new Intent[]{
                new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, packageUri),
                new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES),
                new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri),
                new Intent(Settings.ACTION_SETTINGS)
        };
        for (Intent intent : candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                context.startActivity(intent);
                return true;
            } catch (RuntimeException ignored) {
                // try the next fallback
            }
        }
        return false;
    }

    static InstallResult install(Context context, File apk, UpdateManifest manifest) {
        if (!canRequestPackageInstalls(context)) return InstallResult.permissionNeeded();

        PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(context.getPackageName());
        params.setSize(apk.length());
        params.setInstallReason(PackageManager.INSTALL_REASON_USER);

        int sessionId = -1;
        boolean committed = false;
        try {
            sessionId = installer.createSession(params);
            PackageInstaller.Session session = installer.openSession(sessionId);
            try {
                InputStream in = new FileInputStream(apk);
                try {
                    OutputStream out = session.openWrite(SESSION_APK_NAME, 0, apk.length());
                    try {
                        byte[] buffer = new byte[COPY_BUFFER_BYTES];
                        int read;
                        while ((read = in.read(buffer)) >= 0) {
                            out.write(buffer, 0, read);
                        }
                        session.fsync(out);
                    } finally {
                        out.close();
                    }
                } finally {
                    in.close();
                }

                // Written before the installer opens because a successful
                // install replaces this process immediately.
                UpdatePrefs.markPending(context, manifest.versionCode);
                // The system fills in the status (and the confirmation intent)
                // through this PendingIntent, so it must be mutable on 12+.
                session.commit(statusIntent(context, sessionId, manifest.versionCode).getIntentSender());
                committed = true;
            } finally {
                session.close();
            }
            return InstallResult.started();
        } catch (Exception e) {
            Log.w(TAG, "install session failed", e);
            return InstallResult.failed(R.string.update_install_failed);
        } finally {
            if (!committed) {
                UpdatePrefs.clearPending(context);
                if (sessionId != -1) {
                    try {
                        installer.abandonSession(sessionId);
                    } catch (RuntimeException ignored) {
                        // session already gone
                    }
                }
            }
        }
    }

    private static PendingIntent statusIntent(Context context, int sessionId, int versionCode) {
        Intent callback = new Intent(context, UpdateInstallReceiver.class);
        callback.setAction(UpdateInstallReceiver.ACTION_INSTALL_STATUS);
        callback.putExtra(UpdateInstallReceiver.EXTRA_VERSION_CODE, versionCode);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags |= PendingIntent.FLAG_MUTABLE;
        }
        return PendingIntent.getBroadcast(context, sessionId, callback, flags);
    }
}
