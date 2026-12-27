package net.typeblog.shelter.ui;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;
import android.provider.Settings;
import android.view.View;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.SwitchPreferenceCompat;

import net.typeblog.shelter.R;
import net.typeblog.shelter.services.IShelterService;
import net.typeblog.shelter.update.UpdateController;
import net.typeblog.shelter.update.UpdateReminder;
import net.typeblog.shelter.util.SettingsManager;
import net.typeblog.shelter.util.Utility;

import java.util.Arrays;

public class SettingsFragment extends PreferenceFragmentCompat implements Preference.OnPreferenceChangeListener {
    private static final String SETTINGS_VERSION = "settings_version";
    private static final String SETTINGS_SOURCE_CODE = "settings_source_code";
    private static final String SETTINGS_CHECK_UPDATES = "settings_check_updates";
    private static final String SETTINGS_TURN_OFF_INSTALL_ACCESS = "settings_turn_off_install_access";
    private static final String SETTINGS_CROSS_PROFILE_FILE_CHOOSER = "settings_cross_profile_file_chooser";
    private static final String SETTINGS_BLOCK_CONTACTS_SEARCHING = "settings_block_contacts_searching";
    private static final String SETTINGS_AUTO_FREEZE_SERVICE = "settings_auto_freeze_service";
    private static final String SETTINGS_AUTO_FREEZE_DELAY = "settings_auto_freeze_delay";
    private static final String SETTINGS_SKIP_FOREGROUND = "settings_dont_freeze_foreground";

    private static final String SOURCE_CODE_URL = "https://github.com/vishwanathghuge97/twospace";
    private static final int[] AUTO_FREEZE_DELAY_SECONDS = new int[]{0, 60, 2 * 60, 5 * 60};

    private SettingsManager mManager = SettingsManager.getInstance();
    private IShelterService mServiceWork = null;

    private SwitchPreferenceCompat mPrefCrossProfileFileChooser = null;
    private SwitchPreferenceCompat mPrefBlockContactsSearching = null;
    private SwitchPreferenceCompat mPrefAutoFreezeService = null;
    private SwitchPreferenceCompat mPrefSkipForeground = null;

    private ValuePreference mPrefAutoFreezeDelay = null;
    private ValuePreference mPrefTurnOffInstallAccess = null;

    private UpdateController mUpdateController = null;

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        view.setBackgroundColor(ContextCompat.getColor(requireContext(), R.color.ts_bg));
        ViewCompat.setOnApplyWindowInsetsListener(view.findViewById(androidx.preference.R.id.recycler_view), (v, windowInsets) -> {
            Insets insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPaddingRelative(0, 0, 0, insets.bottom);
            return WindowInsetsCompat.CONSUMED;
        });
    }

    @Override
    public void onCreatePreferences(Bundle bundle, String s) {
        addPreferencesFromResource(R.xml.preferences_settings);
        Bundle extras = getActivity() != null ? getActivity().getIntent().getBundleExtra("extras") : null;
        IBinder service = extras != null ? extras.getBinder("profile_service") : null;
        mServiceWork = service != null ? IShelterService.Stub.asInterface(service) : null;

        // Set the displayed version
        ValuePreference prefVersion = findPreference(SETTINGS_VERSION);
        if (prefVersion != null) {
            try {
                prefVersion.setValue(
                        getContext().getPackageManager().getPackageInfo(
                                getContext().getPackageName(), 0).versionName);
            } catch (PackageManager.NameNotFoundException e) {
                // WTF?
            }
        }

        // Manual update check (Settings -> About -> Check for updates)
        Preference prefCheckUpdates = findPreference(SETTINGS_CHECK_UPDATES);
        if (prefCheckUpdates != null) {
            prefCheckUpdates.setOnPreferenceClickListener(pref -> {
                if (mUpdateController == null) {
                    mUpdateController = new UpdateController(requireActivity());
                }
                mUpdateController.startCheck();
                return true;
            });
        }

        // Post-update reminder row: only shown while Android still allows this
        // app to install APKs. It disappears on resume as soon as the user
        // turns the permission off in system settings.
        mPrefTurnOffInstallAccess = findPreference(SETTINGS_TURN_OFF_INSTALL_ACCESS);
        if (mPrefTurnOffInstallAccess != null) {
            mPrefTurnOffInstallAccess.setOnPreferenceClickListener(pref -> {
                if (!UpdateReminder.openInstallPermissionSettings(requireContext())) {
                    Toast.makeText(requireContext(),
                            R.string.update_turn_off_settings_fallback,
                            Toast.LENGTH_LONG).show();
                }
                return true;
            });
        }
        updateInstallAccessRow();

        // Open source code url on click
        Preference prefSourceCode = findPreference(SETTINGS_SOURCE_CODE);
        if (prefSourceCode != null) {
            prefSourceCode.setOnPreferenceClickListener(pref -> {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(SOURCE_CODE_URL)));
                return true;
            });
        }

        // === Interactions ===
        mPrefCrossProfileFileChooser = findPreference(SETTINGS_CROSS_PROFILE_FILE_CHOOSER);
        if (mPrefCrossProfileFileChooser != null) {
            mPrefCrossProfileFileChooser.setChecked(mManager.getCrossProfileFileChooserEnabled());
            mPrefCrossProfileFileChooser.setOnPreferenceChangeListener(this);
        }
        mPrefBlockContactsSearching = findPreference(SETTINGS_BLOCK_CONTACTS_SEARCHING);
        if (mPrefBlockContactsSearching != null) {
            mPrefBlockContactsSearching.setChecked(mManager.getBlockContactsSearchingEnabled());
            mPrefBlockContactsSearching.setOnPreferenceChangeListener(this);
        }

        // === Services ===
        mPrefAutoFreezeService = findPreference(SETTINGS_AUTO_FREEZE_SERVICE);
        if (mPrefAutoFreezeService != null) {
            mPrefAutoFreezeService.setChecked(mManager.getAutoFreezeServiceEnabled());
            mPrefAutoFreezeService.setOnPreferenceChangeListener(this);
        }
        mPrefAutoFreezeDelay = findPreference(SETTINGS_AUTO_FREEZE_DELAY);
        if (mPrefAutoFreezeDelay != null) {
            mPrefAutoFreezeDelay.setOnPreferenceClickListener(pref -> {
                showAutoFreezeDelayDialog();
                return true;
            });
        }
        updateAutoFreezeDelay();
        mPrefSkipForeground = findPreference(SETTINGS_SKIP_FOREGROUND);
        if (mPrefSkipForeground != null) {
            mPrefSkipForeground.setChecked(mManager.getSkipForegroundEnabled());
            mPrefSkipForeground.setOnPreferenceChangeListener(this);
        }
        updateAutoPauseRows();

        // Disable FileSuttle on Q for now
        // Supported on R and beyond
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q && mPrefCrossProfileFileChooser != null) {
            mPrefCrossProfileFileChooser.setEnabled(false);
        }

        // Disable FileShuttle for Android Go
        // as it requires SYSTEM_ALERT_WINDOW which
        // is not allowed on Go devices
        ActivityManager am = (ActivityManager) getContext().getSystemService(Context.ACTIVITY_SERVICE);
        if (am.isLowRamDevice() && mPrefCrossProfileFileChooser != null) {
            mPrefCrossProfileFileChooser.setEnabled(false);
        }
    }

    @Override
    public void onResume() {
        super.onResume();

        // Update all preferences that may change when returning
        // i.e. preferences that open another dialog for picking
        updateAutoFreezeDelay();

        // Resume an update flow after the install-permission screen
        if (mUpdateController != null) {
            mUpdateController.onResume();
        }

        // Re-read install access on every resume so the row disappears as soon
        // as the user turns it off in system settings.
        updateInstallAccessRow();
    }

    @Override
    public void onStop() {
        super.onStop();
        if (mUpdateController != null) {
            mUpdateController.onStop();
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (mUpdateController != null) {
            mUpdateController.onDestroy();
            mUpdateController = null;
        }
    }

    private void updateAutoFreezeDelay() {
        if (mPrefAutoFreezeDelay != null) {
            mPrefAutoFreezeDelay.setSummary(R.string.settings_auto_freeze_delay_summary);
            mPrefAutoFreezeDelay.setValue(getAutoFreezeDelayLabel(mManager.getAutoFreezeDelay()));
        }
    }

    private void showAutoFreezeDelayDialog() {
        String[] labels = Arrays.stream(AUTO_FREEZE_DELAY_SECONDS)
                .mapToObj(this::getAutoFreezeDelayLabel).toArray(String[]::new);
        int current = mManager.getAutoFreezeDelay();
        int checked = 0;
        for (int i = 0; i < AUTO_FREEZE_DELAY_SECONDS.length; i++) {
            if (AUTO_FREEZE_DELAY_SECONDS[i] == current) {
                checked = i;
                break;
            }
        }
        new AlertDialog.Builder(requireContext())
                .setTitle(R.string.settings_auto_freeze_delay_title)
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    mManager.setAutoFreezeDelay(AUTO_FREEZE_DELAY_SECONDS[which]);
                    updateAutoFreezeDelay();
                    dialog.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private String getAutoFreezeDelayLabel(int seconds) {
        switch (seconds) {
            case 60:
                return getString(R.string.settings_delay_one_minute);
            case 120:
                return getString(R.string.settings_delay_two_minutes);
            case 300:
                return getString(R.string.settings_delay_five_minutes);
            case 0:
            default:
                return getString(R.string.settings_delay_now);
        }
    }

    private void updateAutoPauseRows() {
        boolean visible = mManager.getAutoFreezeServiceEnabled();
        if (mPrefAutoFreezeDelay != null) {
            mPrefAutoFreezeDelay.setVisible(visible);
        }
        if (mPrefSkipForeground != null) {
            mPrefSkipForeground.setVisible(visible);
        }
    }

    private void updateInstallAccessRow() {
        if (mPrefTurnOffInstallAccess != null) {
            mPrefTurnOffInstallAccess.setVisible(
                    UpdateReminder.isInstallAccessOn(requireContext()));
        }
    }

    @Override
    public boolean onPreferenceChange(Preference preference, Object newState) {
        if (preference == mPrefCrossProfileFileChooser) {
            boolean enabled = (boolean) newState;
            if (!enabled) {
                mManager.setCrossProfileFileChooserEnabled(false);
                return true;
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                // Request all files permission on R and beyond
                boolean hasPermission = ensureSpecialAccessPermission(() -> {
                    try {
                        return mServiceWork != null
                                && mServiceWork.hasAllFileAccessPermission()
                                && Utility.checkAllFileAccessPermission();
                    } catch (RemoteException | RuntimeException e) {
                        return false;
                    }
                }, R.string.request_storage_manager, Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);

                if (!hasPermission) {
                    return false;
                }

                // Also needs system alert window permission
                // because moving files between spaces needs to start activities in the background
                // We cannot do the same notification trick as in initial setup
                // because it would be too annoying having to click a notification
                // every time a user tries to move files.
                // NOTE: Enabling this permission may mask some bugs with background
                // activities. Always test with this disabled.
                hasPermission = ensureSpecialAccessPermission(() -> {
                    try {
                        return mServiceWork != null
                                && mServiceWork.hasSystemAlertPermission()
                                && Utility.checkSystemAlertPermission(getContext());
                    } catch (RemoteException | RuntimeException e) {
                        return false;
                    }
                }, R.string.request_system_alert, Settings.ACTION_MANAGE_OVERLAY_PERMISSION);

                if (!hasPermission) {
                    return false;
                }
            }

            mManager.setCrossProfileFileChooserEnabled(true);
            return true;
        } else if (preference == mPrefBlockContactsSearching) {
            mManager.setBlockContactsSearchingEnabled((boolean) newState);
            return true;
        } else if (preference == mPrefAutoFreezeService) {
            mManager.setAutoFreezeServiceEnabled((boolean) newState);
            updateAutoPauseRows();
            return true;
        } else if (preference == mPrefSkipForeground) {
            boolean enabled = (boolean) newState;
            if (!enabled) {
                mManager.setSkipForegroundEnabled(false);
                return true;
            }

            boolean hasPermission = ensureSpecialAccessPermission(() -> {
                try {
                    return mServiceWork != null
                            && mServiceWork.hasUsageStatsPermission()
                            && Utility.checkUsageStatsPermission(getContext());
                } catch (RemoteException | RuntimeException e) {
                    return false;
                }
            }, R.string.request_usage_stats, Settings.ACTION_USAGE_ACCESS_SETTINGS);

            if (!hasPermission)
                return false;

            mManager.setSkipForegroundEnabled(true);
            return true;
        } else {
            return false;
        }
    }

    private interface CheckPermissionCallback {
        boolean check();
    }

    private boolean ensureSpecialAccessPermission(CheckPermissionCallback checkPermission, int alertRes, String settingsAction) {
        if (!checkPermission.check()) {
            new AlertDialog.Builder(getContext())
                    .setMessage(alertRes)
                    .setPositiveButton(android.R.string.ok,
                            (dialog, which) -> startActivity(new Intent(settingsAction)))
                    .setNegativeButton(android.R.string.cancel,
                            (dialog, which) -> dialog.dismiss())
                    .show();
            return false;
        } else {
            return true;
        }
    }
}
