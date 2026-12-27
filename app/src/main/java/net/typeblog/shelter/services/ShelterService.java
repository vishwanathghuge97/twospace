package net.typeblog.shelter.services;

import android.app.Activity;
import android.app.Service;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;
import android.util.Log;

import androidx.annotation.Nullable;

import net.typeblog.shelter.R;
import net.typeblog.shelter.ShelterApplication;
import net.typeblog.shelter.receivers.ShelterDeviceAdminReceiver;
import net.typeblog.shelter.ui.DummyActivity;
import net.typeblog.shelter.util.ApplicationInfoWrapper;
import net.typeblog.shelter.util.FileProviderProxy;
import net.typeblog.shelter.util.UriForwardProxy;
import net.typeblog.shelter.util.Utility;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.stream.Collectors;

public class ShelterService extends Service {
    public static final int RESULT_CANNOT_INSTALL_SYSTEM_APP = 100001;
    public static final int RESULT_OPERATION_FAILED = 100002;

    private static final int NOTIFICATION_ID = 0x49a11;
    private DevicePolicyManager mPolicyManager = null;
    private boolean mIsProfileOwner = false;
    private PackageManager mPackageManager = null;
    private ComponentName mAdminComponent = null;
    // When we need to start an activity, we need something else to do it for us
    // as per background limitation of Android 10
    // We mostly need this for app cloning / installation
    // (we could probably just invoke DummyActivity directly from the other side,
    //  but there are cases where DummyActivity isn't needed, e.g. when cloning
    //  system applications. These cases can be handled without DummyActivity
    //  and without any visual interference.)
    // Note that this proxy can only start activity that is accessible to the
    // main profile and within the application itself.
    private IStartActivityProxy mStartActivityProxy = null;
    private IShelterService.Stub mBinder = new IShelterService.Stub() {
        @Override
        public void ping() {
            // Do nothing, just let the other side know we are alive
        }

        @Override
        public void stopShelterService(boolean kill) {
            // dirty: just wait for some time and kill this service itself
            new Thread(() -> {
                try {
                    Thread.sleep(1);
                } catch (Exception e) {

                }

                ((ShelterApplication) getApplication()).unbindShelterService();

                if (kill && !(mIsProfileOwner && FreezeService.hasPendingAppToFreeze())) {
                    // Just kill the entire process if this signal is received and the process has nothing to do
                    System.exit(0);
                }
            }).start();
        }

        @Override
        public void getApps(IGetAppsCallback callback) {
            new Thread(() -> {
                List<ApplicationInfoWrapper> list = null;
                try {
                    int pmFlags = PackageManager.MATCH_DISABLED_COMPONENTS | PackageManager.MATCH_UNINSTALLED_PACKAGES;
                    list = mPackageManager.getInstalledApplications(pmFlags)
                            .stream()
                            .filter((it) -> !it.packageName.equals(getPackageName()))
                            .filter((it) -> {
                                boolean isSystem = (it.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                                boolean isHidden = isHidden(it.packageName);
                                boolean isInstalled = (it.flags & ApplicationInfo.FLAG_INSTALLED) != 0;
                                boolean canLaunch = mPackageManager.getLaunchIntentForPackage(it.packageName) != null;

                                return (!isSystem && isInstalled) || isHidden || canLaunch;
                            })
                            .map(ApplicationInfoWrapper::new)
                            .map((it) -> it.loadLabel(mPackageManager)
                                    .setHidden(isHidden(it.getPackageName())))
                            .sorted((x, y) -> {
                                // Sort hidden apps at the last
                                if (x.isHidden() && !y.isHidden()) {
                                    return 1;
                                } else if (!x.isHidden() && y.isHidden()) {
                                    return -1;
                                } else {
                                    return x.getLabel().compareTo(y.getLabel());
                                }
                            })
                            .collect(Collectors.toList());
                } catch (RuntimeException e) {
                    // Report an error to the UI with a null list instead of
                    // leaving it on the loading spinner forever.
                    Log.w("ShelterService", "Could not load apps", e);
                }

                try {
                    callback.callback(list);
                } catch (RemoteException e) {
                    // Do Nothing
                }
            }).start();
        }

        @Override
        public void loadIcon(ApplicationInfoWrapper info, ILoadIconCallback callback) {
            new Thread(() -> {
                Bitmap icon = null;
                try {
                    icon = Utility.drawableToBitmap(info.getInfo().loadUnbadgedIcon(mPackageManager));
                } catch (RuntimeException e) {
                    Log.w("ShelterService", "Could not load icon", e);
                }

                try {
                    callback.callback(icon);
                } catch (RemoteException e) {
                    // Do Nothing
                }
            }).start();
        }

        @Override
        public void installApp(ApplicationInfoWrapper app, IAppInstallCallback callback) throws RemoteException {
            if (!app.isSystem()) {
                // Installing a non-system app requires firing up PackageInstaller
                // Delegate this operation to DummyActivity because
                // Only it can receive a result
                Intent intent = new Intent(DummyActivity.INSTALL_PACKAGE);
                intent.setComponent(new ComponentName(ShelterService.this, DummyActivity.class));
                intent.putExtra("package", app.getPackageName());
                intent.putExtra("apk", app.getSourceDir());
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                    intent.putExtra("split_apks", app.getSplitApks());

                // Send the callback to the DummyActivity
                Bundle callbackExtra = new Bundle();
                callbackExtra.putBinder("callback", callback.asBinder());
                intent.putExtra("callback", callbackExtra);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                DummyActivity.registerSameProcessRequest(intent);
                if (mStartActivityProxy == null) {
                    callback.callback(RESULT_OPERATION_FAILED);
                    return;
                }
                try {
                    mStartActivityProxy.startActivity(intent);
                } catch (RuntimeException | RemoteException e) {
                    Log.w("ShelterService", "Could not start installer", e);
                    callback.callback(RESULT_OPERATION_FAILED);
                }
            } else {
                int result = RESULT_CANNOT_INSTALL_SYSTEM_APP;
                if (mIsProfileOwner) {
                    try {
                        // We can only enable system apps in our own profile
                        mPolicyManager.enableSystemApp(
                                mAdminComponent,
                                app.getPackageName());

                        // Also set the hidden state to false.
                        mPolicyManager.setApplicationHidden(
                                mAdminComponent,
                                app.getPackageName(), false);
                        result = Activity.RESULT_OK;
                    } catch (RuntimeException e) {
                        Log.w("ShelterService", "Could not enable system app", e);
                        result = RESULT_OPERATION_FAILED;
                    }
                }
                callback.callback(result);
            }
        }

        @Override
        public void installApk(UriForwardProxy uriForwarder, IAppInstallCallback callback) throws RemoteException {
            // Directly install an APK through a given Fd
            // instead of installing an existing one
            Intent intent = new Intent(DummyActivity.INSTALL_PACKAGE);
            intent.setComponent(new ComponentName(ShelterService.this, DummyActivity.class));
            // Generate a content Uri pointing to the Fd
            // DummyActivity is expected to release the Fd after finishing
            Uri uri = FileProviderProxy.setUriForwardProxy(uriForwarder, "apk");
            intent.putExtra("direct_install_apk", uri);

            // Send the callback to the DummyActivity
            Bundle callbackExtra = new Bundle();
            callbackExtra.putBinder("callback", callback.asBinder());
            intent.putExtra("callback", callbackExtra);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            DummyActivity.registerSameProcessRequest(intent);
            if (mStartActivityProxy == null) {
                callback.callback(RESULT_OPERATION_FAILED);
                return;
            }
            try {
                mStartActivityProxy.startActivity(intent);
            } catch (RuntimeException | RemoteException e) {
                Log.w("ShelterService", "Could not start installer", e);
                callback.callback(RESULT_OPERATION_FAILED);
            }
        }

        @Override
        public void uninstallApp(ApplicationInfoWrapper app, IAppInstallCallback callback) throws RemoteException {
            if (!app.isSystem()) {
                // Similarly, fire up DummyActivity to do uninstallation for us
                Intent intent = new Intent(DummyActivity.UNINSTALL_PACKAGE);
                intent.setComponent(new ComponentName(ShelterService.this, DummyActivity.class));
                intent.putExtra("package", app.getPackageName());

                // Send the callback to the DummyActivity
                Bundle callbackExtra = new Bundle();
                callbackExtra.putBinder("callback", callback.asBinder());
                intent.putExtra("callback", callbackExtra);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                DummyActivity.registerSameProcessRequest(intent);

                if (mStartActivityProxy == null) {
                    callback.callback(RESULT_OPERATION_FAILED);
                    return;
                }
                try {
                    mStartActivityProxy.startActivity(intent);
                } catch (RuntimeException | RemoteException e) {
                    Log.w("ShelterService", "Could not start uninstaller", e);
                    callback.callback(RESULT_OPERATION_FAILED);
                }
            } else {
                int result = RESULT_CANNOT_INSTALL_SYSTEM_APP;
                if (mIsProfileOwner) {
                    try {
                        // This is essentially the same as disabling the system app
                        // There is no way to reverse the "enableSystemApp" operation here
                        mPolicyManager.setApplicationHidden(
                                mAdminComponent,
                                app.getPackageName(), true);
                        result = Activity.RESULT_OK;
                    } catch (RuntimeException e) {
                        Log.w("ShelterService", "Could not hide system app", e);
                        result = RESULT_OPERATION_FAILED;
                    }
                }
                callback.callback(result);
            }
        }

        @Override
        public boolean freezeApp(ApplicationInfoWrapper app) {
            if (!mIsProfileOwner)
                return false;
            try {
                mPolicyManager.setApplicationHidden(
                        mAdminComponent,
                        app.getPackageName(), true);
                return true;
            } catch (RuntimeException e) {
                Log.w("ShelterService", "Could not pause app", e);
                return false;
            }
        }

        @Override
        public boolean unfreezeApp(ApplicationInfoWrapper app) {
            if (!mIsProfileOwner)
                return false;
            try {
                mPolicyManager.setApplicationHidden(
                        mAdminComponent,
                        app.getPackageName(), false);
                return true;
            } catch (RuntimeException e) {
                Log.w("ShelterService", "Could not resume app", e);
                return false;
            }
        }

        @Override
        public boolean hasUsageStatsPermission() {
            return Utility.checkUsageStatsPermission(ShelterService.this);
        }

        @Override
        public boolean hasSystemAlertPermission() {
            return Utility.checkSystemAlertPermission(ShelterService.this);
        }

        @Override
        public boolean hasAllFileAccessPermission() {
            return Utility.checkAllFileAccessPermission();
        }

        @Override
        public List<String> getCrossProfileWidgetProviders() {
            if (!mIsProfileOwner)
                return new ArrayList<>();
            try {
                List<String> providers = mPolicyManager.getCrossProfileWidgetProviders(mAdminComponent);
                return providers == null ? new ArrayList<>() : providers;
            } catch (RuntimeException e) {
                Log.w("ShelterService", "Could not read widget providers", e);
                return new ArrayList<>();
            }
        }

        @Override
        public boolean setCrossProfileWidgetProviderEnabled(String pkgName, boolean enabled) {
            if (!mIsProfileOwner)
                return false;
            try {
                if (enabled) {
                    return mPolicyManager.addCrossProfileWidgetProvider(mAdminComponent, pkgName);
                } else {
                    return mPolicyManager.removeCrossProfileWidgetProvider(mAdminComponent, pkgName);
                }
            } catch (RuntimeException e) {
                Log.w("ShelterService", "Could not change widget provider", e);
                return false;
            }
        }

        @Override
        public void setStartActivityProxy(IStartActivityProxy proxy) {
            mStartActivityProxy = proxy;
        }

        @Override
        public List<String> getCrossProfilePackages() {
            if (!mIsProfileOwner || Build.VERSION.SDK_INT < Build.VERSION_CODES.R)
                return new ArrayList<>();
            try {
                return new ArrayList<>(mPolicyManager.getCrossProfilePackages(mAdminComponent));
            } catch (RuntimeException e) {
                Log.w("ShelterService", "Could not read cross-profile packages", e);
                return new ArrayList<>();
            }
        }

        @Override
        public void setCrossProfilePackages(List<String> packages) {
            if (!mIsProfileOwner || Build.VERSION.SDK_INT < Build.VERSION_CODES.R || packages == null)
                return;
            try {
                mPolicyManager.setCrossProfilePackages(mAdminComponent, new HashSet<>(packages));
            } catch (RuntimeException e) {
                Log.w("ShelterService", "Could not change cross-profile packages", e);
            }
        }
    };

    @Override
    public void onCreate() {
        mPolicyManager = getSystemService(DevicePolicyManager.class);
        mPackageManager = getPackageManager();
        mIsProfileOwner = mPolicyManager.isProfileOwnerApp(getPackageName());
        mAdminComponent = new ComponentName(getApplicationContext(), ShelterDeviceAdminReceiver.class);
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        if (intent.getBooleanExtra("foreground", false)) {
            setForeground();
        }
        return mBinder;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        // Stop our foreground notification (if it was created at all) when
        // all clients have disconnected.
        // This helps to ensure no notification is left when the Shelter activity
        // is closed.
        stopForeground(true);
        return false;
    }

    private boolean isHidden(String packageName) {
        return mIsProfileOwner && mPolicyManager.isApplicationHidden(mAdminComponent, packageName);
    }

    private void setForeground() {
        startForeground(NOTIFICATION_ID, Utility.buildNotification(this,
                getString(R.string.app_name),
                getString(R.string.service_title),
                getString(R.string.service_desc),
                R.drawable.ic_notification_white_24dp));
    }
}
