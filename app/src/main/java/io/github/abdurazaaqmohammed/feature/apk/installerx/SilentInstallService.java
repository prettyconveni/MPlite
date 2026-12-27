// SPDX-License-Identifier: GPL-3.0-only
package io.github.abdurazaaqmohammed.feature.apk.installerx;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.util.misc.ForegroundServices;

/**
 * Keeps the process alive with a {@code dataSync} foreground service and a short
 * partial WakeLock while a silent background APK install runs after the host
 * Activity has returned to the caller app.
 */
public final class SilentInstallService extends Service {

    static final int FOREGROUND_ID = 41999;
    private static final String EXTRA_LABEL = "extra_label";
    private static final AtomicInteger ACTIVE_JOBS = new AtomicInteger(0);
    private static final AtomicLong PENDING_STOP_DEADLINE_MS = new AtomicLong(0L);
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static volatile WeakReference<SilentInstallService> sInstance = new WeakReference<>(null);
    @Nullable
    private static Runnable sPendingStop;
    @Nullable
    private static volatile String sLastTitle;
    @Nullable
    private static volatile String sLastText;
    private static volatile int sLastProgress = 0;
    private static volatile boolean sLastIndeterminate = true;

    @Nullable
    private PowerManager.WakeLock wakeLock;

    public static boolean acquire(@NonNull Context context, @NonNull String label) {
        ACTIVE_JOBS.incrementAndGet();
        PENDING_STOP_DEADLINE_MS.set(0L);
        MAIN_HANDLER.post(() -> {
            if (sPendingStop != null) {
                MAIN_HANDLER.removeCallbacks(sPendingStop);
                sPendingStop = null;
            }
        });
        Context appCtx = context.getApplicationContext();
        Intent intent = new Intent(appCtx, SilentInstallService.class);
        intent.putExtra(EXTRA_LABEL, label);
        try {
            ContextCompat.startForegroundService(appCtx, intent);
            return true;
        } catch (Throwable ignored) {
            ACTIVE_JOBS.updateAndGet(cur -> Math.max(0, cur - 1));
            return false;
        }
    }

    public static void release(@NonNull Context context) {
        releaseDelayed(context, 0L);
    }

    /**
     * Decrements the active job count and, when idle, keeps the foreground service alive
     * for {@code delayMs} so a completion {@link android.widget.Toast} can be queued and
     * displayed before the process drops back to cached/background priority.
     */
    public static void releaseDelayed(@NonNull Context context, long delayMs) {
        int remaining = ACTIVE_JOBS.updateAndGet(cur -> Math.max(0, cur - 1));
        if (remaining == 0) {
            final Context appCtx = context.getApplicationContext();
            if (delayMs <= 0L) {
                PENDING_STOP_DEADLINE_MS.set(0L);
                stopIfIdle(appCtx);
                return;
            }
            PENDING_STOP_DEADLINE_MS.set(SystemClock.elapsedRealtime() + delayMs);
            MAIN_HANDLER.post(() -> {
                if (sPendingStop != null) {
                    MAIN_HANDLER.removeCallbacks(sPendingStop);
                }
                sPendingStop = () -> {
                    sPendingStop = null;
                    PENDING_STOP_DEADLINE_MS.set(0L);
                    stopIfIdle(appCtx);
                };
                MAIN_HANDLER.postDelayed(sPendingStop, delayMs);
            });
        }
    }

    public static void releaseNowIfIdle(@NonNull Context context) {
        final Context appCtx = context.getApplicationContext();
        if (ACTIVE_JOBS.get() == 0) {
            PENDING_STOP_DEADLINE_MS.set(0L);
        }
        MAIN_HANDLER.post(() -> {
            if (ACTIVE_JOBS.get() == 0) {
                PENDING_STOP_DEADLINE_MS.set(0L);
                if (sPendingStop != null) {
                    MAIN_HANDLER.removeCallbacks(sPendingStop);
                    sPendingStop = null;
                }
                stopIfIdle(appCtx);
            }
        });
    }

    static void updateProgressNotification(@NonNull Context context,
                                           @NonNull String title,
                                           @NonNull String text,
                                           int progress,
                                           boolean indeterminate) {
        sLastTitle = title;
        sLastText = text;
        sLastProgress = progress;
        sLastIndeterminate = indeterminate;
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        try {
            nm.notify(FOREGROUND_ID, buildProgressNotification(context, title, text, progress, indeterminate));
        } catch (SecurityException ignored) {
        }
    }

    @NonNull
    private static Notification buildProgressNotification(@NonNull Context context,
                                                          @NonNull String title,
                                                          @NonNull String text,
                                                          int progress,
                                                          boolean indeterminate) {
        return new NotificationCompat.Builder(context, SilentBackgroundInstaller.CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_package)
                .setContentTitle(title)
                .setContentText(text)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setProgress(100, progress, indeterminate)
                .build();
    }

    @NonNull
    public static Context toastContext(@NonNull Context fallback) {
        SilentInstallService svc = sInstance.get();
        return svc != null ? svc : fallback.getApplicationContext();
    }

    private static void stopIfIdle(@NonNull Context appCtx) {
        if (ACTIVE_JOBS.get() == 0) {
            try {
                appCtx.stopService(new Intent(appCtx, SilentInstallService.class));
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = new WeakReference<>(this);
    }

    @Override
    public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
        sInstance = new WeakReference<>(this);
        SilentBackgroundInstaller.ensureChannels(this);
        String label = intent != null ? intent.getStringExtra(EXTRA_LABEL) : null;
        if (label == null || label.trim().isEmpty()) {
            label = getString(R.string.installerx_silent_channel_name);
        }
        String title = sLastTitle != null ? sLastTitle : getString(R.string.installerx_silent_channel_name);
        String text = sLastText != null ? sLastText : getString(R.string.installerx_silent_started, label);
        Notification notification = buildProgressNotification(
                this, title, text, sLastProgress, sLastIndeterminate);
        ForegroundServices.start(this, FOREGROUND_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);

        if (wakeLock == null) {
            PowerManager power = getSystemService(PowerManager.class);
            if (power != null) {
                wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, getPackageName() + ":silent-install");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire(10L * 60 * 1000L);
            }
        }
        long deadline = PENDING_STOP_DEADLINE_MS.get();
        boolean hasPendingStop = deadline > 0L && SystemClock.elapsedRealtime() < deadline;
        if (ACTIVE_JOBS.get() <= 0 && !hasPendingStop) {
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
        if (sInstance.get() == this) {
            sInstance.clear();
        }
        sLastTitle = null;
        sLastText = null;
        sLastProgress = 0;
        sLastIndeterminate = true;
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
        super.onDestroy();
    }
}
