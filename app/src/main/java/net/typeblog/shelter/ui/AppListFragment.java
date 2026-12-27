package net.typeblog.shelter.ui;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.os.RemoteException;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CompoundButton;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.localbroadcastmanager.content.LocalBroadcastManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.google.android.material.bottomsheet.BottomSheetDialog;

import net.typeblog.shelter.R;
import net.typeblog.shelter.services.IAppInstallCallback;
import net.typeblog.shelter.services.IGetAppsCallback;
import net.typeblog.shelter.services.ILoadIconCallback;
import net.typeblog.shelter.services.IShelterService;
import net.typeblog.shelter.services.ShelterService;
import net.typeblog.shelter.util.ApplicationInfoWrapper;
import net.typeblog.shelter.util.AuthenticationUtility;
import net.typeblog.shelter.util.LocalStorageManager;
import net.typeblog.shelter.util.Utility;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

public class AppListFragment extends BaseFragment {
    static final String BROADCAST_REFRESH = "net.typeblog.shelter.broadcast.REFRESH";
    static final String BROADCAST_PAUSE_ALL = "net.typeblog.shelter.broadcast.PAUSE_ALL";

    private IShelterService mService = null;
    private boolean mIsRemote = false;
    private boolean mRefreshing = false;
    private Drawable mDefaultIcon = null;

    // Cache of allowed Cross-profile widget providers
    // Only useful if this fragment manages the work profile
    private Set<String> mCrossProfileWidgetProviders = new HashSet<>();

    // Packages allowed to interact across profiles
    private Set<String> mCrossProfilePackages = new HashSet<>();

    // Views
    private RecyclerView mList = null;
    private AppListAdapter mAdapter = null;
    private SwipeRefreshLayout mSwipeRefresh = null;
    private View mLoadingView = null;
    private View mEmptyState = null;
    private TextView mEmptyTitle = null;
    private TextView mEmptyMessage = null;
    private View mEmptyAction = null;
    private View mEmptySearchAction = null;
    private boolean mHasLoaded = false;
    private boolean mLoadFailed = false;

    // Receiver for Refresh events
    // used for app changes
    private BroadcastReceiver mRefreshReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            refresh();
        }
    };

    // Receiver for Pause all apps action from the Work overflow
    private BroadcastReceiver mPauseAllReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (mIsRemote) {
                pauseAllShownApps();
            }
        }
    };

    // Receiver for search event
    private BroadcastReceiver mSearchReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (mAdapter == null) return;
            String query = intent.getStringExtra("text");
            if (query != null && query.isEmpty()) {
                // Consider empty query as null
                query = null;
            }
            mAdapter.setSearchQuery(query);
            updateEmptyState();
            updateWorkPausableCount();
        }
    };

    static AppListFragment newInstance(boolean isRemote) {
        AppListFragment fragment = new AppListFragment();
        Bundle args = new Bundle();
        // Only plain data goes into fragment arguments: they are saved and
        // restored by the system. The service binder is resolved from the host
        // activity at runtime, so restored fragments never keep a dead binder.
        args.putBoolean("is_remote", isRemote);
        fragment.setArguments(args);
        return fragment;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mDefaultIcon = getActivity().getPackageManager().getDefaultActivityIcon();
        Bundle args = getArguments();
        mIsRemote = args != null && args.getBoolean("is_remote");
    }

    /** Resolve the current service from the host activity. */
    private boolean ensureService() {
        if (!(getActivity() instanceof MainActivity)) return false;
        IShelterService service = ((MainActivity) getActivity()).getService(mIsRemote);
        if (service == null) return false;
        mService = service;
        if (mAdapter != null) {
            mAdapter.setService(service);
        }
        return true;
    }

    /** Called by MainActivity once both profile services are bound. */
    void onHostServicesReady() {
        if (!ensureService() || mAdapter == null) return;
        updateEmptyState();
        updateWorkPausableCount();
        // A restored fragment may have tried to load before the services were
        // bound again. Only kick off a load if there is nothing loaded yet.
        if (!mHasLoaded && !mRefreshing) {
            refresh();
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        LocalBroadcastManager.getInstance(getContext())
                .registerReceiver(mRefreshReceiver, new IntentFilter(BROADCAST_REFRESH));
        LocalBroadcastManager.getInstance(getContext())
                .registerReceiver(mSearchReceiver,
                        new IntentFilter(MainActivity.BROADCAST_SEARCH_FILTER_CHANGED));
        if (mIsRemote) {
            LocalBroadcastManager.getInstance(getContext())
                    .registerReceiver(mPauseAllReceiver, new IntentFilter(BROADCAST_PAUSE_ALL));
        }
        if (mAdapter != null) {
            ensureService();
            // The search query lives in the activity and survives tab switches;
            // apply it to this fragment's adapter when it becomes active.
            if (getActivity() instanceof MainActivity) {
                mAdapter.setSearchQuery(((MainActivity) getActivity()).getCurrentSearchQuery());
            }
            updateEmptyState();
            updateWorkPausableCount();
        }
        refresh();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        mRefreshing = false;
        mHasLoaded = false;
        mLoadFailed = false;
        mAdapter = null;
        mList = null;
        mSwipeRefresh = null;
        mLoadingView = null;
        mEmptyState = null;
        mEmptyTitle = null;
        mEmptyMessage = null;
        mEmptyAction = null;
        mEmptySearchAction = null;
    }

    @Override
    public void onPause() {
        super.onPause();
        LocalBroadcastManager.getInstance(getContext())
                .unregisterReceiver(mRefreshReceiver);
        LocalBroadcastManager.getInstance(getContext())
                .unregisterReceiver(mSearchReceiver);
        if (mIsRemote) {
            LocalBroadcastManager.getInstance(getContext()).unregisterReceiver(mPauseAllReceiver);
        }
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.fragment_list, container, false);

        // Save the views
        mList = view.findViewById(R.id.fragment_list_recycler_view);
        mSwipeRefresh = view.findViewById(R.id.fragment_swipe_refresh);
        mLoadingView = view.findViewById(R.id.fragment_loading);
        mEmptyState = view.findViewById(R.id.fragment_empty_state);
        mEmptyTitle = view.findViewById(R.id.fragment_empty_title);
        mEmptyMessage = view.findViewById(R.id.fragment_empty_message);
        mEmptyAction = view.findViewById(R.id.fragment_empty_action);
        mEmptySearchAction = view.findViewById(R.id.fragment_empty_search_action);

        mSwipeRefresh.setColorSchemeResources(R.color.ts_primary);
        mSwipeRefresh.setProgressBackgroundColorSchemeResource(R.color.ts_surface);
        mList.setVisibility(View.INVISIBLE);
        mLoadingView.setVisibility(View.VISIBLE);
        mEmptyState.setVisibility(View.GONE);

        mAdapter = new AppListAdapter(mService, mDefaultIcon);
        mAdapter.setAppActionHandler(info -> showAppActionsSheet(info));
        mAdapter.setOnEmptyChangedListener(this::updateEmptyState);
        mList.setAdapter(mAdapter);
        mList.setLayoutManager(new LinearLayoutManager(getActivity()));
        mList.setHasFixedSize(true);

        mSwipeRefresh.setOnRefreshListener(this::refresh);
        mEmptyAction.setOnClickListener(v -> onEmptyActionClicked());
        mEmptySearchAction.setOnClickListener(v -> onEmptyActionClicked());

        return view;
    }

    private void updateEmptyState() {
        if (mAdapter == null || mEmptyState == null) return;

        if (mLoadFailed) {
            mEmptyState.setVisibility(View.VISIBLE);
            mEmptyTitle.setText(R.string.main_load_error_title);
            mEmptyMessage.setText(R.string.main_load_error_body);
            ((TextView) mEmptyAction).setText(R.string.main_load_error_action);
            mEmptyAction.setVisibility(View.VISIBLE);
            mEmptySearchAction.setVisibility(View.GONE);
            return;
        }
        if (!mHasLoaded) return;

        int total = mAdapter.getTotalCount();
        int shown = mAdapter.getItemCount();
        if (total == 0) {
            mEmptyState.setVisibility(View.VISIBLE);
            if (mIsRemote) {
                mEmptyTitle.setText(R.string.main_empty_work_title);
                mEmptyMessage.setText(R.string.main_empty_work_body);
                ((TextView) mEmptyAction).setText(R.string.main_empty_work_action);
                mEmptyAction.setVisibility(View.VISIBLE);
                mEmptySearchAction.setVisibility(View.GONE);
            } else {
                mEmptyTitle.setText(R.string.main_empty_title);
                mEmptyMessage.setText(R.string.main_empty_body);
                mEmptyAction.setVisibility(View.GONE);
                mEmptySearchAction.setVisibility(View.GONE);
            }
        } else if (shown == 0) {
            mEmptyState.setVisibility(View.VISIBLE);
            mEmptyTitle.setText(getString(R.string.main_empty_search_title, mAdapter.getSearchQuery()));
            mEmptyMessage.setText(R.string.main_empty_search_body);
            mEmptyAction.setVisibility(View.GONE);
            mEmptySearchAction.setVisibility(View.VISIBLE);
        } else {
            mEmptyState.setVisibility(View.GONE);
        }
    }

    private void onEmptyActionClicked() {
        if (mLoadFailed) {
            mLoadFailed = false;
            if (mLoadingView != null) mLoadingView.setVisibility(View.VISIBLE);
            if (mList != null) mList.setVisibility(View.INVISIBLE);
            if (mEmptyState != null) mEmptyState.setVisibility(View.GONE);
            refresh();
            return;
        }
        if (mAdapter.getTotalCount() == 0 && mIsRemote) {
            ((MainActivity) getActivity()).selectTab(false);
        } else {
            Intent intent = new Intent(MainActivity.BROADCAST_SEARCH_FILTER_CHANGED);
            intent.putExtra("text", "");
            LocalBroadcastManager.getInstance(getContext()).sendBroadcast(intent);
            LocalBroadcastManager.getInstance(getContext())
                    .sendBroadcast(new Intent(MainActivity.BROADCAST_CLEAR_SEARCH));
        }
    }

    private void pauseAllShownApps() {
        if (mAdapter == null || !ensureService()) return;
        // Pause all unpaused non-system Second space apps, even while a search
        // filter is active (the action is not limited to the visible rows).
        int count = mAdapter.getTotalCount();
        for (int i = 0; i < count; i++) {
            ApplicationInfoWrapper app = mAdapter.getOrigItem(i);
            if (app.isSystem() || app.isHidden()) continue;
            try {
                mService.freezeApp(app);
            } catch (RemoteException ignored) {
            }
        }
        Toast.makeText(getContext(), R.string.toast_all_paused, Toast.LENGTH_SHORT).show();
        refresh();
    }

    private void updateWorkPausableCount() {
        if (!mIsRemote || mAdapter == null || !(getActivity() instanceof MainActivity)) return;
        int pausable = 0;
        for (int i = 0; i < mAdapter.getTotalCount(); i++) {
            ApplicationInfoWrapper app = mAdapter.getOrigItem(i);
            if (!app.isSystem() && !app.isHidden()) pausable++;
        }
        ((MainActivity) getActivity()).onWorkPausableCount(pausable);
    }

    private void runOnUiThreadIfAlive(Runnable action) {
        if (!isAdded() || getActivity() == null) return;
        getActivity().runOnUiThread(() -> {
            if (!isAdded() || getActivity() == null
                    || mAdapter == null || mSwipeRefresh == null) return;
            action.run();
        });
    }

    void refresh() {
        if (mAdapter == null || mRefreshing || mSwipeRefresh == null) return;
        if (!ensureService()) {
            // Services are still binding; MainActivity calls onHostServicesReady().
            return;
        }
        mRefreshing = true;
        mSwipeRefresh.setRefreshing(true);

        try {
            mService.getApps(new IGetAppsCallback.Stub() {
                @Override
                public void callback(List<ApplicationInfoWrapper> apps) {
                    final List<String> widgetProviders = new ArrayList<>();
                    final List<String> crossProfilePackages = new ArrayList<>();
                    if (mIsRemote) {
                        // Update the cross-profile packages / widget providers list
                        try {
                            widgetProviders.addAll(mService.getCrossProfileWidgetProviders());

                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                                crossProfilePackages.addAll(mService.getCrossProfilePackages());
                        } catch (RemoteException ignored) {

                        }
                    }

                    runOnUiThreadIfAlive(() -> {
                        if (mIsRemote) {
                            mCrossProfileWidgetProviders.clear();
                            mCrossProfileWidgetProviders.addAll(widgetProviders);
                            mCrossProfilePackages.clear();
                            mCrossProfilePackages.addAll(crossProfilePackages);
                        }
                        mSwipeRefresh.setRefreshing(false);
                        mHasLoaded = true;
                        mLoadFailed = false;
                        mLoadingView.setVisibility(View.GONE);
                        mList.setVisibility(View.VISIBLE);
                        mAdapter.setData(apps);
                        ((MainActivity) getActivity()).onAppCount(mIsRemote, apps.size());
                        mRefreshing = false;
                        updateEmptyState();
                        updateWorkPausableCount();
                    });
                }
            });
        } catch (RemoteException e) {
            showLoadFailed();
        }
    }

    private void showLoadFailed() {
        runOnUiThreadIfAlive(() -> {
            mRefreshing = false;
            mSwipeRefresh.setRefreshing(false);
            if (mHasLoaded) {
                // An already-visible list stays usable when a later refresh
                // fails; only the pull-to-refresh spinner stops.
                return;
            }
            mLoadFailed = true;
            mLoadingView.setVisibility(View.GONE);
            mList.setVisibility(View.INVISIBLE);
            updateEmptyState();
        });
    }

    private void showAppActionsSheet(final ApplicationInfoWrapper app) {
        if (!ensureService()) return;
        final BottomSheetDialog dialog = new BottomSheetDialog(requireContext());
        View sheet = LayoutInflater.from(requireContext()).inflate(R.layout.sheet_app_actions, null);
        dialog.setContentView(sheet);

        final String packageName = app.getPackageName();
        ((TextView) sheet.findViewById(R.id.sheet_app_title)).setText(app.getLabel());
        ((TextView) sheet.findViewById(R.id.sheet_app_caption)).setText(
                !mIsRemote ? R.string.fragment_profile_main
                        : app.isHidden() ? R.string.sheet_caption_work_paused
                        : R.string.fragment_profile_work);

        final ImageView appIcon = sheet.findViewById(R.id.sheet_app_icon);
        appIcon.setImageDrawable(mDefaultIcon);
        try {
            mService.loadIcon(app, new ILoadIconCallback.Stub() {
                @Override
                public void callback(Bitmap icon) {
                    if (!isAdded() || getActivity() == null) return;
                    getActivity().runOnUiThread(() -> {
                        if (isAdded()) appIcon.setImageBitmap(icon);
                    });
                }
            });
        } catch (RemoteException ignored) {
        }

        final View openButton = sheet.findViewById(R.id.sheet_btn_open);
        if (mIsRemote) {
            // Second space apps need the work-profile flow to unfreeze and launch.
            openButton.setOnClickListener(v -> {
                dialog.dismiss();
                Intent intent = new Intent(DummyActivity.UNFREEZE_AND_LAUNCH);
                intent.setComponent(new ComponentName(getContext(), DummyActivity.class));
                intent.putExtra("packageName", packageName);
                intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                DummyActivity.registerSameProcessRequest(intent);
                startActivity(intent);
            });
        } else {
            // Personal apps belong to this profile: launch them directly.
            // Routing them through DummyActivity would forward to Second space.
            final Intent launchIntent =
                    getContext().getPackageManager().getLaunchIntentForPackage(packageName);
            openButton.setVisibility(launchIntent != null ? View.VISIBLE : View.GONE);
            if (launchIntent != null) {
                openButton.setOnClickListener(v -> {
                    dialog.dismiss();
                    try {
                        startActivity(launchIntent);
                    } catch (ActivityNotFoundException | SecurityException e) {
                        Toast.makeText(getContext(),
                                getString(R.string.launch_app_fail, app.getLabel()),
                                Toast.LENGTH_SHORT).show();
                    }
                });
            }
        }

        final View rowPause = sheet.findViewById(R.id.sheet_row_pause);
        final ImageView pauseIcon = sheet.findViewById(R.id.sheet_pause_icon);
        final TextView pauseLabel = sheet.findViewById(R.id.sheet_pause_label);
        final TextView pauseCaption = sheet.findViewById(R.id.sheet_pause_caption);
        if (mIsRemote) {
            rowPause.setVisibility(View.VISIBLE);
            boolean paused = app.isHidden();
            pauseIcon.setImageResource(paused ? R.drawable.ic_resume_24 : R.drawable.ic_pause_24);
            pauseLabel.setText(paused ? R.string.sheet_resume : R.string.sheet_pause);
            pauseCaption.setVisibility(paused ? View.GONE : View.VISIBLE);
            rowPause.setOnClickListener(v -> {
                dialog.dismiss();
                if (app.isHidden()) {
                    try {
                        mService.unfreezeApp(app);
                    } catch (RemoteException ignored) {
                    }
                    Toast.makeText(getContext(),
                            getString(R.string.toast_resumed, app.getLabel()), Toast.LENGTH_SHORT).show();
                } else {
                    try {
                        mService.freezeApp(app);
                    } catch (RemoteException ignored) {
                    }
                    Toast.makeText(getContext(),
                            getString(R.string.toast_paused, app.getLabel()), Toast.LENGTH_SHORT).show();
                }
                refresh();
            });
        } else {
            rowPause.setVisibility(View.GONE);
        }

        final View rowClone = sheet.findViewById(R.id.sheet_row_clone);
        rowClone.setVisibility(app.isSystem() ? View.GONE : View.VISIBLE);
        ((TextView) sheet.findViewById(R.id.sheet_clone_label)).setText(
                mIsRemote ? R.string.sheet_add_to_personal : R.string.sheet_add_to_work);
        rowClone.setOnClickListener(v -> {
            dialog.dismiss();
            if (Utility.isMIUI() && !app.isSystem()) {
                // Cannot clone non-system apps on MIUI
                new AlertDialog.Builder(requireContext())
                        .setMessage(R.string.miui_cannot_clone)
                        .setPositiveButton(android.R.string.ok, null)
                        .setNegativeButton(R.string.continue_anyway, (diag, button) ->
                                installOrUninstall(app, true))
                        .show();
            } else {
                installOrUninstall(app, true);
            }
        });

        final View rowShortcut = sheet.findViewById(R.id.sheet_row_shortcut);
        final View dividerBeforeMore = sheet.findViewById(R.id.sheet_divider_before_more);
        final View moreToggle = sheet.findViewById(R.id.sheet_more_toggle);
        final View moreOptions = sheet.findViewById(R.id.sheet_more_options);
        final ImageView moreChevron = sheet.findViewById(R.id.sheet_more_chevron);
        if (mIsRemote) {
            rowShortcut.setVisibility(View.VISIBLE);
            rowShortcut.setOnClickListener(v -> {
                dialog.dismiss();
                loadIconAndAddUnfreezeShortcut(app, null);
            });
            dividerBeforeMore.setVisibility(View.VISIBLE);
            moreToggle.setVisibility(View.VISIBLE);
            moreOptions.setVisibility(View.GONE);
            moreChevron.setRotation(90f);
            moreToggle.setOnClickListener(v -> {
                boolean expanded = moreOptions.getVisibility() != View.VISIBLE;
                moreOptions.setVisibility(expanded ? View.VISIBLE : View.GONE);
                moreChevron.setRotation(expanded ? 270f : 90f);
            });
        } else {
            rowShortcut.setVisibility(View.GONE);
            dividerBeforeMore.setVisibility(View.GONE);
            moreToggle.setVisibility(View.GONE);
            moreOptions.setVisibility(View.GONE);
        }

        final CompoundButton widgetsSwitch = sheet.findViewById(R.id.sheet_widgets_switch);
        widgetsSwitch.setChecked(mCrossProfileWidgetProviders.contains(packageName));
        final boolean[] revertingWidgetsSwitch = new boolean[1];
        widgetsSwitch.setOnCheckedChangeListener((button, isChecked) -> {
            if (revertingWidgetsSwitch[0]) return;
            boolean res = false;
            try {
                res = mService.setCrossProfileWidgetProviderEnabled(packageName, isChecked);
            } catch (RemoteException ignored) {
            }
            if (res) {
                if (isChecked) {
                    mCrossProfileWidgetProviders.add(packageName);
                } else {
                    mCrossProfileWidgetProviders.remove(packageName);
                }
            } else {
                revertingWidgetsSwitch[0] = true;
                widgetsSwitch.setChecked(!isChecked);
                revertingWidgetsSwitch[0] = false;
            }
        });
        sheet.findViewById(R.id.sheet_row_widgets).setOnClickListener(
                v -> widgetsSwitch.setChecked(!widgetsSwitch.isChecked()));

        final View rowInteraction = sheet.findViewById(R.id.sheet_row_interaction);
        final CompoundButton interactionSwitch = sheet.findViewById(R.id.sheet_interaction_switch);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            rowInteraction.setVisibility(View.VISIBLE);
            interactionSwitch.setChecked(mCrossProfilePackages.contains(packageName));
            interactionSwitch.setOnCheckedChangeListener((button, isChecked) -> {
                if (isChecked) {
                    mCrossProfilePackages.add(packageName);
                } else {
                    mCrossProfilePackages.remove(packageName);
                }
                try {
                    mService.setCrossProfilePackages(new ArrayList<>(mCrossProfilePackages));
                } catch (RemoteException ignored) {
                }
            });
            rowInteraction.setOnClickListener(
                    v -> interactionSwitch.setChecked(!interactionSwitch.isChecked()));
        } else {
            rowInteraction.setVisibility(View.GONE);
        }

        final View rowUninstall = sheet.findViewById(R.id.sheet_row_uninstall);
        final View dividerBeforeUninstall = sheet.findViewById(R.id.sheet_divider_before_uninstall);
        rowUninstall.setVisibility(app.isSystem() ? View.GONE : View.VISIBLE);
        dividerBeforeUninstall.setVisibility(app.isSystem() ? View.GONE : View.VISIBLE);
        rowUninstall.setOnClickListener(v -> {
            dialog.dismiss();
            installOrUninstall(app, false);
        });

        dialog.show();
    }

    void installOrUninstall(final ApplicationInfoWrapper app, final boolean isInstall) {
        if (!(getActivity() instanceof MainActivity)) return;
        final MainActivity activity = (MainActivity) getActivity();
        IAppInstallCallback.Stub callback = new IAppInstallCallback.Stub() {
            @Override
            public void callback(int result) {
                runOnUiThreadIfAlive(() ->
                        installAppCallback(result, app, isInstall));
            }
        };

        final IShelterService target = isInstall
                ? activity.getOtherService(mIsRemote)
                : (ensureService() ? mService : null);
        if (target == null) return;

        try {
            if (isInstall) {
                target.installApp(app, callback);
            } else {
                target.uninstallApp(app, callback);
            }
        } catch (RemoteException e) {
            // TODO: Maybe tell the user?
        }
    }

    void installAppCallback(int result, ApplicationInfoWrapper app, boolean isInstall) {
        if (getContext() == null) return;
        if (result == Activity.RESULT_OK) {
            int messageRes = isInstall
                    ? (mIsRemote ? R.string.toast_added_to_personal : R.string.toast_added_to_work)
                    : R.string.toast_uninstalled;
            Toast.makeText(getContext(),
                    String.format(getString(messageRes), app.getLabel()), Toast.LENGTH_SHORT).show();
            LocalBroadcastManager.getInstance(getContext())
                    .sendBroadcast(new Intent(BROADCAST_REFRESH));
        } else if (result == ShelterService.RESULT_CANNOT_INSTALL_SYSTEM_APP) {
            Toast.makeText(getContext(),
                    getString(isInstall ? R.string.toast_cannot_add : R.string.toast_cannot_uninstall),
                    Toast.LENGTH_SHORT).show();
        }
    }

    void loadIconAndAddUnfreezeShortcut(final ApplicationInfoWrapper app, final List<ApplicationInfoWrapper> linkedApps) {
        if (!ensureService()) return;
        try {
            // Call the service to load the latest icon
            mService.loadIcon(app, new ILoadIconCallback.Stub() {
                @Override
                public void callback(Bitmap icon) {
                    if (!isAdded() || getActivity() == null || getContext() == null) return;
                    getActivity().runOnUiThread(() -> {
                        if (isAdded() && getContext() != null) {
                            addUnfreezeShortcut(app, linkedApps, icon);
                        }
                    });
                }
            });
        } catch (RemoteException e) {
            // Ignore
        }
    }

    void addUnfreezeShortcut(ApplicationInfoWrapper app, List<ApplicationInfoWrapper> linkedApps, Bitmap icon) {
        String id = "shelter-" + app.getPackageName();
        // First, create an Intent to be sent when clicking on the shortcut
        Intent launchIntent = new Intent(DummyActivity.PUBLIC_UNFREEZE_AND_LAUNCH);
        launchIntent.setComponent(new ComponentName(getContext(), DummyActivity.class));
        String linkedPackagesStr = null;
        if (linkedApps != null) {
            linkedPackagesStr = linkedApps.stream()
                    .map(ApplicationInfoWrapper::getPackageName).collect(Collectors.joining(","));
            id += linkedPackagesStr.hashCode();
        }
        // The launcher keeps this intent for an unlimited time, so access is
        // authorised by a random per-shortcut token stored in our private prefs.
        // The packages themselves are looked up from storage when clicked.
        String token = AuthenticationUtility.generateToken();
        LocalStorageManager.getInstance().setString(
                LocalStorageManager.PREF_SHORTCUT_TOKEN_PREFIX + token,
                app.getPackageName() + "\n" + (linkedPackagesStr == null ? "" : linkedPackagesStr));
        launchIntent.putExtra(DummyActivity.EXTRA_SHORTCUT_TOKEN, token);
        launchIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);

        // Then tell the launcher to add the shortcut
        Utility.createLauncherShortcut(getContext(), launchIntent,
                Icon.createWithBitmap(icon), id,
                app.getLabel());
    }
}
