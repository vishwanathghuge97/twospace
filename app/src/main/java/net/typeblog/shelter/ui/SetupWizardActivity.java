package net.typeblog.shelter.ui;

import androidx.activity.EdgeToEdge;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContract;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;

import android.app.admin.DevicePolicyManager;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.PersistableBundle;
import android.os.Process;
import android.os.UserHandle;
import android.os.UserManager;
import android.provider.Settings;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.progressindicator.CircularProgressIndicator;

import net.typeblog.shelter.R;
import net.typeblog.shelter.receivers.ShelterDeviceAdminReceiver;
import net.typeblog.shelter.util.AuthenticationUtility;
import net.typeblog.shelter.util.LocalStorageManager;
import net.typeblog.shelter.util.Utility;

public class SetupWizardActivity extends AppCompatActivity {
    // RESUME_SETUP should be used when MainActivity detects the provisioning has been
    // finished by the system, but the Shelter inside the profile has never been brought up
    // due to the user having not clicked on the notification yet (on Android 7 or lower).
    // TODO: When we remove support for Android 7, get rid of all of these nonsense :)
    public static final String ACTION_RESUME_SETUP = "net.typeblog.shelter.RESUME_SETUP";
    public static final String ACTION_PROFILE_PROVISIONED = "net.typeblog.shelter.PROFILE_PROVISIONED";
    private static final String TAG = "SetupWizardActivity";

    private DevicePolicyManager mPolicyManager = null;
    private LocalStorageManager mStorage = null;

    private final ActivityResultLauncher<String> mProvisionProfile =
            registerForActivityResult(new ProfileProvisionContract(), this::setupProfileCb);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        EdgeToEdge.enable(this);
        super.onCreate(savedInstanceState);
        // The user could click on the "finish provisioning" notification while having removed
        // this activity from the recents stack, in which case the notification will start a new
        // instance of activity
        if (ACTION_PROFILE_PROVISIONED.equals(getIntent().getAction()) && Utility.isWorkProfileAvailable(this)) {
            // ...in which case we should finish immediately and go back to MainActivity
            startActivity(new Intent(this, MainActivity.class));
            finish();
            return;
        }

        setContentView(R.layout.activity_setup_wizard);
        mPolicyManager = getSystemService(DevicePolicyManager.class);
        mStorage = LocalStorageManager.getInstance();
        // Don't use switchToFragment for the first time
        // because we don't want animation for the first fragment
        // (it would have nothing to animate upon, resulting in a black background)
        // On recreation, let the FragmentManager restore the current step instead
        // of restarting the wizard.
        if (savedInstanceState == null) {
            Fragment firstFragment;
            if (ACTION_RESUME_SETUP.equals(getIntent().getAction())) {
                firstFragment = new ActionRequiredFragment();
            } else if (!isProvisioningAllowedNow()) {
                // Provisioning is blocked (often by a work profile left from an
                // earlier install), so go straight to recovery instead of
                // walking through onboarding only to fail at the end.
                firstFragment = new FailedFragment();
            } else {
                firstFragment = new WelcomeFragment();
            }
            getSupportFragmentManager()
                    .beginTransaction()
                    .replace(R.id.setup_wizard_container, firstFragment)
                    .commit();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // DummyActivity will start this activity with an empty intent
        // once the provision is finalized
        if (ACTION_PROFILE_PROVISIONED.equals(intent.getAction()) && Utility.isWorkProfileAvailable(this))
            finishWithResult(true);
    }

    private <T extends BaseWizardFragment> void switchToFragment(T fragment, boolean reverseAnimation) {
        getSupportFragmentManager()
                .beginTransaction()
                .setCustomAnimations(
                        reverseAnimation ? R.anim.slide_in_from_left : R.anim.slide_in_from_right,
                        reverseAnimation ? R.anim.slide_out_to_right : R.anim.slide_out_to_left
                )
                .replace(R.id.setup_wizard_container, fragment)
                .commit();
    }

    private void finishWithResult(boolean succeeded) {
        setResult(succeeded ? RESULT_OK : RESULT_CANCELED);
        finish();
    }

    private void setupProfile() {
        if (!isProvisioningAllowedNow()) {
            switchToFragment(new FailedFragment(), false);
            return;
        }

        // Replace any stale key with a fresh one. It is handed to the managed
        // profile only through the system provisioning admin extras.
        String authKey = AuthenticationUtility.reset();

        try {
            mProvisionProfile.launch(authKey);
        } catch (ActivityNotFoundException e) {
            // How could this fail???
            switchToFragment(new FailedFragment(), false);
        }
    }

    private boolean isProvisioningAllowedNow() {
        return mPolicyManager != null
                && mPolicyManager.isProvisioningAllowed(DevicePolicyManager.ACTION_PROVISION_MANAGED_PROFILE);
    }

    // A leftover work profile from an earlier install blocks provisioning. There
    // is no public API for one app to remove another profile, so the recovery
    // screen links to the system screen that owns profile removal.
    private boolean hasExistingProfile() {
        UserManager userManager = getSystemService(UserManager.class);
        if (userManager == null) return false;
        UserHandle self = Process.myUserHandle();
        try {
            for (UserHandle profile : userManager.getUserProfiles()) {
                if (!self.equals(profile)) {
                    return true;
                }
            }
        } catch (SecurityException e) {
            Log.w(TAG, "could not list profiles", e);
        }
        return false;
    }

    private void retrySetup() {
        if (!isProvisioningAllowedNow()) {
            switchToFragment(new FailedFragment(), false);
            return;
        }
        switchToFragment(new PleaseWaitFragment(), false);
        setupProfile();
    }

    private boolean openWorkProfileSettings() {
        // Open the exported accounts screen (ACTION_MANAGED_PROFILE_SETTINGS needs
        // MANAGE_USERS for third-party apps). These AOSP Settings extras make it
        // start on the Work profile tab and scroll to + highlight the
        // "Remove work profile" preference. Settings apps that do not know them
        // ignore them, so the plain accounts screen and Settings root stay as
        // fallbacks.
        Bundle args = new Bundle();
        args.putString(SettingsLinks.EXTRA_FRAGMENT_ARG_KEY, SettingsLinks.KEY_REMOVE_PROFILE);
        args.putInt(SettingsLinks.EXTRA_SHOW_FRAGMENT_TAB, SettingsLinks.WORK_PROFILE_TAB);
        Intent accountsWithHighlight = new Intent(Settings.ACTION_SYNC_SETTINGS);
        accountsWithHighlight.putExtra(SettingsLinks.EXTRA_SHOW_FRAGMENT_ARGUMENTS, args);

        Intent[] candidates = new Intent[]{
                accountsWithHighlight,
                new Intent(Settings.ACTION_SYNC_SETTINGS),
                new Intent(Settings.ACTION_SETTINGS)
        };
        for (Intent intent : candidates) {
            try {
                startActivity(intent);
                return true;
            } catch (RuntimeException ignored) {
                // Try the next settings screen.
            }
        }
        Toast.makeText(this, R.string.wizard_open_settings_failed, Toast.LENGTH_LONG).show();
        return false;
    }

    private void setupProfileCb(Boolean result) {
        if (result) {
            if (Utility.isWorkProfileAvailable(this)) {
                // On Oreo and later versions, since we make use of the activity intent
                // ACTION_PROVISIONING_SUCCESSFUL, the provisioning UI will not finish
                // until that activity returns. In this case, there is really no need for us
                // to do anything else here (and this callback may not even be called because
                // the activity will likely be already finished by this point).
                // There is no need for more action
                finishWithResult(true);
                return;
            }

            // Provisioning finished, but we still need to tell the user
            // to click on the notification to bring up Shelter inside the
            // profile. Otherwise, the setup will not be complete
            mStorage.setBoolean(LocalStorageManager.PREF_IS_SETTING_UP, true);
            switchToFragment(new ActionRequiredFragment(), false);
        } else {
            switchToFragment(new FailedFragment(), false);
        }
    }

    public static class SetupWizardContract extends ActivityResultContract<Void, Boolean> {
        @NonNull
        @Override
        public Intent createIntent(@NonNull Context context, Void input) {
            return new Intent(context, SetupWizardActivity.class);
        }

        @Override
        public Boolean parseResult(int resultCode, @Nullable Intent intent) {
            return resultCode == RESULT_OK;
        }
    }

    public static class ResumeSetupContract extends ActivityResultContract<Void, Boolean> {
        @NonNull
        @Override
        public Intent createIntent(@NonNull Context context, Void input) {
            Intent intent = new Intent(context, SetupWizardActivity.class);
            intent.setAction(ACTION_RESUME_SETUP);
            return intent;
        }

        @Override
        public Boolean parseResult(int resultCode, @Nullable Intent intent) {
            return resultCode == RESULT_OK;
        }
    }

    private static class ProfileProvisionContract extends ActivityResultContract<String, Boolean> {
        @NonNull
        @Override
        public Intent createIntent(@NonNull Context context, String authKey) {
            ComponentName admin = new ComponentName(context.getApplicationContext(), ShelterDeviceAdminReceiver.class);
            Intent intent = new Intent(DevicePolicyManager.ACTION_PROVISION_MANAGED_PROFILE);
            intent.putExtra(DevicePolicyManager.EXTRA_PROVISIONING_SKIP_ENCRYPTION, true);
            intent.putExtra(DevicePolicyManager.EXTRA_PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME, admin);
            if (authKey != null) {
                PersistableBundle adminExtras = new PersistableBundle();
                adminExtras.putString(AuthenticationUtility.EXTRA_AUTH_KEY, authKey);
                intent.putExtra(DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE, adminExtras);
            }
            return intent;
        }

        @Override
        public Boolean parseResult(int resultCode, @Nullable Intent intent) {
            return resultCode == RESULT_OK;
        }
    }

    // ==== SetupWizard steps ====
    private static abstract class BaseWizardFragment extends Fragment {
        protected SetupWizardActivity mActivity = null;
        private boolean mActionHandled = false;
        private ImageView mLogo = null;
        private TextView mTitle = null;
        private TextView mText = null;
        private View mBullets = null;
        private TextView[] mBulletViews = null;
        private CircularProgressIndicator mSpinner = null;
        private View mFooter = null;
        private MaterialButton mBack = null;
        private MaterialButton mNext = null;
        private View mFailedFooter = null;
        private MaterialButton mFailedPrimary = null;
        private MaterialButton mFailedSecondary = null;
        private MaterialButton mFailedExit = null;

        public void onNavigateBack() {
            // For sub-classes to implement
        }

        public void onNavigateNext() {
            // For sub-classes to implement
        }

        public void onNavigateSecondary() {
            // For sub-classes to implement
        }

        @Override
        public void onAttach(@NonNull Context context) {
            super.onAttach(context);
            mActivity = getActivity() instanceof SetupWizardActivity ? (SetupWizardActivity) getActivity() : null;
        }

        @Override
        public void onDetach() {
            super.onDetach();
            mActivity = null;
        }

        @Nullable
        @Override
        public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
            View view = inflater.inflate(R.layout.fragment_setup_wizard, container, false);
            mLogo = view.findViewById(R.id.wizard_logo);
            mTitle = view.findViewById(R.id.wizard_title);
            mText = view.findViewById(R.id.wizard_text);
            mBullets = view.findViewById(R.id.wizard_bullets);
            mBulletViews = new TextView[]{
                    view.findViewById(R.id.wizard_bullet_1),
                    view.findViewById(R.id.wizard_bullet_2),
                    view.findViewById(R.id.wizard_bullet_3)
            };
            mSpinner = view.findViewById(R.id.wizard_spinner);
            mFooter = view.findViewById(R.id.wizard_footer);
            mBack = view.findViewById(R.id.wizard_back);
            mNext = view.findViewById(R.id.wizard_next);
            mFailedFooter = view.findViewById(R.id.wizard_failed_footer);
            mFailedPrimary = view.findViewById(R.id.wizard_failed_primary);
            mFailedSecondary = view.findViewById(R.id.wizard_failed_secondary);
            mFailedExit = view.findViewById(R.id.wizard_failed_exit);

            mBack.setOnClickListener(v -> {
                if (mActionHandled || !isAdded() || mActivity == null) return;
                mActionHandled = true;
                onNavigateBack();
            });
            mNext.setOnClickListener(v -> {
                if (mActionHandled || !isAdded() || mActivity == null) return;
                mActionHandled = true;
                onNavigateNext();
            });
            mFailedPrimary.setOnClickListener(v -> {
                if (mActionHandled || !isAdded() || mActivity == null) return;
                mActionHandled = true;
                onNavigateNext();
            });
            mFailedSecondary.setOnClickListener(v -> {
                if (mActionHandled || !isAdded() || mActivity == null) return;
                mActionHandled = true;
                onNavigateSecondary();
            });
            mFailedExit.setOnClickListener(v -> {
                if (mActionHandled || !isAdded() || mActivity == null) return;
                mActionHandled = true;
                onNavigateBack();
            });
            return view;
        }

        @Override
        public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
            super.onViewCreated(view, savedInstanceState);
            ViewCompat.setOnApplyWindowInsetsListener(view.findViewById(R.id.wizard_root), (v, windowInsets) -> {
                Insets insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars());
                v.setPadding(0, insets.top, 0, insets.bottom);
                return WindowInsetsCompat.CONSUMED;
            });
            configure();
        }

        protected abstract void configure();

        protected void showLogo(boolean shown) {
            mLogo.setVisibility(shown ? View.VISIBLE : View.GONE);
        }

        protected void setContent(int titleRes, int bodyRes) {
            mTitle.setText(titleRes);
            if (bodyRes == 0) {
                mText.setVisibility(View.GONE);
            } else {
                mText.setVisibility(View.VISIBLE);
                mText.setText(bodyRes);
            }
        }

        protected void setBullets(int[] bulletRes) {
            if (bulletRes == null || bulletRes.length == 0) {
                mBullets.setVisibility(View.GONE);
                return;
            }
            mBullets.setVisibility(View.VISIBLE);
            for (int i = 0; i < mBulletViews.length; i++) {
                if (i < bulletRes.length) {
                    mBulletViews[i].setVisibility(View.VISIBLE);
                    mBulletViews[i].setText(bulletRes[i]);
                } else {
                    mBulletViews[i].setVisibility(View.GONE);
                }
            }
        }

        protected void showSpinner(boolean shown) {
            mSpinner.setVisibility(shown ? View.VISIBLE : View.GONE);
        }

        protected void showFooter(boolean showBack, boolean showNext) {
            mFooter.setVisibility(showNext || showBack ? View.VISIBLE : View.GONE);
            mBack.setVisibility(showBack ? View.VISIBLE : View.GONE);
            mNext.setVisibility(showNext ? View.VISIBLE : View.GONE);
        }

        protected void showFailureFooter(boolean shown) {
            mFailedFooter.setVisibility(shown ? View.VISIBLE : View.GONE);
        }

        protected void setFailureTexts(int primaryRes, int secondaryRes) {
            mFailedPrimary.setText(primaryRes);
            mFailedSecondary.setText(secondaryRes);
        }

        protected void setNextText(int resId) {
            mNext.setText(resId);
        }

        protected void resetAction() {
            mActionHandled = false;
        }
    }

    private static abstract class StepWizardFragment extends BaseWizardFragment {
        protected abstract int getTitleRes();

        protected abstract int getBodyRes();

        protected abstract int[] getBulletRes();

        protected abstract boolean showBack();

        @Override
        protected void configure() {
            showLogo(true);
            setContent(getTitleRes(), getBodyRes());
            setBullets(getBulletRes());
            showSpinner(false);
            showFooter(showBack(), true);
            setNextText(R.string.wizard_set_up);
        }
    }

    public static class WelcomeFragment extends StepWizardFragment {
        @Override
        protected int getTitleRes() {
            return R.string.wizard_welcome_title;
        }

        @Override
        protected int getBodyRes() {
            return R.string.wizard_welcome_body;
        }

        @Override
        protected int[] getBulletRes() {
            return new int[]{
                    R.string.wizard_bullet_welcome_1,
                    R.string.wizard_bullet_welcome_2,
                    R.string.wizard_bullet_welcome_3
            };
        }

        @Override
        protected boolean showBack() {
            return false;
        }

        @Override
        public void onNavigateNext() {
            if (mActivity == null) return;
            mActivity.switchToFragment(new GoodToKnowFragment(), false);
        }
    }

    public static class GoodToKnowFragment extends StepWizardFragment {
        @Override
        protected int getTitleRes() {
            return R.string.wizard_good_to_know_title;
        }

        @Override
        protected int getBodyRes() {
            return 0;
        }

        @Override
        protected int[] getBulletRes() {
            return new int[]{
                    R.string.wizard_bullet_good_1,
                    R.string.wizard_bullet_good_2,
                    R.string.wizard_bullet_good_3
            };
        }

        @Override
        protected boolean showBack() {
            return true;
        }

        @Override
        public void onNavigateBack() {
            if (mActivity == null) return;
            mActivity.switchToFragment(new WelcomeFragment(), true);
        }

        @Override
        public void onNavigateNext() {
            if (mActivity == null) return;
            mActivity.retrySetup();
        }
    }

    public static class PleaseWaitFragment extends BaseWizardFragment {
        @Override
        protected void configure() {
            showLogo(false);
            setContent(R.string.wizard_please_wait_title, R.string.wizard_please_wait_body);
            setBullets(null);
            showSpinner(true);
            showFooter(false, false);
        }
    }

    public static class ActionRequiredFragment extends BaseWizardFragment {
        @Override
        protected void configure() {
            showLogo(false);
            setContent(R.string.wizard_action_required_title, R.string.wizard_action_required_body);
            setBullets(null);
            showSpinner(true);
            showFooter(false, false);
        }
    }

    public static class FailedFragment extends BaseWizardFragment {
        private int mMode = SetupFailureMode.RETRY;

        @Override
        protected void configure() {
            showLogo(false);
            setBullets(null);
            showSpinner(false);
            if (mActivity == null) return;

            mMode = SetupFailureMode.choose(
                    mActivity.hasExistingProfile(), mActivity.isProvisioningAllowedNow());
            if (mMode == SetupFailureMode.OPEN_SETTINGS_WITH_PROFILE) {
                setContent(R.string.wizard_failed_title, R.string.wizard_failed_old_profile_body);
            } else if (mMode == SetupFailureMode.OPEN_SETTINGS_GENERIC) {
                setContent(R.string.wizard_failed_title, R.string.wizard_failed_body);
            } else {
                setContent(R.string.wizard_failed_title, R.string.wizard_failed_retry_body);
            }
            showFooter(false, false);
            showFailureFooter(true);
            if (SetupFailureMode.primaryOpensSettings(mMode)) {
                setFailureTexts(R.string.wizard_open_settings, R.string.wizard_try_again);
            } else {
                setFailureTexts(R.string.wizard_try_again, R.string.wizard_open_settings);
            }
        }

        @Override
        public void onResume() {
            super.onResume();
            resetAction();
            if (isAdded() && mActivity != null) {
                configure();
            }
        }

        @Override
        public void onNavigateBack() {
            if (mActivity == null) return;
            mActivity.finishWithResult(false);
        }

        @Override
        public void onNavigateNext() {
            if (mActivity == null) return;
            if (SetupFailureMode.primaryOpensSettings(mMode)) {
                if (!mActivity.openWorkProfileSettings()) {
                    resetAction();
                }
            } else {
                mActivity.retrySetup();
            }
        }

        @Override
        public void onNavigateSecondary() {
            if (mActivity == null) return;
            if (SetupFailureMode.primaryOpensSettings(mMode)) {
                mActivity.retrySetup();
            } else if (!mActivity.openWorkProfileSettings()) {
                resetAction();
            }
        }
    }
}
