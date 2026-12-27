package net.typeblog.shelter.ui;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * Locks the AOSP Settings extra names/values used to land on the Work profile
 * tab with "Remove work profile" highlighted. A typo here would silently send
 * the user to the plain accounts screen instead.
 */
public class SettingsLinksTest {
    @Test
    public void fragmentArgumentsExtraMatchesAospSettingsActivity() {
        assertEquals(":settings:show_fragment_args",
                SettingsLinks.EXTRA_SHOW_FRAGMENT_ARGUMENTS);
    }

    @Test
    public void highlightKeyExtraMatchesAospSettingsActivity() {
        assertEquals(":settings:fragment_args_key", SettingsLinks.EXTRA_FRAGMENT_ARG_KEY);
    }

    @Test
    public void fragmentTabExtraMatchesAospSettingsActivity() {
        assertEquals(":settings:show_fragment_tab", SettingsLinks.EXTRA_SHOW_FRAGMENT_TAB);
    }

    @Test
    public void removeProfilePreferenceKeyMatchesAospAccounts() {
        assertEquals("remove_profile", SettingsLinks.KEY_REMOVE_PROFILE);
    }

    @Test
    public void workProfileTabMatchesAospProfileSelectFragment() {
        assertEquals(1, SettingsLinks.WORK_PROFILE_TAB);
    }
}
