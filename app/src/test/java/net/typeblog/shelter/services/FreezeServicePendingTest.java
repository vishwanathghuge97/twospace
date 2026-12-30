package net.typeblog.shelter.services;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

/**
 * Pending auto-pause apps live in a static list. Turning auto-pause off must
 * be able to drop that list so a later service instance cannot hide an app
 * the user no longer asked to pause.
 */
public class FreezeServicePendingTest {
    @After
    public void tearDown() {
        FreezeService.clearPendingApps();
    }

    @Test
    public void registeredAppsArePendingUntilCleared() {
        assertFalse(FreezeService.hasPendingAppToFreeze());

        FreezeService.registerAppToFreeze("com.example.pdf");
        FreezeService.registerAppToFreeze("com.example.pdf");
        assertTrue(FreezeService.hasPendingAppToFreeze());

        FreezeService.clearPendingApps();
        assertFalse(FreezeService.hasPendingAppToFreeze());
    }
}
