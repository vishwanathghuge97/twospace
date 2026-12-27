package net.typeblog.shelter.update;

import android.app.Activity;
import android.content.Context;
import android.content.DialogInterface;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.appcompat.app.AlertDialog;

import net.typeblog.shelter.BuildConfig;
import net.typeblog.shelter.R;

import java.io.File;
import java.net.HttpURLConnection;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Lifecycle-bound orchestration for the manual "Check for updates" flow.
 * All network and disk work runs on a background thread; dialogs and callbacks
 * run on the main thread. Leaving the screen cancels any in-flight check or
 * download (except while Android's installer is already confirming).
 */
public final class UpdateController {
    private static final String TAG = "twospace-update";

    private static final int PHASE_IDLE = 0;
    private static final int PHASE_CHECK = 1;
    private static final int PHASE_DOWNLOAD = 2;
    private static final int PHASE_VERIFY = 3;
    private static final int PHASE_INSTALL = 4;

    private final Activity mActivity;
    private final Handler mMain = new Handler(Looper.getMainLooper());

    private ExecutorService mExecutor;
    private volatile boolean mCancelled;
    private volatile int mPhase = PHASE_IDLE;
    private volatile HttpURLConnection mActiveConnection;
    private AlertDialog mDialog;
    private UpdateManifest mPendingManifest;
    private boolean mAwaitingPermission;

    public UpdateController(Activity activity) {
        mActivity = activity;
    }

    /** Entry point: Settings → About → Check for updates. */
    public void startCheck() {
        if (mPhase != PHASE_IDLE) return;
        mPhase = PHASE_CHECK;
        mCancelled = false;
        mPendingManifest = null;

        final String manifestUrl = BuildConfig.UPDATE_MANIFEST_URL;
        final int currentVersionCode = BuildConfig.VERSION_CODE;
        showProgress(mActivity.getString(R.string.update_checking), true);

        mExecutor = Executors.newSingleThreadExecutor();
        mExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final UpdateChecker.CheckResult result =
                        UpdateChecker.check(manifestUrl, currentVersionCode, UpdateTrust.pinned());
                mMain.post(new Runnable() {
                    @Override
                    public void run() {
                        if (mCancelled) return;
                        mPhase = PHASE_IDLE;
                        dismissDialog();
                        handleCheckResult(result);
                    }
                });
            }
        });
    }

    /** Call from the host's onResume: resumes after the install-permission screen. */
    public void onResume() {
        if (mPhase == PHASE_INSTALL) {
            // Returned from Android's installer (e.g. user cancelled it).
            mPhase = PHASE_IDLE;
        }
        if (mAwaitingPermission) {
            mAwaitingPermission = false;
            UpdateManifest manifest = mPendingManifest;
            if (manifest != null) {
                if (UpdateInstaller.canRequestPackageInstalls(mActivity)) {
                    mPendingManifest = null;
                    onUpdateClicked(manifest);
                } else {
                    // Came back without allowing installs; offer the screen again.
                    showPermissionDialog();
                }
            }
        }
    }

    /** Call from the host's onStop: cancel in-flight work unless installing. */
    public void onStop() {
        if (mPhase != PHASE_INSTALL) {
            cancel();
        }
    }

    /** Call from the host's onDestroy. */
    public void onDestroy() {
        if (mPhase != PHASE_INSTALL) {
            cancel();
        }
        mMain.removeCallbacksAndMessages(null);
    }

    private void cancel() {
        mCancelled = true;
        mPhase = PHASE_IDLE;
        HttpURLConnection connection = mActiveConnection;
        if (connection != null) {
            try {
                connection.disconnect();
            } catch (RuntimeException ignored) {
                // already closed
            }
        }
        if (mExecutor != null) {
            mExecutor.shutdownNow();
            mExecutor = null;
        }
        dismissDialog();
        UpdateDownloader.cleanup(mActivity.getCacheDir());
    }

    private void handleCheckResult(UpdateChecker.CheckResult result) {
        if (result.kind == UpdateChecker.KIND_AVAILABLE) {
            // Always show what the update is first; the install permission is
            // only requested after the user taps Update.
            showAvailableDialog(result.manifest);
        } else if (result.kind == UpdateChecker.KIND_UP_TO_DATE) {
            showMessageDialog(mActivity.getString(R.string.update_up_to_date));
        } else {
            showErrorDialog(mActivity.getString(result.messageRes), result.retryable, new Runnable() {
                @Override
                public void run() {
                    startCheck();
                }
            });
        }
    }

    private void showAvailableDialog(final UpdateManifest manifest) {
        StringBuilder message = new StringBuilder();
        message.append(mActivity.getString(R.string.update_version_line,
                manifest.versionName, formatSize(manifest.sizeBytes)));
        if (!manifest.notes.isEmpty()) {
            message.append("\n\n").append(mActivity.getString(R.string.update_notes))
                    .append("\n").append(manifest.notes);
        }
        dismissDialog();
        mDialog = new AlertDialog.Builder(mActivity)
                .setTitle(R.string.update_available_title)
                .setMessage(message.toString())
                .setPositiveButton(R.string.update_download, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        onUpdateClicked(manifest);
                    }
                })
                .setNegativeButton(R.string.update_not_now, null)
                .show();
    }

    private void onUpdateClicked(final UpdateManifest manifest) {
        if (!UpdateInstaller.canRequestPackageInstalls(mActivity)) {
            mPendingManifest = manifest;
            showPermissionDialog();
            return;
        }
        if (isMetered()) {
            showMeteredDialog(manifest);
        } else {
            startDownload(manifest);
        }
    }

    private void showPermissionDialog() {
        dismissDialog();
        mDialog = new AlertDialog.Builder(mActivity)
                .setTitle(R.string.update_permission_title)
                .setMessage(R.string.update_permission_body)
                .setPositiveButton(R.string.update_open_settings, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        mAwaitingPermission = true;
                        if (!UpdateInstaller.openInstallPermissionSettings(mActivity)) {
                            mAwaitingPermission = false;
                            mPendingManifest = null;
                        }
                    }
                })
                .setNegativeButton(R.string.update_not_now, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        mPendingManifest = null;
                        mAwaitingPermission = false;
                    }
                })
                .show();
    }

    private void showMeteredDialog(final UpdateManifest manifest) {
        dismissDialog();
        mDialog = new AlertDialog.Builder(mActivity)
                .setTitle(R.string.update_metered_title)
                .setMessage(mActivity.getString(R.string.update_metered_body, formatSize(manifest.sizeBytes)))
                .setPositiveButton(R.string.update_download, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        startDownload(manifest);
                    }
                })
                .setNegativeButton(R.string.update_not_now, null)
                .show();
    }

    private void startDownload(final UpdateManifest manifest) {
        if (mPhase != PHASE_IDLE) return;
        mPhase = PHASE_DOWNLOAD;
        mCancelled = false;
        showProgress(mActivity.getString(R.string.update_download_progress, 0), true);

        final File cacheDir = mActivity.getCacheDir();
        mExecutor = Executors.newSingleThreadExecutor();
        mExecutor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    File apk = UpdateDownloader.download(cacheDir, manifest,
                            new UpdateDownloader.ProgressListener() {
                                @Override
                                public void onProgress(long bytes, long total) {
                                    final int percent = total > 0
                                            ? (int) Math.min(100, (bytes * 100) / total) : 0;
                                    mMain.post(new Runnable() {
                                        @Override
                                        public void run() {
                                            if (!mCancelled && mDialog != null) {
                                                mDialog.setMessage(mActivity.getString(
                                                        R.string.update_download_progress, percent));
                                            }
                                        }
                                    });
                                }
                            },
                            new UpdateDownloader.CancelSignal() {
                                @Override
                                public boolean isCancelled() {
                                    return mCancelled;
                                }

                                @Override
                                public void setConnection(HttpURLConnection connection) {
                                    mActiveConnection = connection;
                                    if (mCancelled && connection != null) {
                                        try {
                                            connection.disconnect();
                                        } catch (RuntimeException ignored) {
                                            // already closed
                                        }
                                    }
                                }
                            });
                    if (mCancelled) return;

                    mPhase = PHASE_VERIFY;
                    mMain.post(new Runnable() {
                        @Override
                        public void run() {
                            if (!mCancelled) {
                                showProgress(mActivity.getString(R.string.update_verifying), false);
                            }
                        }
                    });

                    final UpdateVerifier.Result verification =
                            UpdateVerifier.verify(mActivity, apk, manifest, BuildConfig.VERSION_CODE);
                    if (!verification.ok) {
                        mMain.post(new Runnable() {
                            @Override
                            public void run() {
                                if (mCancelled) return;
                                mPhase = PHASE_IDLE;
                                dismissDialog();
                                showErrorDialog(mActivity.getString(verification.messageRes),
                                        verification.retryable, new Runnable() {
                                    @Override
                                    public void run() {
                                        startDownload(manifest);
                                    }
                                });
                            }
                        });
                        return;
                    }

                    mPhase = PHASE_INSTALL;
                    mMain.post(new Runnable() {
                        @Override
                        public void run() {
                            if (!mCancelled) {
                                showProgress(mActivity.getString(R.string.update_installing), false);
                            }
                        }
                    });

                    final UpdateInstaller.InstallResult install =
                            UpdateInstaller.install(mActivity, apk, manifest);
                    mMain.post(new Runnable() {
                        @Override
                        public void run() {
                            if (mCancelled) return;
                            dismissDialog();
                            if (install.kind == UpdateInstaller.RESULT_STARTED) {
                                // Android's installer dialog is now in front;
                                // UpdateInstallReceiver handles the result.
                            } else if (install.kind == UpdateInstaller.RESULT_PERMISSION_NEEDED) {
                                mPhase = PHASE_IDLE;
                                mPendingManifest = manifest;
                                showPermissionDialog();
                            } else {
                                mPhase = PHASE_IDLE;
                                showErrorDialog(mActivity.getString(install.messageRes), true, new Runnable() {
                                    @Override
                                    public void run() {
                                        startDownload(manifest);
                                    }
                                });
                            }
                        }
                    });
                } catch (final UpdateDownloader.DownloadException e) {
                    if (mCancelled) return;
                    mMain.post(new Runnable() {
                        @Override
                        public void run() {
                            if (mCancelled) return;
                            mPhase = PHASE_IDLE;
                            dismissDialog();
                            showErrorDialog(mActivity.getString(e.retryable
                                            ? R.string.update_download_error
                                            : R.string.update_download_error_later),
                                    e.retryable, new Runnable() {
                                        @Override
                                        public void run() {
                                            startDownload(manifest);
                                        }
                                    });
                        }
                    });
                } catch (final RuntimeException e) {
                    Log.w(TAG, "update failed", e);
                    mMain.post(new Runnable() {
                        @Override
                        public void run() {
                            if (mCancelled) return;
                            mPhase = PHASE_IDLE;
                            dismissDialog();
                            showErrorDialog(mActivity.getString(R.string.update_install_failed),
                                    true, new Runnable() {
                                        @Override
                                        public void run() {
                                            startDownload(manifest);
                                        }
                                    });
                        }
                    });
                }
            }
        });
    }

    private void showProgress(String message, boolean cancelable) {
        dismissDialog();
        AlertDialog.Builder builder = new AlertDialog.Builder(mActivity)
                .setMessage(message)
                .setCancelable(cancelable);
        if (cancelable) {
            builder.setNegativeButton(R.string.update_cancel, new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dialog, int which) {
                    cancel();
                }
            });
            // Back / tapping outside must cancel the work too, not just hide
            // the dialog while the download keeps running.
            builder.setOnCancelListener(new DialogInterface.OnCancelListener() {
                @Override
                public void onCancel(DialogInterface dialog) {
                    cancel();
                }
            });
        }
        mDialog = builder.show();
    }

    private void showMessageDialog(String message) {
        dismissDialog();
        mDialog = new AlertDialog.Builder(mActivity)
                .setMessage(message)
                .setPositiveButton(R.string.update_ok, null)
                .show();
    }

    private void showErrorDialog(String message, boolean retryable, final Runnable retryAction) {
        dismissDialog();
        AlertDialog.Builder builder = new AlertDialog.Builder(mActivity)
                .setMessage(message);
        if (retryable && retryAction != null) {
            builder.setPositiveButton(R.string.update_retry, new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dialog, int which) {
                    retryAction.run();
                }
            });
            builder.setNegativeButton(R.string.update_not_now, null);
        } else {
            builder.setPositiveButton(R.string.update_ok, null);
        }
        mDialog = builder.show();
    }

    private void dismissDialog() {
        if (mDialog != null) {
            try {
                mDialog.dismiss();
            } catch (RuntimeException ignored) {
                // activity already gone
            }
            mDialog = null;
        }
    }

    private boolean isMetered() {
        try {
            ConnectivityManager cm = (ConnectivityManager) mActivity.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return true;
            Network network = cm.getActiveNetwork();
            if (network == null) return true;
            NetworkCapabilities caps = cm.getNetworkCapabilities(network);
            if (caps == null) return true;
            return !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
        } catch (RuntimeException e) {
            // Network state unavailable: ask before a possibly large download
            // instead of crashing or assuming Wi-Fi.
            Log.w(TAG, "could not read network state", e);
            return true;
        }
    }

    private static String formatSize(long bytes) {
        return String.format(Locale.US, "%.1f MB", bytes / 1048576.0);
    }
}
