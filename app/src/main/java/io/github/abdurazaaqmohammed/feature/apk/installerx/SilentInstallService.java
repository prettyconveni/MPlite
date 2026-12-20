// SPDX-License-Identifier: GPL-3.0-only
package io.github.abdurazaaqmohammed.feature.apk.installerx;

import android.app.Notification;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import android.os.PowerManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import java.util.concurrent.atomic.AtomicInteger;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.util.misc.ForegroundServices;

/**
 * Keeps the process alive with a {@code dataSync} foreground service and a short
 * partial WakeLock while a silent background APK install runs after the host
 * Activity has returned to the caller app.
 */
public final class SilentInstallService extends Service {

    private static final int FOREGROUND_ID = 41999;
    private static final String EXTRA_LABEL = "extra_label";
    private static final AtomicInteger ACTIVE_JOBS = new AtomicInteger(0);

    @Nullable
    private PowerManager.WakeLock wakeLock;

    public static void acquire(@NonNull Context context, @NonNull String label) {
        ACTIVE_JOBS.incrementAndGet();
        Context appCtx = context.getApplicationContext();
        Intent intent = new Intent(appCtx, SilentInstallService.class);
        intent.putExtra(EXTRA_LABEL, label);
        try {
            ContextCompat.startForegroundService(appCtx, intent);
        } catch (Throwable ignored) {
        }
    }

    public static void release(@NonNull Context context) {
        int remaining = ACTIVE_JOBS.updateAndGet(cur -> Math.max(0, cur - 1));
        if (remaining == 0) {
            Context appCtx = context.getApplicationContext();
            try {
                appCtx.stopService(new Intent(appCtx, SilentInstallService.class));
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
        SilentBackgroundInstaller.ensureChannels(this);
        String label = intent != null ? intent.getStringExtra(EXTRA_LABEL) : null;
        if (label == null || label.trim().isEmpty()) {
            label = getString(R.string.installerx_silent_channel_name);
        }
        Notification notification = new NotificationCompat.Builder(this, SilentBackgroundInstaller.CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_package)
                .setContentTitle(getString(R.string.installerx_silent_channel_name))
                .setContentText(getString(R.string.installerx_silent_started, label))
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .build();
        ForegroundServices.start(this, FOREGROUND_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);

        if (wakeLock == null) {
            PowerManager power = getSystemService(PowerManager.class);
            if (power != null) {
                wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, getPackageName() + ":silent-install");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire(10L * 60 * 1000L);
            }
        }
        if (ACTIVE_JOBS.get() <= 0) {
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onTimeout(int startId, int foregroundServiceType) {
        stopSelf();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
        super.onDestroy();
    }
}
