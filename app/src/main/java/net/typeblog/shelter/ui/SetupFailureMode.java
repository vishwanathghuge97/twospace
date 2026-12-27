package net.typeblog.shelter.ui;

/**
 * Recovery modes for the setup failure screen.
 */
final class SetupFailureMode {
    static final int RETRY = 0;
    static final int OPEN_SETTINGS_WITH_PROFILE = 1;
    static final int OPEN_SETTINGS_GENERIC = 2;

    private SetupFailureMode() {
    }

    static int choose(boolean hasExistingProfile, boolean provisioningAllowed) {
        if (hasExistingProfile) return OPEN_SETTINGS_WITH_PROFILE;
        if (!provisioningAllowed) return OPEN_SETTINGS_GENERIC;
        return RETRY;
    }

    static boolean primaryOpensSettings(int mode) {
        return mode != RETRY;
    }
}
