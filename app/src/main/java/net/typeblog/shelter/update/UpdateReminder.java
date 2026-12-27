package net.typeblog.shelter.update;

import android.content.Context;
import android.os.Build;

import net.typeblog.shelter.BuildConfig;

/**
 * Post-update cleanup reminder.
 *
 * Android lets TwoSpace request "install unknown apps" while updating itself,
 * and that permission stays on afterwards. Keeping it on forever is a real
 * risk, so the first launch of a freshly updated build asks the user to turn it
 * off. "Not now" only snoozes the ask ({@link #SNOOZE_MS}); Settings -> About
 * keeps a visible row in the meantime, and turning the permission off clears
 * the reminder for good. A new update cycle always clears the old snooze.
 */
public final class UpdateReminder {
    /** How long "Not now" silences the post-update reminder (3 days). */
    static final long SNOOZE_MS = 3L * 24 * 60 * 60 * 1000;

    private UpdateReminder() {
    }

    /**
     * Pure decision, kept free of Android APIs so JVM tests can cover every
     * branch: the reminder is due only after the pending install actually
     * became this build (a cancelled or not-yet-installed update leaves the
     * pending version ahead of the running one), while the install permission
     * is still on, and once any snooze has expired.
     */
    static boolean shouldRemind(int pendingVersion, int currentVersionCode,
                                boolean installAccessOn, long nowMs, long snoozeUntilMs) {
        if (pendingVersion <= 0 || pendingVersion > currentVersionCode) return false;
        if (!installAccessOn) return false;
        return nowMs >= snoozeUntilMs;
    }

    static long snoozeUntil(long nowMs) {
        return nowMs + SNOOZE_MS;
    }

    /** True when the app was updated and install access is still on. */
    public static boolean isPostUpdateReminderDue(Context context) {
        int pending = UpdatePrefs.pendingVersion(context);
        if (pending <= 0) return false;
        if (pending > BuildConfig.VERSION_CODE) return false;
        // Before Android 8 there is no per-app "install unknown apps" switch
        // to turn back off; clear the marker and stay quiet.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            UpdatePrefs.clearPending(context);
            return false;
        }
        boolean installAccessOn = UpdateInstaller.canRequestPackageInstalls(context);
        boolean due = shouldRemind(pending, BuildConfig.VERSION_CODE, installAccessOn,
                System.currentTimeMillis(), UpdatePrefs.permissionSnoozeUntil(context));
        if (!installAccessOn) UpdatePrefs.clearPending(context);
        return due;
    }

    /** "Not now" / opening settings: ask again later instead of never. */
    public static void snooze(Context context) {
        UpdatePrefs.snoozePermissionPrompt(context, snoozeUntil(System.currentTimeMillis()));
    }

    /** The Settings row is shown only while the install permission is on. */
    public static boolean isInstallAccessOn(Context context) {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && UpdateInstaller.canRequestPackageInstalls(context);
    }

    /** Opens the per-app "install unknown apps" system screen. */
    public static boolean openInstallPermissionSettings(Context context) {
        return UpdateInstaller.openInstallPermissionSettings(context);
    }
}
