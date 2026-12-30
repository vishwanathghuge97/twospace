package net.typeblog.shelter.ui;

import android.app.admin.DevicePolicyManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.activity.result.ActivityResult;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SearchView;
import androidx.appcompat.widget.Toolbar;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;
import androidx.localbroadcastmanager.content.LocalBroadcastManager;
import androidx.viewpager2.adapter.FragmentStateAdapter;
import androidx.viewpager2.widget.ViewPager2;

import com.google.android.material.bottomnavigation.BottomNavigationView;

import net.typeblog.shelter.R;
import net.typeblog.shelter.ShelterApplication;
import net.typeblog.shelter.services.IAppInstallCallback;
import net.typeblog.shelter.services.IShelterService;
import net.typeblog.shelter.services.IStartActivityProxy;
import net.typeblog.shelter.services.KillerService;
import net.typeblog.shelter.update.UpdateReminder;
import net.typeblog.shelter.util.LocalStorageManager;
import net.typeblog.shelter.util.SettingsManager;
import net.typeblog.shelter.util.UriForwardProxy;
import net.typeblog.shelter.util.Utility;

public class MainActivity extends AppCompatActivity {
    public static final String BROADCAST_SEARCH_FILTER_CHANGED = "net.typeblog.shelter.broadcast.SEARCH_FILTER_CHANGED";
    public static final String BROADCAST_CLEAR_SEARCH = "net.typeblog.shelter.broadcast.CLEAR_SEARCH";

    private final ActivityResultLauncher<Void> mStartSetup =
            registerForActivityResult(new SetupWizardActivity.SetupWizardContract(), this::setupWizardCb);
    private final ActivityResultLauncher<Void> mResumeSetup =
            registerForActivityResult(new SetupWizardActivity.ResumeSetupContract(), this::setupWizardCb);
    private final ActivityResultLauncher<Void> mSelectApk =
            registerForActivityResult(
                    new Utility.ActivityResultContractInputWrapper<>(
                            new ActivityResultContracts.OpenDocument(),
                            new String[]{"application/vnd.android.package-archive"}),
                    this::onApkSelected);
    // Logic of the following intents are quite complicated; use the generic contract for more control
    private final ActivityResultLauncher<Intent> mTryStartWorkService =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), this::tryStartWorkServiceCb);
    private final ActivityResultLauncher<Intent> mBindWorkService =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), this::bindWorkServiceCb);

    private LocalStorageManager mStorage = null;

    // Flag to avoid double-killing our services while restarting
    private boolean mRestarting = false;

    // Two services running in main / work profile
    private IShelterService mServiceMain = null;
    private IShelterService mServiceWork = null;


    private ViewPager2 mPager;
    private int mCountPersonal = -1, mCountWork = -1;
    private int mWorkPausableCount = 0;
    private String mCurrentSearchQuery = null;
    private AlertDialog mPostUpdateDialog = null;
    private boolean mPostUpdatePromptShown = false;

    private final BroadcastReceiver mClearSearchReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            Toolbar toolbar = findViewById(R.id.main_toolbar);
            if (toolbar == null) return;
            MenuItem item = toolbar.getMenu().findItem(R.id.main_menu_search);
            if (item == null) return;
            item.collapseActionView();
            View actionView = item.getActionView();
            if (actionView instanceof SearchView) {
                // setQuery triggers onQueryTextChange(""), which broadcasts an empty
                // search filter to the fragments, and never broadcasts CLEAR_SEARCH.
                ((SearchView) actionView).setQuery("", false);
            }
        }
    };

    @Override
    protected void onStart() {
        super.onStart();
        LocalBroadcastManager.getInstance(this)
                .registerReceiver(mClearSearchReceiver, new IntentFilter(BROADCAST_CLEAR_SEARCH));
    }

    @Override
    protected void onStop() {
        super.onStop();
        LocalBroadcastManager.getInstance(this).unregisterReceiver(mClearSearchReceiver);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        EdgeToEdge.enable(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        setSupportActionBar(findViewById(R.id.main_toolbar));
        mStorage = LocalStorageManager.getInstance();

        if (getSystemService(DevicePolicyManager.class).isProfileOwnerApp(getPackageName())) {
            // We are now in our own profile
            // We should never start the main activity here.
            android.util.Log.d("MainActivity", "started in user profile. stopping.");
            finish();
        } else {
            init();
        }

    }

    private void init() {
        if (mStorage.getBoolean(LocalStorageManager.PREF_IS_SETTING_UP) && !Utility.isWorkProfileAvailable(this)) {
            // System has already finished provisioning, but Shelter still
            // needs to be brought up inside the work profile
            mResumeSetup.launch(null);
        } else if (!mStorage.getBoolean(LocalStorageManager.PREF_HAS_SETUP)) {
            mStartSetup.launch(null);
        } else {
            // Initialize the settings
            SettingsManager.getInstance().applyAll();
            // Initialize the app (start by binding the services)
            bindServices();
        }
    }

    private void setupWizardCb(Boolean result) {
        if (result)
            init();
        else
            finish();
    }

    private void bindServices() {
        // Bind to the service provided by this app in main user
        // The service in main profile doesn't need to be foreground
        // because this activity will hold a ServiceConnection to the service
        ((ShelterApplication) getApplication()).bindShelterService(new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder service) {
                mServiceMain = IShelterService.Stub.asInterface(service);
                tryStartWorkService();
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                // dummy
            }
        }, false);
    }

    private void tryStartWorkService() {
        // Send a dummy intent to the work profile first
        // to determine if work mode is enabled and we CAN start something in that profile.
        // If work mode is disabled when starting this app, we will receive RESULT_CANCELED
        // in the activity result, and we can then prompt the user to enable it
        Intent intent = new Intent(DummyActivity.TRY_START_SERVICE);
        intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
        try {
            Utility.transferIntentToProfile(this, intent);
        } catch (IllegalStateException e) {
            // This exception implies a missing work profile, NOT a disabled work profile
            // which means that the work profile does not even exist
            // in the first place.
            mStorage.setBoolean(LocalStorageManager.PREF_HAS_SETUP, false);
            Toast.makeText(this, getString(R.string.work_profile_not_found), Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        mTryStartWorkService.launch(intent);
    }

    private void tryStartWorkServiceCb(ActivityResult result) {
        if (result.getResultCode() == RESULT_OK) {
            // RESULT_OK is from DummyActivity. The work profile is enabled!
            bindWorkService();
        } else {
            // In this case, the user has been presented with a prompt
            // to enable work mode, but we have no means to distinguish
            // "ok" and "cancel", so the only way is to tell the user
            // to start again.
            Toast.makeText(this,
                    getString(R.string.work_mode_disabled), Toast.LENGTH_LONG).show();
            finish();
        }
    }

    private void bindWorkService() {
        // Bind to the ShelterService in work profile
        Intent intent = new Intent(DummyActivity.START_SERVICE);
        intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
        try {
            Utility.transferIntentToProfile(this, intent);
        } catch (RuntimeException e) {
            mStorage.setBoolean(LocalStorageManager.PREF_HAS_SETUP, false);
            Toast.makeText(this, getString(R.string.work_profile_not_found), Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        mBindWorkService.launch(intent);
    }

    private void bindWorkServiceCb(ActivityResult result) {
        if (result.getResultCode() == RESULT_OK && result.getData() != null) {
            Bundle extra = result.getData().getBundleExtra("extra");
            IBinder binder = extra != null ? extra.getBinder("service") : null;
            if (binder == null) {
                Toast.makeText(this, getString(R.string.work_mode_disabled), Toast.LENGTH_LONG).show();
                finish();
                return;
            }
            mServiceWork = IShelterService.Stub.asInterface(binder);
            registerStartActivityProxies();
            startKiller();
            buildView();
            maybeShowPostUpdatePrompt();
        } else {
            Toast.makeText(this, getString(R.string.work_mode_disabled), Toast.LENGTH_LONG).show();
            finish();
        }
    }

    private void startKiller() {
        // Start the sticky KillerService to kill the ShelterService
        // for us when we are removed from tasks
        // This is a dirty hack because no lifecycle events will be
        // called when task is removed from recents
        Intent intent = new Intent(this, KillerService.class);
        Bundle bundle = new Bundle();
        bundle.putBinder("main", mServiceMain.asBinder());
        bundle.putBinder("work", mServiceWork.asBinder());
        intent.putExtra("extra", bundle);
        startService(intent);
    }

    private void buildView() {
        // Finally we can build the view
        // Find all the views
        ViewPager2 pager = findViewById(R.id.main_pager);
        mPager = pager;
        BottomNavigationView nav = findViewById(R.id.main_bottom_navigation);

        // Initialize the ViewPager and the tab
        // All the remaining work will be done in the fragments
        pager.setAdapter(new FragmentStateAdapter(this) {
            @NonNull
            @Override
            public Fragment createFragment(int position) {
                if (position == 0) {
                    return AppListFragment.newInstance(false);
                } else if (position == 1) {
                    return AppListFragment.newInstance(true);
                } else {
                    throw new RuntimeException("How did this happen?");
                }
            }

            @Override
            public int getItemCount() {
                return 2;
            }
        });
        pager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) {
                int[] menuIds = new int[]{
                        R.id.bottom_navigation_main,
                        R.id.bottom_navigation_work
                };
                nav.setSelectedItemId(menuIds[position]);
                updateToolbar(position);
                invalidateOptionsMenu();
            }
        });
        nav.setOnItemSelectedListener((MenuItem item) -> {
            int itemId = item.getItemId();
            if (itemId == R.id.bottom_navigation_main) {
                pager.setCurrentItem(0);
            } else if (itemId == R.id.bottom_navigation_work) {
                pager.setCurrentItem(1);
            }
            return true;
        });
        ViewCompat.setOnApplyWindowInsetsListener(nav, (v, insets) -> {
            Insets navigationBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars());
            v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(), navigationBars.bottom);
            return insets;
        });
        updateToolbar(pager.getCurrentItem());
        invalidateOptionsMenu();
        // Restored fragments (e.g. after the process was killed and
        // recreated) resume before the profile services are bound; tell them
        // once the fresh services are available, both for already-restored
        // fragments and for fragments added during the first layout pass.
        notifyAppListFragments();
        pager.post(this::notifyAppListFragments);
    }

    private void notifyAppListFragments() {
        if (isDestroyed()) return;
        for (Fragment fragment : getSupportFragmentManager().getFragments()) {
            if (fragment instanceof AppListFragment) {
                ((AppListFragment) fragment).onHostServicesReady();
            }
        }
    }

    /**
     * After an in-app update installs, Android may still allow TwoSpace to
     * install APKs. Ask once to turn that permission back off; "Not now" only
     * snoozes the reminder (Settings -> About keeps a row while it is on).
     * UpdateReminder ignores a pending marker that is ahead of this build, so
     * a cancelled or still-confirming install shows nothing.
     */
    private void maybeShowPostUpdatePrompt() {
        if (mPostUpdatePromptShown || isFinishing() || isDestroyed()) return;
        if (!UpdateReminder.isPostUpdateReminderDue(this)) return;
        mPostUpdatePromptShown = true;
        mPostUpdateDialog = new AlertDialog.Builder(this)
                .setTitle(R.string.update_turn_off_title)
                .setMessage(R.string.update_turn_off_body)
                .setPositiveButton(R.string.update_open_settings, (dialog, which) -> {
                    // Snooze before leaving: if the user comes back without
                    // turning it off, remind again later instead of nagging on
                    // every resume.
                    UpdateReminder.snooze(this);
                    if (!UpdateReminder.openInstallPermissionSettings(this)) {
                        Toast.makeText(this, R.string.update_turn_off_settings_fallback,
                                Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton(R.string.update_not_now, (dialog, which) ->
                        UpdateReminder.snooze(this))
                .setOnCancelListener(dialog -> UpdateReminder.snooze(this))
                .show();
    }

    private void dismissPostUpdateDialog() {
        if (mPostUpdateDialog != null) {
            try {
                mPostUpdateDialog.dismiss();
            } catch (RuntimeException ignored) {
                // activity already gone
            }
            mPostUpdateDialog = null;
        }
    }

    String getCurrentSearchQuery() {
        return mCurrentSearchQuery;
    }

    private void updateToolbar(int position) {
        ActionBar ab = getSupportActionBar();
        if (ab == null) return;
        ab.setTitle(position == 0 ? R.string.fragment_profile_main : R.string.fragment_profile_work);
        int count = position == 0 ? mCountPersonal : mCountWork;
        if (count >= 0) {
            ab.setSubtitle(getResources().getQuantityString(R.plurals.main_apps_count, count, count));
        } else {
            ab.setSubtitle(null);
        }
    }

    void onAppCount(boolean isRemote, int count) {
        if (isRemote) {
            mCountWork = count;
        } else {
            mCountPersonal = count;
        }
        if (mPager != null && ((mPager.getCurrentItem() == 1) == isRemote)) {
            updateToolbar(mPager.getCurrentItem());
        }
    }

    void selectTab(boolean work) {
        if (mPager != null) {
            mPager.setCurrentItem(work ? 1 : 0, true);
        }
    }

    void onWorkPausableCount(int count) {
        if (mWorkPausableCount == count) return;
        mWorkPausableCount = count;
        invalidateOptionsMenu();
    }

    // Get the service for the given side (or null while still binding)
    IShelterService getService(boolean isRemote) {
        return isRemote ? mServiceWork : mServiceMain;
    }

    // Get the service on the other side
    // remote (work) -> main
    // main -> remote (work)
    IShelterService getOtherService(boolean isRemote) {
        return isRemote ? mServiceMain : mServiceWork;
    }

    boolean servicesAlive() {
        if (mServiceMain == null || mServiceWork == null) {
            return false;
        }
        try {
            mServiceMain.ping();
        } catch (Exception e) {
            return false;
        }

        try {
            mServiceWork.ping();
        } catch (Exception e) {
            return false;
        }

        return true;
    }

    private void registerStartActivityProxies() {
        try {
            mServiceMain.setStartActivityProxy(new IStartActivityProxy.Stub() {
                @Override
                public void startActivity(Intent intent) throws RemoteException {
                    MainActivity.this.startActivity(intent);
                }
            });

            mServiceWork.setStartActivityProxy(new IStartActivityProxy.Stub() {
                @Override
                public void startActivity(Intent intent) throws RemoteException {
                    // Using the full intent may cause the package manager to
                    // fail to find the DummyActivity inside profile.
                    // Instead we try to use an empty intent with only the action
                    // and then extract the correct component name
                    Intent dummyIntent = new Intent(intent.getAction());
                    Utility.transferIntentToProfileUnsigned(MainActivity.this, dummyIntent);
                    intent.setComponent(dummyIntent.getComponent());
                    MainActivity.this.startActivity(intent);
                }
            });
        } catch (RemoteException e) {
            // The work-profile service died while binding. Keep the UI usable;
            // calls that need it fail softly and show a toast.
            android.util.Log.w("MainActivity", "Could not register activity proxies", e);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (mServiceMain != null && mServiceWork != null && !servicesAlive()) {
            // First, ensure that the services are killed before we restart
            // Otherwise, the system will reuse the services and the new activity
            // will end up depending on those old services that we are going to kill
            // in onDestroy()
            doOnDestroy();

            // Tell the onDestroy() logic that we are restarting. Do not kill the
            // KillerService again because the new activity will be starting a new one
            mRestarting = true;

            // Restart the activity if the services are no longer alive
            // This might be caused by KillerService being destroyed and
            // bringing all the other services with it
            Intent intent = getIntent();
            finish();
            startActivity(intent);
        }
    }

    @Override
    protected void onDestroy() {
        dismissPostUpdateDialog();
        super.onDestroy();

        // DO NOT kill anything if we are restarting
        // by the time this method is called, the new
        // activity could have started those services
        // again. We will mess up the new activity
        // if we kill again.
        // Also only clean up when the activity is actually finishing.
        // Rotation/theme changes and system-initiated destruction while the
        // task is still in recents must not stop KillerService or kill the
        // work-profile process; recents swipes are handled by
        // KillerService.onTaskRemoved().
        if (!mRestarting && isFinishing())
            doOnDestroy();
    }

    private void doOnDestroy() {
        // If the activity is stopped first, then kill the KillerService
        // to avoid double-free
        stopService(new Intent(this, KillerService.class));

        Utility.killShelterServices(mServiceMain, mServiceWork);
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        MenuInflater inflater = getMenuInflater();
        inflater.inflate(R.menu.main_activity_menu, menu);

        // Initialize the search button
        final MenuItem searchItem = menu.findItem(R.id.main_menu_search);
        SearchView searchView = (SearchView) searchItem.getActionView();
        searchView.setQueryHint(getString(R.string.search));
        searchView.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
            @Override
            public boolean onQueryTextSubmit(String query) {
                return false;
            }

            @Override
            public boolean onQueryTextChange(String newText) {
                String normalized = newText == null ? "" : newText.toLowerCase().trim();
                mCurrentSearchQuery = normalized.isEmpty() ? null : normalized;
                Intent intent = new Intent(BROADCAST_SEARCH_FILTER_CHANGED);
                intent.putExtra("text", normalized);
                LocalBroadcastManager.getInstance(MainActivity.this)
                        .sendBroadcast(intent);
                return true;
            }
        });
        // The menu is recreated on some lifecycle events (e.g. tab switches);
        // keep the active search visible and consistent with the list filter.
        // Capture the query first: expanding the action view may clear the
        // SearchView (and call onQueryTextChange("")) before we restore it.
        final String query = mCurrentSearchQuery;
        if (query != null) {
            searchItem.expandActionView();
            searchView.setQuery(query, false);
        }
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        boolean workTab = mPager != null && mPager.getCurrentItem() == 1;
        MenuItem pauseAll = menu.findItem(R.id.menu_pause_all);
        MenuItem installInWork = menu.findItem(R.id.menu_install_in_work);
        MenuItem settings = menu.findItem(R.id.main_menu_settings);
        if (pauseAll != null) {
            pauseAll.setVisible(workTab && mWorkPausableCount > 0);
        }
        if (installInWork != null) {
            installInWork.setVisible(workTab);
        }
        if (settings != null) {
            settings.setVisible(mServiceWork != null);
        }
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int itemId = item.getItemId();
        if (itemId == R.id.main_menu_settings) {
            if (mServiceWork == null) {
                return true;
            }
            Intent settingsIntent = new Intent(this, SettingsActivity.class);
            Bundle extras = new Bundle();
            extras.putBinder("profile_service", mServiceWork.asBinder());
            settingsIntent.putExtra("extras", extras);
            startActivity(settingsIntent);
            return true;
        } else if (itemId == R.id.menu_pause_all) {
            LocalBroadcastManager.getInstance(this)
                    .sendBroadcast(new Intent(AppListFragment.BROADCAST_PAUSE_ALL));
            return true;
        } else if (itemId == R.id.menu_install_in_work) {
            pickApkToInstall();
            return true;
        } else {
            return super.onOptionsItemSelected(item);
        }
    }

    void pickApkToInstall() {
        if (mServiceWork == null) {
            Toast.makeText(this, R.string.install_app_to_profile_failed, Toast.LENGTH_LONG).show();
            return;
        }
        try {
            mSelectApk.launch(null);
        } catch (RuntimeException e) {
            Toast.makeText(this, R.string.install_app_to_profile_failed, Toast.LENGTH_LONG).show();
        }
    }

    private void onApkSelected(Uri uri) {
        if (uri == null) return;
        if (mServiceWork == null) {
            Toast.makeText(this, R.string.install_app_to_profile_failed, Toast.LENGTH_LONG).show();
            return;
        }

        try {
            UriForwardProxy proxy = new UriForwardProxy(getApplicationContext(), uri);
            mServiceWork.installApk(proxy, new IAppInstallCallback.Stub() {
                @Override
                public void callback(int result) {
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        // The other side will have closed the Fd for us
                        if (result == RESULT_OK) {
                            Toast.makeText(MainActivity.this,
                                    R.string.install_app_to_profile_success, Toast.LENGTH_LONG).show();
                        } else {
                            Toast.makeText(MainActivity.this,
                                    R.string.install_app_to_profile_failed, Toast.LENGTH_LONG).show();
                        }
                    });
                }
            });
        } catch (RemoteException | RuntimeException e) {
            Toast.makeText(this, R.string.install_app_to_profile_failed, Toast.LENGTH_LONG).show();
        }
    }
}
