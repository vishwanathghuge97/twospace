package net.typeblog.shelter.services;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.app.admin.DevicePolicyManager;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.IBinder;
import android.widget.Toast;

import androidx.annotation.Nullable;

import net.typeblog.shelter.R;
import net.typeblog.shelter.receivers.ShelterDeviceAdminReceiver;
import net.typeblog.shelter.util.SettingsManager;
import net.typeblog.shelter.util.Utility;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

// This service simply registers a screen-off listener that will be called
// when the user locks the screen. When this happens, this service
// will freeze all the apps that the user launched through Unfreeze & Launch
// during the last session.
public class FreezeService extends Service {
    // Local action sent by the foreground notification's "Pause now" button.
    // The service is not exported, so only our own PendingIntent can trigger it.
    public static final String ACTION_FREEZE_ALL_NOW =
            "net.typeblog.shelter.action.FREEZE_ALL_NOW";

    // Use a static variable and static methods to store the current list to be frozen
    // We don't need to run this service in another process, so the static context should
    // be sufficient for this. DummyActivity will use these static methods to add more apps
    // to the list
    private static List<String> sAppToFreeze = new ArrayList<>();
    public static synchronized void registerAppToFreeze(String app) {
        if (!sAppToFreeze.contains(app)) {
            sAppToFreeze.add(app);
        }
    }

    public static synchronized boolean hasPendingAppToFreeze() {
        return sAppToFreeze.size() > 0;
    }

    public static synchronized void clearPendingApps() {
        sAppToFreeze.clear();
    }

    // An app being inactive for this amount of time will be frozen
    private static final long APP_INACTIVE_TIMEOUT = 1000;

    // Notification ID
    private static final int NOTIFICATION_ID = 0xe49c0;

    private boolean mUnlockReceiverRegistered = false;

    // The actual receiver of the screen-off event
    private BroadcastReceiver mLockReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            // Save usage statistics right now!
            // We need to use the statics at this moment
            // for "skipping foreground apps"
            // No app is foreground after the screen is locked.
            mScreenLockTime = new Date().getTime();
            if (SettingsManager.getInstance().getSkipForegroundEnabled() &&
                    Utility.checkUsageStatsPermission(FreezeService.this)) {
                UsageStatsManager usm = getSystemService(UsageStatsManager.class);
                mUsageStats = usm.queryAndAggregateUsageStats(mScreenLockTime - APP_INACTIVE_TIMEOUT, mScreenLockTime);
            }

            // Delay the work so that it can be canceled if the screen
            // gets unlocked before the delay passes
            mAlarmManager.set(AlarmManager.RTC_WAKEUP,
                    System.currentTimeMillis() + ((long) SettingsManager.getInstance().getAutoFreezeDelay()) * 1000,
                    null, mFreezeWork, null);
            if (!mUnlockReceiverRegistered) {
                registerReceiver(mUnlockReceiver, new IntentFilter(Intent.ACTION_SCREEN_ON));
                mUnlockReceiverRegistered = true;
            }
        }
    };

    // The receiver of the screen-on event
    // Cancels the freeze job if the designated delay has not passed
    private BroadcastReceiver mUnlockReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            mAlarmManager.cancel(mFreezeWork);
        }
    };

    // Usage statistics when the screen was locked
    // We keep it here since we need the data AT THE MOMENT when screen gets locked
    // If we don't have the permission to use UsageStats
    // or "do not freeze foreground apps" is not enabled,
    // then we won't need any usage stats, so we just keep
    // it empty in those cases
    private Map<String, UsageStats> mUsageStats = new HashMap<>();
    private long mScreenLockTime = -1;

    // Delayed work
    private AlarmManager mAlarmManager;

    private AlarmManager.OnAlarmListener mFreezeWork = () -> {
        synchronized (FreezeService.class) {
            // Cancel the unlock receiver first - the delay has passed if this work is executed
            cancelPendingFreeze();
            freezePendingApps(true);
            stopSelf();
        }
    };

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_FREEZE_ALL_NOW.equals(intent.getAction())) {
            synchronized (FreezeService.class) {
                cancelPendingFreeze();
                freezePendingApps(false);
                Toast.makeText(getApplicationContext(), R.string.freeze_all_success, Toast.LENGTH_SHORT).show();
                stopSelf();
            }
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        mAlarmManager = getSystemService(AlarmManager.class);
        // This is the only thing that we do
        registerReceiver(mLockReceiver, new IntentFilter(Intent.ACTION_SCREEN_OFF));
        // Use foreground notification to keep this service alive until screen is locked
        setForeground();
    }

    @Override
    public void onDestroy() {
        cancelPendingFreeze();
        // Pending apps belong to this service instance. Do not keep a stale
        // list that a later service instance would freeze after auto-pause
        // was turned off or the service was stopped.
        clearPendingApps();
        try {
            unregisterReceiver(mLockReceiver);
        } catch (IllegalArgumentException ignored) {
            // Already unregistered
        }
        super.onDestroy();
    }

    private void cancelPendingFreeze() {
        if (mAlarmManager != null) {
            mAlarmManager.cancel(mFreezeWork);
        }
        if (mUnlockReceiverRegistered) {
            try {
                unregisterReceiver(mUnlockReceiver);
            } catch (IllegalArgumentException ignored) {
                // Already unregistered
            }
            mUnlockReceiverRegistered = false;
        }
    }

    private void freezePendingApps(boolean applyForegroundSkip) {
        synchronized (FreezeService.class) {
            if (sAppToFreeze.isEmpty()) return;
            DevicePolicyManager dpm = getSystemService(DevicePolicyManager.class);
            ComponentName adminComponent = new ComponentName(FreezeService.this, ShelterDeviceAdminReceiver.class);
            for (String app : sAppToFreeze) {
                boolean shouldFreeze = true;
                if (applyForegroundSkip) {
                    UsageStats stats = mUsageStats.get(app);
                    if (stats != null && mScreenLockTime - stats.getLastTimeUsed() <= APP_INACTIVE_TIMEOUT &&
                            stats.getTotalTimeInForeground() >= APP_INACTIVE_TIMEOUT) {
                        // Don't freeze foreground apps if requested
                        shouldFreeze = false;
                    }
                }

                if (shouldFreeze) {
                    try {
                        dpm.setApplicationHidden(adminComponent, app, true);
                    } catch (RuntimeException ignored) {
                        // One app failing must not stop the rest from pausing
                    }
                }
            }
            sAppToFreeze.clear();
        }
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void setForeground() {
        Notification notification = Utility.buildNotification(this,
                getString(R.string.service_auto_freeze_title),
                getString(R.string.service_auto_freeze_title),
                getString(R.string.service_auto_freeze_desc),
                R.drawable.ic_lock_open_white_24dp
        );

        // Add a quick action to pause all applications in list right now.
        // This stays inside the work profile: the service freezes the pending
        // apps directly instead of bouncing through DummyActivity.
        Intent intentFreeze = new Intent(this, FreezeService.class);
        intentFreeze.setAction(ACTION_FREEZE_ALL_NOW);
        PendingIntent pendingFreeze = PendingIntent.getService(this, 0, intentFreeze,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        notification.actions = new Notification.Action[] {
                new Notification.Action.Builder(
                        null, getString(R.string.service_auto_freeze_now), pendingFreeze
                ).build()
        };

        // Show the notification and begin foreground operation
        startForeground(NOTIFICATION_ID, notification);
    }
}
