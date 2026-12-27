package net.typeblog.shelter.services;

import android.app.Service;
import android.content.Intent;
import android.os.Bundle;
import android.os.IBinder;

import androidx.annotation.Nullable;

import net.typeblog.shelter.util.Utility;

// KillerService is a dirty fix to the fact that
// Activities cannot receive any event about their
// removal from recent tasks.
// Since we need to kill the process inside work profile
// when the app is closed by any means, we have to ensure
// its being killed in every possible circumstance.
//
// Cleanup only happens when the task is removed (recents swipe)
// or when this service/activity is destroyed. Do NOT kill on
// onTrimMemory(TRIM_MEMORY_BACKGROUND): opening the system file
// picker, package installer or Settings puts TwoSpace in the
// background, and killing services there closes the app and drops
// the activity result when the user comes back.
public class KillerService extends Service {
    private IShelterService mServiceMain = null;
    private IShelterService mServiceWork = null;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Bundle extras = intent != null ? intent.getBundleExtra("extra") : null;
        if (extras == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        mServiceMain = IShelterService.Stub.asInterface(extras.getBinder("main"));
        mServiceWork = IShelterService.Stub.asInterface(extras.getBinder("work"));
        return START_REDELIVER_INTENT;
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        killEverything();
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
        killEverything();
    }

    private void killEverything() {
        Utility.killShelterServices(mServiceMain, mServiceWork);
        // Kill this service itself
        stopSelf();
    }
}
