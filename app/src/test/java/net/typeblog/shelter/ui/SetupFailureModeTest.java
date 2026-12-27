package net.typeblog.shelter.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SetupFailureModeTest {
    @Test
    public void existingProfileOffersSettings() {
        assertEquals(SetupFailureMode.OPEN_SETTINGS_WITH_PROFILE,
                SetupFailureMode.choose(true, false));
        assertTrue(SetupFailureMode.primaryOpensSettings(
                SetupFailureMode.choose(true, false)));
    }

    @Test
    public void existingProfileStillOffersSettingsIfProvisioningLooksAllowed() {
        assertEquals(SetupFailureMode.OPEN_SETTINGS_WITH_PROFILE,
                SetupFailureMode.choose(true, true));
    }

    @Test
    public void blockedWithoutDetectedProfileStillOffersSettings() {
        assertEquals(SetupFailureMode.OPEN_SETTINGS_GENERIC,
                SetupFailureMode.choose(false, false));
        assertTrue(SetupFailureMode.primaryOpensSettings(
                SetupFailureMode.choose(false, false)));
    }

    @Test
    public void allowedWithoutProfileOffersRetry() {
        assertEquals(SetupFailureMode.RETRY,
                SetupFailureMode.choose(false, true));
        assertFalse(SetupFailureMode.primaryOpensSettings(
                SetupFailureMode.choose(false, true)));
    }
}
