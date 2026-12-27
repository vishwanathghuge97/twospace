package net.typeblog.shelter.ui;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class SetupFailureModeTest {
    @Test
    public void existingProfileOffersSettings() {
        assertEquals(SetupFailureMode.OPEN_SETTINGS,
                SetupFailureMode.choose(true, false));
    }

    @Test
    public void allowedProvisioningWinsOverStaleProfileFlag() {
        assertEquals(SetupFailureMode.RETRY,
                SetupFailureMode.choose(true, true));
    }

    @Test
    public void allowedProvisioningOffersRetry() {
        assertEquals(SetupFailureMode.RETRY,
                SetupFailureMode.choose(false, true));
    }

    @Test
    public void blockedWithoutProfileOffersExit() {
        assertEquals(SetupFailureMode.EXIT,
                SetupFailureMode.choose(false, false));
    }
}
