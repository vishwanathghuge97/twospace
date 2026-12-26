package net.typeblog.shelter.update;

import android.app.ActivityManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.os.Process;
import android.util.Log;
import android.widget.Toast;

import net.typeblog.shelter.R;

/**
 * Receives the result of the in-app install session.
 *
 * Android hands the session's confirmation screen back through this broadcast.
 * Launching it is what shows the normal "Update app?" dialog; everything else
 * (verification, signature check, the user's confirm tap) is still owned by
 * Android. A success replaces this process, so there is nothing to do here
 * except keep the post-update marker.
 *
 * The confirmation may only be launched straight from here while the app is in
 * the foreground (Android 14+ blocks background activity starts). If the user
 * has already left, a notification carries the same intent; tapping it is an
 * allowed way back into the confirmation screen.
 */
public class UpdateInstallReceiver extends BroadcastReceiver {
    public static final String ACTION_INSTALL_STATUS = "net.typeblog.shelter.action.INSTALL_STATUS";
    public static final String EXTRA_VERSION_CODE = "versionCode";

    private static final String TAG = "twospace-update";
    private static final String CHANNEL_ID = "ShelterService-Important";
    private static final int UPDATE_NOTIFICATION_ID = 2005;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION_INSTALL_STATUS.equals(intent.getAction())) return;

        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        String detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        int versionCode = intent.getIntExtra(EXTRA_VERSION_CODE, 0);

        if (status == PackageInstaller.STATUS_SUCCESS) {
            cancelConfirmation(context);
            if (versionCode > 0) UpdatePrefs.markPending(context, versionCode);
        } else if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class);
            } else {
                //noinspection deprecation
                confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            }
            if (confirm == null) {
                failed(context, status, detail);
                return;
            }
            confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            boolean launched = false;
            if (isAppForeground(context)) {
                try {
                    context.startActivity(confirm);
                    launched = true;
                } catch (RuntimeException ignored) {
                    // fall through to the notification
                }
            }
            if (launched) {
                cancelConfirmation(context);
            } else {
                showConfirmation(context, confirm);
            }
        } else {
            // A cancelled install also lands here; stay quiet for that case.
            cancelConfirmation(context);
            UpdatePrefs.clearPending(context);
            if (status != PackageInstaller.STATUS_FAILURE_ABORTED) {
                failed(context, status, detail);
            }
        }
    }

    private static boolean isAppForeground(Context context) {
        ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        if (am == null) return false;
        java.util.List<ActivityManager.RunningAppProcessInfo> processes = am.getRunningAppProcesses();
        if (processes == null) return false;
        for (ActivityManager.RunningAppProcessInfo info : processes) {
            if (info.pid == Process.myPid()) {
                return info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
                        || info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE;
            }
        }
        return false;
    }

    private static void showConfirmation(Context context, Intent confirm) {
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        PendingIntent open = PendingIntent.getActivity(context, 0, confirm,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel channel = new NotificationChannel(
                        CHANNEL_ID,
                        context.getString(R.string.notifications_important),
                        NotificationManager.IMPORTANCE_HIGH);
                nm.createNotificationChannel(channel);
            }
            builder = new Notification.Builder(context, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(context);
            builder.setPriority(Notification.PRIORITY_HIGH);
        }

        Notification notification = builder
                .setSmallIcon(R.drawable.ic_notification_white_24dp)
                .setContentTitle(context.getString(R.string.update_finish_title))
                .setContentText(context.getString(R.string.update_finish_body))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build();
        nm.notify(UPDATE_NOTIFICATION_ID, notification);
    }

    private static void cancelConfirmation(Context context) {
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(UPDATE_NOTIFICATION_ID);
    }

    private static void failed(Context context, int status, String detail) {
        cancelConfirmation(context);
        UpdatePrefs.clearPending(context);
        Log.w(TAG, "update install failed: status=" + status + " detail=" + detail);
        Toast.makeText(context, R.string.update_install_failed, Toast.LENGTH_LONG).show();
    }
}
