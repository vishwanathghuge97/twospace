package net.typeblog.shelter.ui;

/**
 * Keys from AOSP Settings that let a third-party app open the accounts screen
 * directly on the Work profile tab with "Remove work profile" highlighted.
 *
 * <p>Verified against AOSP android15-release / android16-release:
 * {@code SettingsActivity.EXTRA_SHOW_FRAGMENT_ARGUMENTS} (":settings:show_fragment_args"),
 * {@code SettingsActivity.EXTRA_FRAGMENT_ARG_KEY} (":settings:fragment_args_key"),
 * {@code SettingsActivity.EXTRA_SHOW_FRAGMENT_TAB} (":settings:show_fragment_tab"),
 * {@code ProfileSelectFragment.WORK_TAB} (1), and
 * {@code AccountPreferenceController.PREF_KEY_REMOVE_PROFILE} ("remove_profile").
 * Settings apps that do not recognise these extras ignore them.
 */
final class SettingsLinks {
    static final String EXTRA_SHOW_FRAGMENT_ARGUMENTS = ":settings:show_fragment_args";
    static final String EXTRA_FRAGMENT_ARG_KEY = ":settings:fragment_args_key";
    static final String EXTRA_SHOW_FRAGMENT_TAB = ":settings:show_fragment_tab";
    static final String KEY_REMOVE_PROFILE = "remove_profile";
    static final int WORK_PROFILE_TAB = 1;

    private SettingsLinks() {
    }
}
