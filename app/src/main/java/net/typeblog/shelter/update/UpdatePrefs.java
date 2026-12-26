package net.typeblog.shelter.update;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Small local bookkeeping for one update cycle. Not user-visible settings; it
 * only lets the next launch know that an install succeeded.
 */
final class UpdatePrefs {
    private static final String FILE = "twospace-update";
    private static final String PENDING_INSTALL_VERSION = "pendingInstallVersion";

    private UpdatePrefs() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    static int pendingVersion(Context context) {
        try {
            return prefs(context).getInt(PENDING_INSTALL_VERSION, 0);
        } catch (RuntimeException e) {
            return 0;
        }
    }

    /** Committed synchronously: the app process may be replaced right after. */
    static void markPending(Context context, int versionCode) {
        try {
            prefs(context).edit().putInt(PENDING_INSTALL_VERSION, versionCode).commit();
        } catch (RuntimeException ignored) {
            // best effort
        }
    }

    static void clearPending(Context context) {
        try {
            prefs(context).edit().remove(PENDING_INSTALL_VERSION).apply();
        } catch (RuntimeException ignored) {
            // best effort
        }
    }
}
