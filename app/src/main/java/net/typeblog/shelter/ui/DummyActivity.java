package net.typeblog.shelter.ui;

import android.Manifest;
import android.app.Activity;
import android.app.PendingIntent;
import android.app.ProgressDialog;
import android.app.admin.DevicePolicyManager;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.StrictMode;
import android.view.LayoutInflater;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ProgressBar;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;

import net.typeblog.shelter.R;
import net.typeblog.shelter.ShelterApplication;
import net.typeblog.shelter.receivers.ShelterDeviceAdminReceiver;
import net.typeblog.shelter.services.FreezeService;
import net.typeblog.shelter.services.IAppInstallCallback;
import net.typeblog.shelter.services.IFileShuttleService;
import net.typeblog.shelter.services.IFileShuttleServiceCallback;
import net.typeblog.shelter.util.AuthenticationCrypto;
import net.typeblog.shelter.util.AuthenticationUtility;
import net.typeblog.shelter.util.FileProviderProxy;
import net.typeblog.shelter.util.InstallationProgressListener;
import net.typeblog.shelter.util.LocalStorageManager;
import net.typeblog.shelter.util.SettingsManager;
import net.typeblog.shelter.util.Utility;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// DummyActivity does nothing about presenting any UI
// It is a wrapper over various different operations
// that might be required to perform across user profiles
// which is only possible through Intents that are in
// the crossProfileIntentFilter
public class DummyActivity extends Activity {
    public static final String FINALIZE_PROVISION = "net.typeblog.shelter.action.FINALIZE_PROVISION";
    public static final String START_SERVICE = "net.typeblog.shelter.action.START_SERVICE";
    public static final String TRY_START_SERVICE = "net.typeblog.shelter.action.TRY_START_SERVICE";
    public static final String INSTALL_PACKAGE = "net.typeblog.shelter.action.INSTALL_PACKAGE";
    public static final String UNINSTALL_PACKAGE = "net.typeblog.shelter.action.UNINSTALL_PACKAGE";
    public static final String UNFREEZE_AND_LAUNCH = "net.typeblog.shelter.action.UNFREEZE_AND_LAUNCH";
    public static final String PUBLIC_UNFREEZE_AND_LAUNCH = "net.typeblog.shelter.action.PUBLIC_UNFREEZE_AND_LAUNCH";
    // If we use the same intent for parent -> profile and profile -> parent, the user will
    // be prompted with the action chooser with only one choice in it when the intent is
    // forwarded by Utility.transferIntentToProfile()
    // This is a bad experience, so we use two to avoid this.
    public static final String START_FILE_SHUTTLE = "net.typeblog.shelter.action.START_FILE_SHUTTLE";
    public static final String START_FILE_SHUTTLE_2 = "net.typeblog.shelter.action.START_FILE_SHUTTLE_2";
    public static final String SYNCHRONIZE_PREFERENCE = "net.typeblog.shelter.action.SYNCHRONIZE_PREFERENCE";
    public static final String PACKAGEINSTALLER_CALLBACK = "net.typeblog.shelter.action.PACKAGEINSTALLER_CALLBACK";

    public static final String EXTRA_SHORTCUT_TOKEN = "shortcut_token";
    private static final String EXTRA_INSTALL_CALLBACK_TOKEN = "install_callback_token";
    private static final String EXTRA_SAME_PROCESS_TOKEN = "same_process_token";

    // Only these actions are allowed without a valid signature
    private static final List<String> ACTIONS_ALLOWED_WITHOUT_SIGNATURE = Arrays.asList(
            FINALIZE_PROVISION);

    // Only these actions are allowed to be called from the same process (pre-registered)
    // without a valid signature
    private static final List<String> ACTIONS_ALLOWED_WITHOUT_SIGNATURE_SAME_PROCESS = Arrays.asList(
            INSTALL_PACKAGE,
            UNINSTALL_PACKAGE,
            UNFREEZE_AND_LAUNCH);

    private static final int REQUEST_INSTALL_PACKAGE = 1;
    private static final int REQUEST_PERMISSION_EXTERNAL_STORAGE= 2;
    private static final int REQUEST_PERMISSION_POST_NOTIFICATIONS = 3;

    private static boolean sHasRequestedPermission = false;

    // Random single-use tokens bound to the exact action, registered by the same
    // process right before sending an unsigned intent to DummyActivity.
    private static final long SAME_PROCESS_TIMEOUT_MS = 10_000;
    private static final int MAX_SAME_PROCESS_TOKENS = 32;
    private static final Map<String, SameProcessRequest> sSameProcessRequests = new LinkedHashMap<>();

    private static final class SameProcessRequest {
        final String action;
        final long expiresAt;

        SameProcessRequest(String action, long expiresAt) {
            this.action = action;
            this.expiresAt = expiresAt;
        }
    }

    // Register that an intent will be sent to this Activity without signature
    // from the same process. Each registration is allowed for at most 10 seconds.
    public static synchronized void registerSameProcessRequest(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (action == null || !ACTIONS_ALLOWED_WITHOUT_SIGNATURE_SAME_PROCESS.contains(action)) {
            return;
        }
        long now = System.currentTimeMillis();
        pruneSameProcessRequests(now);
        if (sSameProcessRequests.size() >= MAX_SAME_PROCESS_TOKENS) {
            // Drop the oldest entry to keep memory bounded
            String oldestKey = sSameProcessRequests.keySet().iterator().next();
            sSameProcessRequests.remove(oldestKey);
        }
        String token = AuthenticationUtility.generateToken();
        intent.putExtra(EXTRA_SAME_PROCESS_TOKEN, token);
        sSameProcessRequests.put(token, new SameProcessRequest(action, now + SAME_PROCESS_TIMEOUT_MS));
    }

    private static void pruneSameProcessRequests(long now) {
        sSameProcessRequests.entrySet().removeIf(e -> e.getValue().expiresAt < now);
    }

    private static synchronized boolean checkSameProcessRequest(Intent intent) {
        if (intent == null) return false;
        String token = getStringExtraSafely(intent, EXTRA_SAME_PROCESS_TOKEN);
        if (token == null) return false;
        SameProcessRequest request = sSameProcessRequests.remove(token); // single-use
        if (request == null) return false;
        long now = System.currentTimeMillis();
        pruneSameProcessRequests(now);
        if (now > request.expiresAt) return false;
        return request.action.equals(intent.getAction());
    }

    @Nullable
    private static String getStringExtraSafely(Intent intent, String name) {
        if (intent == null) return null;
        try {
            Bundle extras = intent.getExtras();
            if (extras == null) return null;
            Object value = extras.get(name);
            return value instanceof String ? (String) value : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private boolean mIsProfileOwner = false;
    private DevicePolicyManager mPolicyManager = null;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        mPolicyManager = getSystemService(DevicePolicyManager.class);
        mIsProfileOwner = mPolicyManager.isProfileOwnerApp(getPackageName());
        if (mIsProfileOwner) {
            // If we are the profile owner, we enforce all our policies
            // so that we can make sure those are updated with our app
            Utility.enforceWorkProfilePolicies(this);
            Utility.enforceUserRestrictions(this);
            SettingsManager.getInstance().applyAll();

            synchronized (DummyActivity.class) {
                // Do not show permission dialog during finalization -- it will conflict with the provisioning UI
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !sHasRequestedPermission
                        && !FINALIZE_PROVISION.equals(getIntent().getAction())
                        && !PACKAGEINSTALLER_CALLBACK.equals(getIntent().getAction())) {
                    // Avoid requesting permission multiple times in one session
                    // This also prevents multiple instances of DummyActivity from being blocked on each other
                    sHasRequestedPermission = true;
                    // We pretty much only send notifications to keep the process inside work profile alive
                    // as such, only request the notification permission from inside the profile
                    // This will ideally be shown and done when the user sees the app list UI for the first time
                    if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                            != PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQUEST_PERMISSION_POST_NOTIFICATIONS);
                        // Continue once the request has been completed (see onRequestPermissionResult)
                        return;
                    }
                }
            }
        }

        init();
    }

    private void init() {
        Intent intent = getIntent();
        if (intent == null) {
            finish();
            return;
        }
        String action = intent.getAction();

        // Installer callbacks are delivered by the system PackageInstaller and are
        // authenticated with the one-time token stored before committing.
        if (PACKAGEINSTALLER_CALLBACK.equals(action)) {
            handlePackageInstallerCallback(intent, false);
            return;
        }

        // First check if we have a registered request from the same process
        // if it passes, we don't have to check if it has proper signature any more
        boolean authenticated = checkSameProcessRequest(intent);
        if (!authenticated && !PUBLIC_UNFREEZE_AND_LAUNCH.equals(action)) {
            // Signed intents must carry a fresh timestamp, nonce and valid HMAC
            authenticated = AuthenticationUtility.checkIntent(intent)
                    || ACTIONS_ALLOWED_WITHOUT_SIGNATURE.contains(action);
        }
        if (!authenticated && !PUBLIC_UNFREEZE_AND_LAUNCH.equals(action)) {
            // Unauthenticated! Just exit IMMEDIATELY
            finish();
            return;
        }

        if (START_SERVICE.equals(action)) {
            actionStartService();
        } else if (TRY_START_SERVICE.equals(action)) {
            // Dummy activity with dummy intent won't ever fail :)
            // This is used for testing if work mode is disabled from MainActivity
            setResult(RESULT_OK);
            finish();
        } else if (INSTALL_PACKAGE.equals(action)) {
            actionInstallPackage();
        } else if (UNINSTALL_PACKAGE.equals(action)) {
            actionUninstallPackage();
        } else if (FINALIZE_PROVISION.equals(action)) {
            actionFinalizeProvision();
        } else if (UNFREEZE_AND_LAUNCH.equals(action) || PUBLIC_UNFREEZE_AND_LAUNCH.equals(action)) {
            // For PUBLIC_UNFREEZE_AND_LAUNCH the shortcut token is verified inside
            actionUnfreezeAndLaunch();
        } else if (START_FILE_SHUTTLE.equals(action) || START_FILE_SHUTTLE_2.equals(action)) {
            actionStartFileShuttle();
        } else if (SYNCHRONIZE_PREFERENCE.equals(action)) {
            actionSynchronizePreference();
        } else {
            finish();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);

        if (intent != null && PACKAGEINSTALLER_CALLBACK.equals(intent.getAction())) {
            handlePackageInstallerCallback(intent, true);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        if (requestCode == REQUEST_INSTALL_PACKAGE) {
            appInstallFinished(resultCode);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        if (requestCode == REQUEST_PERMISSION_EXTERNAL_STORAGE) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                doStartFileShuttle();
            } else {
                finishFileShuttle(null);
            }
        } else if (requestCode == REQUEST_PERMISSION_POST_NOTIFICATIONS) {
            // Regardless of the result, continue initialization
            // This is fine because most functionalities will work anyway; it will just be a bit buggy
            // and unreliable.
            init();
        } else {
            super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        }
    }

    private void actionFinalizeProvision() {
        if (mIsProfileOwner) {
            // Only notify the main profile on pre-Oreo
            // After Oreo, since we use the activity-based finalization flow,
            // the setup wizard will wait until we finish finalization before returning
            // (Note: the actual finalization is done by common code in onCreate)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                // This is the action used by DeviceAdminReceiver to finalize the setup
                // The work has been finished in onCreate(), now we just have to
                // inform the main profile about this
                Intent intent = new Intent(FINALIZE_PROVISION);
                // We don't need signature for this intent
                Utility.transferIntentToProfileUnsigned(this, intent);
                startActivity(intent);
            }
            finish();
        } else {
            // Set the flag telling MainActivity that we have now finished provisioning
            LocalStorageManager.getInstance()
                    .setBoolean(LocalStorageManager.PREF_HAS_SETUP, true);
            LocalStorageManager.getInstance()
                    .setBoolean(LocalStorageManager.PREF_IS_SETTING_UP, false);
            Intent intent = new Intent(SetupWizardActivity.ACTION_PROFILE_PROVISIONED);
            intent.setComponent(new ComponentName(this, SetupWizardActivity.class));
            startActivity(intent);
            Toast.makeText(this, getString(R.string.provision_finished), Toast.LENGTH_LONG).show();
            finish();
        }
    }

    private void actionStartService() {
        // This needs to be foreground because this activity won't be able to hold
        // the ServiceConnection to it.
        ((ShelterApplication) getApplication()).bindShelterService(new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder service) {
                Intent data = new Intent();
                Bundle bundle = new Bundle();
                bundle.putBinder("service", service);
                data.putExtra("extra", bundle);
                setResult(RESULT_OK, data);
                finish();
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                // dummy
            }
        }, true);
    }

    private void actionInstallPackage() {
        Uri uri = null;
        if (getIntent().hasExtra("package")) {
            uri = Uri.fromParts("package", getIntent().getStringExtra("package"), null);
        }
        StrictMode.VmPolicy policy = StrictMode.getVmPolicy();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O || getIntent().hasExtra("direct_install_apk")) {
            if (getIntent().hasExtra("apk")) {
                // I really have no idea about why the "package:" uri do not work
                // after Android O, anyway we fall back to using the apk path...
                // Since I have plan to support pre-O in later versions, I keep this
                // branch in case that we reduce minSDK in the future.
                uri = Uri.fromFile(new File(getIntent().getStringExtra("apk")));
            } else if (getIntent().hasExtra("direct_install_apk")) {
                // Directly install an APK inside the profile
                // The APK will be an Uri from our own FileProviderProxy
                // which points to an opened Fd in another profile.
                // We must close the Fd when we finish.
                uri = getIntent().getParcelableExtra("direct_install_apk");
            }

            // A permissive VmPolicy must be set to work around
            // the limitation on cross-application Uri
            StrictMode.setVmPolicy(new StrictMode.VmPolicy.Builder().build());
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // For Q, since we use the more "manual" method of installation,
            // we have to also pass the split APKs ("Configuration APKs" as Google calls it)
            // Although these are available since API 26, we don't need to
            // take care of them for versions before Q since we don't actually
            // install the APKs before Q.
            actionInstallPackageQ(uri, getIntent().getStringArrayExtra("split_apks"));
        } else {
            Intent intent = new Intent(Intent.ACTION_INSTALL_PACKAGE, uri);
            intent.putExtra(Intent.EXTRA_INSTALLER_PACKAGE_NAME, getPackageName());
            intent.putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true);
            intent.putExtra(Intent.EXTRA_RETURN_RESULT, true);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(intent, REQUEST_INSTALL_PACKAGE);
        }

        // Restore the VmPolicy anyway
        StrictMode.setVmPolicy(policy);
    }

    // On Android Q, ACTION_INSTALL_PACKAGE has been deprecated.
    // We have to switch to using PackageInstaller for the job, which isn't quite
    // as elegant because now we really need to read the entire apk and write to it
    // Keep this case only for Q for now.
    private void actionInstallPackageQ(Uri uri, String[] split_apks) {
        if (uri == null) {
            appInstallFinished(Activity.RESULT_CANCELED);
            return;
        }
        PackageInstaller pi = getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        PackageInstaller.Session session = null;
        InstallationProgressListener listener = null;
        int createdSessionId = -1;
        try {
            createdSessionId = pi.createSession(params);
            // Show the progress dialog first
            listener = new InstallationProgressListener(this, pi, createdSessionId);
            pi.registerSessionCallback(listener);
            session = pi.openSession(createdSessionId);
        } catch (IOException | RuntimeException e) {
            if (listener != null) listener.dismiss();
            if (createdSessionId != -1) {
                try {
                    pi.abandonSession(createdSessionId);
                } catch (RuntimeException ignored) {
                }
            }
            appInstallFinished(Activity.RESULT_CANCELED);
            return;
        }

        final PackageInstaller.Session openedSession = session;
        final InstallationProgressListener progressListener = listener;
        doInstallPackageQ(uri, split_apks, openedSession, progressListener, () -> {
            // We have finished piping the streams, show the progress as 10%
            openedSession.setStagingProgress(0.1f);

            // Commit the session
            PendingIntent pendingIntent = createInstallerCallbackPendingIntent();
            openedSession.commit(pendingIntent.getIntentSender());
        });
    }

    // The background part of the installation process on Q (reading APKs etc)
    // that must be executed on another thread
    // Put them in background to avoid stalling the UI thread
    private void doInstallPackageQ(Uri baseUri, String[] split_apks, PackageInstaller.Session session,
                                   InstallationProgressListener progressListener, Runnable callback) {
        final ArrayList<Uri> uris = new ArrayList<>();
        uris.add(baseUri);
        if (split_apks != null && split_apks.length > 0) {
            for (String apk : split_apks) {
                uris.add(Uri.fromFile(new File(apk)));
            }
        }

        new Thread(() -> {
            boolean failed = false;
            for (Uri uri : uris) {
                InputStream is = null;
                OutputStream os = null;
                try {
                    is = getContentResolver().openInputStream(uri);
                    if (is == null) {
                        failed = true;
                        break;
                    }
                    os = session.openWrite(UUID.randomUUID().toString(), 0, is.available());
                    Utility.pipe(is, os);
                    session.fsync(os);
                } catch (IOException | RuntimeException e) {
                    failed = true;
                    break;
                } finally {
                    if (os != null) {
                        try {
                            os.close();
                        } catch (IOException ignored) {
                        }
                    }
                    if (is != null) {
                        try {
                            is.close();
                        } catch (IOException ignored) {
                        }
                    }
                }
            }

            if (failed) {
                try {
                    session.abandon();
                } catch (RuntimeException ignored) {
                }
                runOnUiThread(() -> {
                    if (progressListener != null) progressListener.dismiss();
                    appInstallFinished(Activity.RESULT_CANCELED);
                });
                return;
            }
            runOnUiThread(callback);
        }).start();
    }

    private void actionUninstallPackage() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            actionUninstallPackageQ();
            return;
        }

        Uri uri = Uri.fromParts("package", getIntent().getStringExtra("package"), null);
        Intent intent = new Intent(Intent.ACTION_UNINSTALL_PACKAGE, uri);
        intent.putExtra(Intent.EXTRA_RETURN_RESULT, true);
        // Currently, Install & Uninstall share the same logic
        // after starting the system PackageInstaller
        // because the only thing to do is to call the callback
        // with the result code.
        // If ANY separate logic is added for any of them,
        // the request code should be separated.
        startActivityForResult(intent, REQUEST_INSTALL_PACKAGE);
    }

    private void actionUninstallPackageQ() {
        PackageInstaller pi = getPackageManager().getPackageInstaller();
        PendingIntent pendingIntent = createInstallerCallbackPendingIntent();
        pi.uninstall(getIntent().getStringExtra("package"), pendingIntent.getIntentSender());
    }

    private PendingIntent createInstallerCallbackPendingIntent() {
        // A fresh random token authenticates the callback(s) delivered by the
        // system PackageInstaller back to DummyActivity.
        String token = AuthenticationUtility.generateToken();
        LocalStorageManager.getInstance().setString(
                LocalStorageManager.PREF_INSTALL_CALLBACK_TOKEN, token);
        Intent intent = new Intent(this, DummyActivity.class);
        intent.setAction(PACKAGEINSTALLER_CALLBACK);
        intent.putExtra(EXTRA_INSTALL_CALLBACK_TOKEN, token);
        return PendingIntent.getActivity(this, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
    }

    private void clearInstallCallbackToken() {
        LocalStorageManager.getInstance().remove(LocalStorageManager.PREF_INSTALL_CALLBACK_TOKEN);
    }

    private void handlePackageInstallerCallback(Intent callbackIntent, boolean fromNewIntent) {
        String expected = LocalStorageManager.getInstance().getString(
                LocalStorageManager.PREF_INSTALL_CALLBACK_TOKEN);
        String provided = getStringExtraSafely(callbackIntent, EXTRA_INSTALL_CALLBACK_TOKEN);
        if (expected == null || !AuthenticationUtility.constantTimeEquals(expected, provided)) {
            // A fake callback must never disturb a genuine pending install.
            if (!fromNewIntent) finish();
            return;
        }

        Bundle extras;
        try {
            extras = callbackIntent.getExtras();
        } catch (RuntimeException e) {
            extras = null;
        }
        Object statusObj = extras == null ? null : extras.get(PackageInstaller.EXTRA_STATUS);
        if (!(statusObj instanceof Integer)) {
            clearInstallCallbackToken();
            appInstallFinished(Activity.RESULT_CANCELED);
            return;
        }
        int status = (Integer) statusObj;
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Object pendingIntentObj = extras.get(Intent.EXTRA_INTENT);
            if (!(pendingIntentObj instanceof Intent)) {
                clearInstallCallbackToken();
                appInstallFinished(Activity.RESULT_CANCELED);
                return;
            }
            try {
                startActivity((Intent) pendingIntentObj);
            } catch (ActivityNotFoundException | SecurityException e) {
                clearInstallCallbackToken();
                appInstallFinished(Activity.RESULT_CANCELED);
            }
            // Keep the token: the installer sends another callback with the final result.
            return;
        }

        clearInstallCallbackToken();
        if (status == PackageInstaller.STATUS_SUCCESS) {
            appInstallFinished(Activity.RESULT_OK);
        } else {
            appInstallFinished(Activity.RESULT_CANCELED);
        }
    }

    private void appInstallFinished(int resultCode) {
        clearInstallCallbackToken();
        // Clear the fd anyway since we have finished installation.
        // Because we might have been installing an APK opened from
        // the other profile. We don't know, but just clean it.
        FileProviderProxy.clearForwardProxy();

        Intent originalIntent = getIntent();
        if (originalIntent != null && originalIntent.hasExtra("callback")) {
            // Send the result code back to the caller
            Bundle callbackExtra = originalIntent.getBundleExtra("callback");
            if (callbackExtra != null) {
                IBinder binder = callbackExtra.getBinder("callback");
                if (binder != null) {
                    IAppInstallCallback callback = IAppInstallCallback.Stub.asInterface(binder);
                    try {
                        callback.callback(resultCode);
                    } catch (RemoteException | RuntimeException e) {
                        // The caller went away; never crash the installer callback
                    }
                }
            }
        }

        finish();
    }

    private void actionUnfreezeAndLaunch() {
        // Unfreeze and launch an app
        // (actually this also works if the app is not frozen at all)
        // For now we only support apps in Work profile,
        // so we just check if we are profile owner here
        Intent source = getIntent();
        String sourceAction = source.getAction();
        String packageName;
        String linkedPackagesCsv = null;

        if (PUBLIC_UNFREEZE_AND_LAUNCH.equals(sourceAction)) {
            // Shortcut intents live in the personal profile and may be launched
            // at any time later. They carry a random per-shortcut token; the
            // actual package list comes from our private storage, not the intent.
            if (mIsProfileOwner) {
                finish();
                return;
            }
            String token = getStringExtraSafely(source, EXTRA_SHORTCUT_TOKEN);
            String[] stored = loadShortcutData(token);
            if (stored == null) {
                finish();
                return;
            }
            packageName = stored[0];
            linkedPackagesCsv = stored[1].isEmpty() ? null : stored[1];
        } else {
            packageName = source.getStringExtra("packageName");
            if (!mIsProfileOwner) {
                // Only the personal profile path uses the CSV representation
                linkedPackagesCsv = source.getStringExtra("linkedPackages");
            }
        }

        if (!mIsProfileOwner) {
            // Forward it to work profile
            if (!isSafePackageName(packageName)) {
                finish();
                return;
            }
            Intent intent = new Intent(UNFREEZE_AND_LAUNCH);
            try {
                Utility.transferIntentToProfile(this, intent);
                intent.putExtra("packageName", packageName);
                // Auto-pause covers every app opened from TwoSpace when the setting is on
                boolean shouldFreeze = SettingsManager.getInstance().getAutoFreezeServiceEnabled();
                intent.putExtra("shouldFreeze", shouldFreeze);
                if (linkedPackagesCsv != null) {
                    // Multiple apps should be unfrozen here
                    String[] packages = linkedPackagesCsv.split(",");
                    boolean[] packagesShouldFreeze = new boolean[packages.length];
                    for (int i = 0; i < packages.length; i++) {
                        // Apps in linkedPackages may also need to be auto-frozen
                        packagesShouldFreeze[i] = shouldFreeze;
                    }
                    intent.putExtra("linkedPackages", packages);
                    intent.putExtra("linkedPackagesShouldFreeze", packagesShouldFreeze);
                }
                startActivity(intent);
            } catch (RuntimeException e) {
                // Work profile removed/unavailable or launcher refused: fail softly
                Toast.makeText(this, getString(R.string.launch_app_fail, packageName),
                        Toast.LENGTH_SHORT).show();
            }
            finish();
            return;
        }

        // If we have multiple linked apps to unfreeze before launching the main one
        String[] packages = source.getStringArrayExtra("linkedPackages");
        boolean[] packagesShouldFreeze = source.getBooleanArrayExtra("linkedPackagesShouldFreeze");
        if (packages != null) {
            for (int i = 0; i < packages.length; i++) {
                if (!isSafePackageName(packages[i])) continue;
                // Unfreeze everything
                try {
                    mPolicyManager.setApplicationHidden(
                            new ComponentName(this, ShelterDeviceAdminReceiver.class),
                            packages[i], false);
                } catch (RuntimeException ignored) {
                    // Keep launching the main app even if a linked app fails
                }
                // Register freeze service
                if (packagesShouldFreeze != null && i < packagesShouldFreeze.length
                        && packagesShouldFreeze[i]) {
                    registerAppToFreeze(packages[i]);
                }
            }
        }

        // Here is the main package to launch
        if (!isSafePackageName(packageName)) {
            finish();
            return;
        }

        // Unfreeze the app first
        try {
            mPolicyManager.setApplicationHidden(
                    new ComponentName(this, ShelterDeviceAdminReceiver.class),
                    packageName, false);
        } catch (RuntimeException ignored) {
            // Try to launch anyway; the launcher will show an error if it fails
        }

        // Query the start intent
        Intent launchIntent = null;
        try {
            launchIntent = getPackageManager().getLaunchIntentForPackage(packageName);
        } catch (RuntimeException ignored) {
        }

        if (launchIntent != null) {
            if (source.getBooleanExtra("shouldFreeze", false)) {
                registerAppToFreeze(packageName);
            }
            try {
                startActivity(launchIntent);
            } catch (RuntimeException e) {
                Toast.makeText(this, getString(R.string.launch_app_fail, appLabelFor(packageName)),
                        Toast.LENGTH_SHORT).show();
            }
        } else {
            // Acknowledge the user that the application cannot be launched
            Toast.makeText(this, getString(R.string.launch_app_fail, appLabelFor(packageName)),
                    Toast.LENGTH_SHORT).show();
        }

        finish();
    }

    /** Best-effort app label for error messages; falls back to the package name. */
    private String appLabelFor(String packageName) {
        try {
            CharSequence appLabel = getPackageManager().getApplicationLabel(
                    getPackageManager().getApplicationInfo(packageName, 0));
            if (appLabel != null && appLabel.length() > 0) {
                return appLabel.toString();
            }
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
            // Fall back to the package name
        }
        return packageName;
    }

    private static boolean isSafePackageName(String packageName) {
        if (packageName == null || packageName.isEmpty() || packageName.length() > 255) return false;
        boolean lastWasDot = true;
        for (int i = 0; i < packageName.length(); i++) {
            char c = packageName.charAt(i);
            if (c == '.') {
                if (lastWasDot) return false;
                lastWasDot = true;
            } else if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '_') {
                lastWasDot = false;
            } else {
                return false;
            }
        }
        return !lastWasDot;
    }

    @Nullable
    private String[] loadShortcutData(@Nullable String token) {
        if (!AuthenticationCrypto.isValidHex(token, AuthenticationCrypto.TOKEN_BYTES)) {
            return null;
        }
        String stored = LocalStorageManager.getInstance().getString(
                LocalStorageManager.PREF_SHORTCUT_TOKEN_PREFIX + token);
        if (stored == null) return null;
        int separator = stored.indexOf('\n');
        if (separator <= 0) return null;
        String pkg = stored.substring(0, separator);
        String linked = stored.substring(separator + 1);
        if (!isSafePackageName(pkg)) return null;
        if (!linked.isEmpty()) {
            for (String linkedPkg : linked.split(",")) {
                if (!isSafePackageName(linkedPkg)) return null;
            }
        }
        return new String[]{pkg, linked};
    }

    private void registerAppToFreeze(String packageName) {
        try {
            FreezeService.registerAppToFreeze(packageName);
            startService(new Intent(this, FreezeService.class));
        } catch (RuntimeException ignored) {
            // Auto-pause setup must not stop the app from opening
        }
    }

    private void actionStartFileShuttle() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            // This requires the permission WRITE_EXTERNAL_STORAGE
            if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) {
                doStartFileShuttle();
            } else {
                requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQUEST_PERMISSION_EXTERNAL_STORAGE);
            }
        } else {
            // The all file access permission should have been granted when enabling File Shuttle
            // since Android R.
            if (Utility.checkAllFileAccessPermission() && Utility.checkSystemAlertPermission(this)) {
                doStartFileShuttle();
            } else {
                finishFileShuttle(null);
            }
        }
    }

    @Nullable
    private IFileShuttleServiceCallback getFileShuttleCallback() {
        Intent intent = getIntent();
        if (intent == null) return null;
        Bundle extra = intent.getBundleExtra("extra");
        if (extra == null) return null;
        IBinder binder = extra.getBinder("callback");
        return IFileShuttleServiceCallback.Stub.asInterface(binder);
    }

    // Always answer the waiting provider, including failures; otherwise its
    // binder thread stays blocked until the bind timeout expires.
    private void finishFileShuttle(@Nullable IFileShuttleService shuttle) {
        IFileShuttleServiceCallback callback = getFileShuttleCallback();
        if (callback != null) {
            try {
                callback.callback(shuttle);
            } catch (RemoteException | RuntimeException ignored) {
                // The caller went away; never crash the helper activity
            }
        }
        finish();
    }

    private void doStartFileShuttle() {
        try {
            ((ShelterApplication) getApplication()).bindFileShuttleService(new ServiceConnection() {
                @Override
                public void onServiceConnected(ComponentName name, IBinder service) {
                    finishFileShuttle(IFileShuttleService.Stub.asInterface(service));
                }

                @Override
                public void onServiceDisconnected(ComponentName name) {
                    // Do Nothing
                }
            });
        } catch (RuntimeException e) {
            finishFileShuttle(null);
        }
    }

    private void actionSynchronizePreference() {
        String name = getIntent().getStringExtra("name");
        if (getIntent().hasExtra("boolean")) {
            LocalStorageManager.getInstance()
                    .setBoolean(name, getIntent().getBooleanExtra("boolean", false));
        } else if (getIntent().hasExtra("int")) {
            LocalStorageManager.getInstance()
                    .setInt(name, getIntent().getIntExtra("int", Integer.MIN_VALUE));
        }
        if (LocalStorageManager.PREF_AUTO_FREEZE_SERVICE.equals(name)
                && getIntent().hasExtra("boolean")
                && !getIntent().getBooleanExtra("boolean", true)) {
            // Turning auto-pause off must also drop pending apps and remove
            // the foreground notification from the work profile.
            FreezeService.clearPendingApps();
            stopService(new Intent(this, FreezeService.class));
        }
        // TODO: Cases for other types
        SettingsManager.getInstance().applyAll();
        if (mIsProfileOwner) {
            // Refresh profile policies because
            // settings may have been changed
            Utility.enforceWorkProfilePolicies(this);
        }
        finish();
    }
}
