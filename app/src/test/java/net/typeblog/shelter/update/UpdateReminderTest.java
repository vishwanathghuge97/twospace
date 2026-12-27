package net.typeblog.shelter.update;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.SharedPreferences;

import org.junit.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Locks the post-update "turn off install access" reminder rules borrowed from
 * callApp: only after an install really became this build, only while the
 * permission is still on, and "Not now" only snoozes for three days instead of
 * forgetting the ask forever. A new update cycle must clear the old snooze.
 */
public class UpdateReminderTest {
    private static final int VERSION = 607;

    @Test
    public void noPendingInstallShowsNothing() {
        assertFalse(UpdateReminder.shouldRemind(0, VERSION, true, 1000L, 0L));
        assertFalse(UpdateReminder.shouldRemind(-5, VERSION, true, 1000L, 0L));
    }

    @Test
    public void pendingAheadOfRunningBuildShowsNothing() {
        // A still-confirming install leaves the pending version one ahead of
        // the old build; nothing should be asked until the new build runs.
        assertFalse(UpdateReminder.shouldRemind(VERSION + 1, VERSION, true, 1000L, 0L));
    }

    @Test
    public void pendingAtOrBelowRunningBuildRemindsWhileAccessIsOn() {
        assertTrue(UpdateReminder.shouldRemind(VERSION, VERSION, true, 1000L, 0L));
        assertTrue(UpdateReminder.shouldRemind(VERSION - 1, VERSION, true, 1000L, 0L));
    }

    @Test
    public void reminderHiddenWhenInstallAccessIsAlreadyOff() {
        assertFalse(UpdateReminder.shouldRemind(VERSION, VERSION, false, 1000L, 0L));
    }

    @Test
    public void snoozeSuppressesReminderUntilItExpires() {
        long now = 10_000L;
        long until = UpdateReminder.snoozeUntil(now);
        assertFalse(UpdateReminder.shouldRemind(VERSION, VERSION, true, now, until));
        assertFalse(UpdateReminder.shouldRemind(VERSION, VERSION, true, until - 1, until));
        assertTrue(UpdateReminder.shouldRemind(VERSION, VERSION, true, until, until));
        assertTrue(UpdateReminder.shouldRemind(VERSION, VERSION, true, until + 1, until));
    }

    @Test
    public void snoozeIsThreeDaysNotForever() {
        long now = 1_700_000_000_000L;
        assertEquals(3L * 24 * 60 * 60 * 1000, UpdateReminder.snoozeUntil(now) - now);
    }

    @Test
    public void markPendingStartsFreshCycleAndClearsOldSnooze() {
        FakePrefs prefs = new FakePrefs();
        UpdatePrefs.snoozePermissionPrompt(prefs, 12345L);
        assertEquals(12345L, UpdatePrefs.permissionSnoozeUntil(prefs));

        UpdatePrefs.markPending(prefs, VERSION);

        assertEquals(VERSION, UpdatePrefs.pendingVersion(prefs));
        assertEquals(0L, UpdatePrefs.permissionSnoozeUntil(prefs));
    }

    @Test
    public void clearPendingRemovesMarkerAndSnooze() {
        FakePrefs prefs = new FakePrefs();
        UpdatePrefs.markPending(prefs, VERSION);
        UpdatePrefs.snoozePermissionPrompt(prefs, 999L);

        UpdatePrefs.clearPending(prefs);

        assertEquals(0, UpdatePrefs.pendingVersion(prefs));
        assertEquals(0L, UpdatePrefs.permissionSnoozeUntil(prefs));
    }

    @Test
    public void snoozeRoundTripsAndDefaultsToZero() {
        FakePrefs prefs = new FakePrefs();
        assertEquals(0L, UpdatePrefs.permissionSnoozeUntil(prefs));
        assertEquals(0, UpdatePrefs.pendingVersion(prefs));
        UpdatePrefs.snoozePermissionPrompt(prefs, 555L);
        assertEquals(555L, UpdatePrefs.permissionSnoozeUntil(prefs));
    }

    /** Minimal in-memory SharedPreferences for the bookkeeping tests. */
    private static final class FakePrefs implements SharedPreferences {
        private final Map<String, Object> values = new HashMap<>();

        @Override
        public Map<String, ?> getAll() {
            return new HashMap<>(values);
        }

        @Override
        public String getString(String key, String defValue) {
            Object v = values.get(key);
            return v instanceof String ? (String) v : defValue;
        }

        @Override
        @SuppressWarnings("unchecked")
        public Set<String> getStringSet(String key, Set<String> defValues) {
            Object v = values.get(key);
            return v instanceof Set ? new HashSet<>((Set<String>) v) : defValues;
        }

        @Override
        public int getInt(String key, int defValue) {
            Object v = values.get(key);
            return v instanceof Integer ? (Integer) v : defValue;
        }

        @Override
        public long getLong(String key, long defValue) {
            Object v = values.get(key);
            return v instanceof Long ? (Long) v : defValue;
        }

        @Override
        public float getFloat(String key, float defValue) {
            Object v = values.get(key);
            return v instanceof Float ? (Float) v : defValue;
        }

        @Override
        public boolean getBoolean(String key, boolean defValue) {
            Object v = values.get(key);
            return v instanceof Boolean ? (Boolean) v : defValue;
        }

        @Override
        public boolean contains(String key) {
            return values.containsKey(key);
        }

        @Override
        public Editor edit() {
            return new FakeEditor(values);
        }

        @Override
        public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {
        }

        @Override
        public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {
        }
    }

    private static final class FakeEditor implements SharedPreferences.Editor {
        private final Map<String, Object> values;
        private final Map<String, Object> pending = new HashMap<>();
        private final Set<String> removed = new HashSet<>();
        private boolean cleared;

        FakeEditor(Map<String, Object> values) {
            this.values = values;
        }

        @Override
        public SharedPreferences.Editor putString(String key, String value) {
            pending.put(key, value);
            return this;
        }

        @Override
        public SharedPreferences.Editor putStringSet(String key, Set<String> value) {
            pending.put(key, value == null ? null : new HashSet<>(value));
            return this;
        }

        @Override
        public SharedPreferences.Editor putInt(String key, int value) {
            pending.put(key, value);
            return this;
        }

        @Override
        public SharedPreferences.Editor putLong(String key, long value) {
            pending.put(key, value);
            return this;
        }

        @Override
        public SharedPreferences.Editor putFloat(String key, float value) {
            pending.put(key, value);
            return this;
        }

        @Override
        public SharedPreferences.Editor putBoolean(String key, boolean value) {
            pending.put(key, value);
            return this;
        }

        @Override
        public SharedPreferences.Editor remove(String key) {
            removed.add(key);
            pending.remove(key);
            return this;
        }

        @Override
        public SharedPreferences.Editor clear() {
            cleared = true;
            pending.clear();
            removed.clear();
            return this;
        }

        @Override
        public boolean commit() {
            apply();
            return true;
        }

        @Override
        public void apply() {
            if (cleared) values.clear();
            for (String key : removed) values.remove(key);
            for (Map.Entry<String, Object> entry : pending.entrySet()) {
                if (entry.getValue() == null) values.remove(entry.getKey());
                else values.put(entry.getKey(), entry.getValue());
            }
            pending.clear();
            removed.clear();
            cleared = false;
        }
    }
}
