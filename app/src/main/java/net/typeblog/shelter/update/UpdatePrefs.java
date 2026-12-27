package net.typeblog.shelter.update;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Small local bookkeeping for one update cycle. Not user-visible settings; it
 * only lets the next launch know that an install succeeded, and remembers when
 * the post-update "turn off install access" reminder may appear again.
 */
final class UpdatePrefs {
    private static final String FILE = "twospace-update";
    private static final String PENDING_INSTALL_VERSION = "pendingInstallVersion";
    private static final String INSTALL_PERMISSION_SNOOZE_UNTIL = "installPermissionSnoozeUntil";

    private UpdatePrefs() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    static int pendingVersion(Context context) {
        try {
            return pendingVersion(prefs(context));
        } catch (RuntimeException e) {
            return 0;
        }
    }

    static int pendingVersion(SharedPreferences prefs) {
        try {
            return prefs.getInt(PENDING_INSTALL_VERSION, 0);
        } catch (RuntimeException e) {
            return 0;
        }
    }

    /** Committed synchronously: the app process may be replaced right after. */
    static void markPending(Context context, int versionCode) {
        try {
            markPending(prefs(context), versionCode);
        } catch (RuntimeException ignored) {
            // best effort
        }
    }

    static void markPending(SharedPreferences prefs, int versionCode) {
        prefs.edit()
                .putInt(PENDING_INSTALL_VERSION, versionCode)
                // A new update cycle always gets its post-update prompt; an old
                // snooze must not suppress it.
                .remove(INSTALL_PERMISSION_SNOOZE_UNTIL)
                .commit();
    }

    static void clearPending(Context context) {
        try {
            clearPending(prefs(context));
        } catch (RuntimeException ignored) {
            // best effort
        }
    }

    static void clearPending(SharedPreferences prefs) {
        prefs.edit()
                .remove(PENDING_INSTALL_VERSION)
                .remove(INSTALL_PERMISSION_SNOOZE_UNTIL)
                .apply();
    }

    /**
     * When the "turn off install access" reminder may appear again. "Not now"
     * only snoozes; a permanent install permission should be asked about again
     * instead of silently kept forever.
     */
    static long permissionSnoozeUntil(Context context) {
        try {
            return permissionSnoozeUntil(prefs(context));
        } catch (RuntimeException e) {
            return 0L;
        }
    }

    static long permissionSnoozeUntil(SharedPreferences prefs) {
        try {
            return prefs.getLong(INSTALL_PERMISSION_SNOOZE_UNTIL, 0L);
        } catch (RuntimeException e) {
            return 0L;
        }
    }

    static void snoozePermissionPrompt(Context context, long untilMs) {
        try {
            snoozePermissionPrompt(prefs(context), untilMs);
        } catch (RuntimeException ignored) {
            // best effort
        }
    }

    static void snoozePermissionPrompt(SharedPreferences prefs, long untilMs) {
        prefs.edit().putLong(INSTALL_PERMISSION_SNOOZE_UNTIL, untilMs).apply();
    }
}
