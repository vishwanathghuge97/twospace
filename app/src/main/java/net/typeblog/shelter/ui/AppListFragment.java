package net.typeblog.shelter.ui;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.os.RemoteException;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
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

import java.util.List;
import java.util.stream.Collectors;

public class AppListFragment extends BaseFragment {
    static final String BROADCAST_REFRESH = "net.typeblog.shelter.broadcast.REFRESH";
    static final String BROADCAST_PAUSE_ALL = "net.typeblog.shelter.broadcast.PAUSE_ALL";

    private IShelterService mService = null;
    private boolean mIsRemote = false;
    private boolean mRefreshing = false;
    private Drawable mDefaultIcon = null;
    private BottomSheetDialog mActionsDialog = null;

    // Views
    private RecyclerView mList = null;
    private AppListAdapter mAdapter = null;
    private SwipeRefreshLayout mSwipeRefresh = null;
    private View mLoadingView = null;
    private View mEmptyState = null;
    private TextView mEmptyTitle = null;
    private TextView mEmptyMessage = null;
    private View mEmptyAction = null;
    private View mEmptySecondaryAction = null;
    private TextView mEmptyNote = null;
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
        try {
            if (!service.asBinder().pingBinder()) return false;
        } catch (RuntimeException e) {
            return false;
        }
        mService = service;
        if (mAdapter != null) {
            mAdapter.setService(service);
        }
        return true;
    }

    private void showToast(int resId) {
        if (!isAdded() || getContext() == null) return;
        Toast.makeText(getContext(), resId, Toast.LENGTH_SHORT).show();
    }

    private void showToast(String text) {
        if (!isAdded() || getContext() == null) return;
        Toast.makeText(getContext(), text, Toast.LENGTH_SHORT).show();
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
        if (mActionsDialog != null) {
            try {
                mActionsDialog.dismiss();
            } catch (RuntimeException ignored) {
            }
            mActionsDialog = null;
        }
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
        mEmptySecondaryAction = null;
        mEmptyNote = null;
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
        mEmptySecondaryAction = view.findViewById(R.id.fragment_empty_secondary_action);
        mEmptyNote = view.findViewById(R.id.fragment_empty_note);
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
        mEmptySecondaryAction.setOnClickListener(v -> onEmptySecondaryActionClicked());
        mEmptySearchAction.setOnClickListener(v -> clearSearch());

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
            mEmptySecondaryAction.setVisibility(View.GONE);
            mEmptyNote.setVisibility(View.GONE);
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
                ((TextView) mEmptySecondaryAction).setText(R.string.main_empty_work_go_personal);
                mEmptySecondaryAction.setVisibility(View.VISIBLE);
                mEmptyNote.setText(R.string.main_empty_work_note);
                mEmptyNote.setVisibility(View.VISIBLE);
                mEmptySearchAction.setVisibility(View.GONE);
            } else {
                mEmptyTitle.setText(R.string.main_empty_title);
                mEmptyMessage.setText(R.string.main_empty_body);
                mEmptyAction.setVisibility(View.GONE);
                mEmptySecondaryAction.setVisibility(View.GONE);
                mEmptyNote.setVisibility(View.GONE);
                mEmptySearchAction.setVisibility(View.GONE);
            }
        } else if (shown == 0) {
            mEmptyState.setVisibility(View.VISIBLE);
            mEmptyTitle.setText(getString(R.string.main_empty_search_title, mAdapter.getSearchQuery()));
            mEmptyMessage.setText(R.string.main_empty_search_body);
            mEmptyAction.setVisibility(View.GONE);
            mEmptySecondaryAction.setVisibility(View.GONE);
            mEmptyNote.setVisibility(View.GONE);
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
        if (mAdapter == null || !(getActivity() instanceof MainActivity)) return;
        if (mAdapter.getTotalCount() == 0 && mIsRemote) {
            ((MainActivity) getActivity()).pickApkToInstall();
        }
    }

    private void onEmptySecondaryActionClicked() {
        if (mAdapter == null || !(getActivity() instanceof MainActivity)) return;
        if (mAdapter.getTotalCount() == 0 && mIsRemote) {
            ((MainActivity) getActivity()).selectTab(false);
        }
    }

    private void clearSearch() {
        if (!isAdded() || getContext() == null) return;
        LocalBroadcastManager manager = LocalBroadcastManager.getInstance(getContext());
        Intent intent = new Intent(MainActivity.BROADCAST_SEARCH_FILTER_CHANGED);
        intent.putExtra("text", "");
        manager.sendBroadcast(intent);
        manager.sendBroadcast(new Intent(MainActivity.BROADCAST_CLEAR_SEARCH));
    }

    private void pauseAllShownApps() {
        if (mAdapter == null || !ensureService()) return;
        // Pause all unpaused non-system Second space apps, even while a search
        // filter is active (the action is not limited to the visible rows).
        int count = mAdapter.getTotalCount();
        int attempted = 0;
        int failed = 0;
        for (int i = 0; i < count; i++) {
            ApplicationInfoWrapper app = mAdapter.getOrigItem(i);
            if (app.isSystem() || app.isHidden()) continue;
            attempted++;
            try {
                if (!mService.freezeApp(app)) failed++;
            } catch (RemoteException | RuntimeException e) {
                failed++;
            }
        }
        if (attempted == 0) return;
        showToast(failed > 0 ? R.string.toast_action_failed : R.string.toast_all_paused);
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
            // Stop the pull-to-refresh spinner so it never spins forever.
            mSwipeRefresh.setRefreshing(false);
            return;
        }
        mRefreshing = true;
        mSwipeRefresh.setRefreshing(true);

        try {
            mService.getApps(new IGetAppsCallback.Stub() {
                @Override
                public void callback(List<ApplicationInfoWrapper> apps) {
                    if (apps == null) {
                        showLoadFailed();
                        return;
                    }
                    runOnUiThreadIfAlive(() -> {
                        mSwipeRefresh.setRefreshing(false);
                        mHasLoaded = true;
                        mLoadFailed = false;
                        mLoadingView.setVisibility(View.GONE);
                        mList.setVisibility(View.VISIBLE);
                        mAdapter.setData(apps);
                        if (getActivity() instanceof MainActivity) {
                            ((MainActivity) getActivity()).onAppCount(mIsRemote, apps.size());
                        }
                        mRefreshing = false;
                        updateEmptyState();
                        updateWorkPausableCount();
                    });
                }
            });
        } catch (RemoteException | RuntimeException e) {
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
        if (!isAdded() || getActivity() == null) return;
        if (!ensureService()) {
            showToast(R.string.toast_action_failed);
            return;
        }
        if (mActionsDialog != null) {
            try {
                mActionsDialog.dismiss();
            } catch (RuntimeException ignored) {
            }
            mActionsDialog = null;
        }
        final BottomSheetDialog dialog = new BottomSheetDialog(requireContext());
        mActionsDialog = dialog;
        dialog.setOnDismissListener(d -> {
            if (mActionsDialog == dialog) mActionsDialog = null;
        });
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
                    if (icon == null || !isAdded() || getActivity() == null) return;
                    getActivity().runOnUiThread(() -> {
                        if (isAdded() && icon != null) appIcon.setImageBitmap(icon);
                    });
                }
            });
        } catch (RemoteException | RuntimeException ignored) {
        }

        final View openButton = sheet.findViewById(R.id.sheet_btn_open);
        if (mIsRemote) {
            // Second space apps need the work-profile flow to unfreeze and launch.
            openButton.setOnClickListener(v -> {
                dialog.dismiss();
                if (!isAdded() || getActivity() == null) return;
                Intent intent = new Intent(DummyActivity.UNFREEZE_AND_LAUNCH);
                intent.setComponent(new ComponentName(getActivity(), DummyActivity.class));
                intent.putExtra("packageName", packageName);
                intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                DummyActivity.registerSameProcessRequest(intent);
                try {
                    startActivity(intent);
                } catch (RuntimeException e) {
                    showToast(getString(R.string.launch_app_fail, app.getLabel()));
                }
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
                    } catch (RuntimeException e) {
                        showToast(getString(R.string.launch_app_fail, app.getLabel()));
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
                if (!ensureService()) {
                    showToast(R.string.toast_action_failed);
                    return;
                }
                boolean wasPaused = app.isHidden();
                boolean ok;
                try {
                    ok = wasPaused ? mService.unfreezeApp(app) : mService.freezeApp(app);
                } catch (RemoteException | RuntimeException e) {
                    ok = false;
                }
                if (ok) {
                    showToast(getString(wasPaused ? R.string.toast_resumed : R.string.toast_paused,
                            app.getLabel()));
                } else {
                    showToast(R.string.toast_action_failed);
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
        if (mIsRemote) {
            rowShortcut.setVisibility(View.VISIBLE);
            rowShortcut.setOnClickListener(v -> {
                dialog.dismiss();
                loadIconAndAddUnfreezeShortcut(app, null);
            });
        } else {
            rowShortcut.setVisibility(View.GONE);
        }

        final View rowUninstall = sheet.findViewById(R.id.sheet_row_uninstall);
        final View dividerBeforeUninstall = sheet.findViewById(R.id.sheet_divider_before_uninstall);
        rowUninstall.setVisibility(app.isSystem() ? View.GONE : View.VISIBLE);
        dividerBeforeUninstall.setVisibility(app.isSystem() ? View.GONE : View.VISIBLE);
        rowUninstall.setOnClickListener(v -> {
            dialog.dismiss();
            installOrUninstall(app, false);
        });

        try {
            dialog.show();
        } catch (RuntimeException e) {
            if (mActionsDialog == dialog) mActionsDialog = null;
        }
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
        if (target == null) {
            showToast(R.string.toast_action_failed);
            return;
        }

        try {
            if (isInstall) {
                target.installApp(app, callback);
            } else {
                target.uninstallApp(app, callback);
            }
        } catch (RemoteException | RuntimeException e) {
            runOnUiThreadIfAlive(() -> showToast(R.string.toast_action_failed));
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
        } else if (result == ShelterService.RESULT_OPERATION_FAILED) {
            showToast(R.string.toast_action_failed);
        }
    }

    void loadIconAndAddUnfreezeShortcut(final ApplicationInfoWrapper app, final List<ApplicationInfoWrapper> linkedApps) {
        if (!ensureService()) {
            showToast(R.string.toast_action_failed);
            return;
        }
        try {
            // Call the service to load the latest icon
            mService.loadIcon(app, new ILoadIconCallback.Stub() {
                @Override
                public void callback(Bitmap icon) {
                    if (!isAdded() || getActivity() == null || getContext() == null) return;
                    getActivity().runOnUiThread(() -> {
                        if (!isAdded() || getContext() == null) return;
                        if (icon == null) {
                            showToast(R.string.toast_action_failed);
                            return;
                        }
                        addUnfreezeShortcut(app, linkedApps, icon);
                    });
                }
            });
        } catch (RemoteException | RuntimeException e) {
            showToast(R.string.toast_action_failed);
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
        try {
            Utility.createLauncherShortcut(getContext(), launchIntent,
                    Icon.createWithBitmap(icon), id,
                    app.getLabel());
        } catch (RuntimeException e) {
            showToast(R.string.toast_action_failed);
        }
    }
}
