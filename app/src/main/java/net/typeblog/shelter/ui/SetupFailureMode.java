package net.typeblog.shelter.ui;

/**
 * Recovery actions for the setup failure screen.
 */
final class SetupFailureMode {
    static final int EXIT = 0;
    static final int OPEN_SETTINGS = 1;
    static final int RETRY = 2;

    private SetupFailureMode() {
    }

    static int choose(boolean hasExistingProfile, boolean provisioningAllowed) {
        if (provisioningAllowed) return RETRY;
        if (hasExistingProfile) return OPEN_SETTINGS;
        return EXIT;
    }
}
