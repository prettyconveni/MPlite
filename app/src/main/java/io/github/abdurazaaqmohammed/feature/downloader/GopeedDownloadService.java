package io.github.abdurazaaqmohammed.feature.downloader;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.util.misc.ForegroundServices;

/**
 * Foreground service keeping the Gopeed engine alive during active multi-threaded downloads
 * and surfacing live progress / completion notifications.
 */
public final class GopeedDownloadService extends Service {

    private static final String TAG = "GopeedDownloadService";
    public static final String ACTION_PAUSE_ALL = "io.github.abdurazaaqmohammed.feature.downloader.ACTION_PAUSE_ALL";
    private static final String CHANNEL_PROGRESS = "mplite_gopeed_progress";
    private static final String CHANNEL_RESULT = "mplite_gopeed_result";
    private static final int FOREGROUND_ID = 42100;
    private static final long WAKELOCK_TIMEOUT_MS = 10 * 60 * 1000L;
    private static final long WAKELOCK_RENEW_INTERVAL_MS = 5 * 60 * 1000L;
    private static final int MAX_CONSECUTIVE_ERRORS = 5;
    private static final AtomicInteger RESULT_NOTIF_SEQ = new AtomicInteger(42110);
    private static final AtomicBoolean startingOrRunning = new AtomicBoolean(false);

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService pollExecutor = Executors.newSingleThreadExecutor();
    @Nullable
    private PowerManager.WakeLock wakeLock;
    private volatile int lastStartId = -1;
    private long lastWakeLockRenewMs = 0L;
    private int idleTicks = 0;
    private int consecutiveErrors = 0;

    private final Runnable pollTick = new Runnable() {
        @Override
        public void run() {
            if (!startingOrRunning.get() || pollExecutor.isShutdown()) return;
            try {
                pollExecutor.execute(GopeedDownloadService.this::refreshProgressNotification);
            } catch (RejectedExecutionException ignored) {
                return;
            }
            mainHandler.postDelayed(this, 1000L);
        }
    };

    public static void ensureRunning(@NonNull Context context) {
        if (!startingOrRunning.compareAndSet(false, true)) return;
        Context app = context.getApplicationContext();
        Intent intent = new Intent(app, GopeedDownloadService.class);
        try {
            ContextCompat.startForegroundService(app, intent);
        } catch (Throwable t) {
            startingOrRunning.set(false);
            Log.w(TAG, "Failed to start foreground service", t);
        }
    }

    public static void notifyCompleted(@NonNull Context context, @Nullable String name, @Nullable String taskId) {
        Context app = context.getApplicationContext();
        ensureChannels(app);
        NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        String display = !TextUtils.isEmpty(name) ? name : app.getString(R.string.mplite_download_label);
        Notification notification = new NotificationCompat.Builder(app, CHANNEL_RESULT)
                .setSmallIcon(R.drawable.cloud_download_24px)
                .setContentTitle(app.getString(R.string.gopeed_notif_done_title))
                .setContentText(display)
                .setAutoCancel(true)
                .setContentIntent(createOpenIntent(app))
                .build();
        try {
            int id = taskId != null ? 42110 + Math.floorMod(taskId.hashCode(), 1000) : RESULT_NOTIF_SEQ.getAndIncrement();
            nm.notify(id, notification);
        } catch (Throwable ignored) {
        }
    }

    public static void notifyError(@NonNull Context context, @Nullable String name, @Nullable String error) {
        Context app = context.getApplicationContext();
        ensureChannels(app);
        NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        String display = !TextUtils.isEmpty(name) ? name : app.getString(R.string.mplite_download_label);
        String msg = !TextUtils.isEmpty(error) ? (display + " - " + error) : display;
        Notification notification = new NotificationCompat.Builder(app, CHANNEL_RESULT)
                .setSmallIcon(R.drawable.cloud_download_24px)
                .setContentTitle(app.getString(R.string.gopeed_notif_error_title))
                .setContentText(msg)
                .setAutoCancel(true)
                .setContentIntent(createOpenIntent(app))
                .build();
        try {
            nm.notify(RESULT_NOTIF_SEQ.getAndIncrement(), notification);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ensureChannels(this);
        acquireWakeLock();
    }

    @Override
    public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
        if (intent != null && ACTION_PAUSE_ALL.equals(intent.getAction())) {
            try {
                pollExecutor.execute(() -> {
                    try {
                        GopeedEngine.get().pauseAll(this);
                    } catch (Throwable ignored) {
                    }
                    mainHandler.post(this::stopSelfSafely);
                });
            } catch (RejectedExecutionException ignored) {
                stopSelfSafely();
            }
            return START_NOT_STICKY;
        }
        startingOrRunning.set(true);
        lastStartId = startId;
        idleTicks = 0;
        consecutiveErrors = 0;
        renewWakeLock(true);
        Notification initial = buildProgressNotification(
                getString(R.string.mplite_download_label),
                getString(R.string.gopeed_status_downloading),
                0, true);
        ForegroundServices.start(this, FOREGROUND_ID, initial, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        mainHandler.removeCallbacks(pollTick);
        mainHandler.postDelayed(pollTick, 600L);
        return START_NOT_STICKY;
    }

    private void refreshProgressNotification() {
        try {
            List<GopeedModels.TaskItem> tasks = GopeedEngine.get().getTasks(this);
            consecutiveErrors = 0;
            int activeCount = 0;
            long totalSpeed = 0L;
            long totalUploadSpeed = 0L;
            long totalSize = 0L;
            long totalDownloaded = 0L;
            String primaryName = null;

            for (GopeedModels.TaskItem task : tasks) {
                if (task != null && task.isActive()) {
                    activeCount++;
                    totalSpeed += task.getSpeed();
                    totalUploadSpeed += task.getUploadSpeed();
                    totalSize += task.getTotalSize();
                    totalDownloaded += task.getDownloadedSize();
                    if (primaryName == null) {
                        primaryName = task.getDisplayName();
                    }
                }
            }

            if (activeCount == 0) {
                idleTicks++;
                if (idleTicks >= 2) {
                    mainHandler.post(this::stopSelfSafely);
                }
                return;
            }
            idleTicks = 0;
            renewWakeLock(false);

            String speedStr = "↓ " + Formatter.formatShortFileSize(this, totalSpeed) + "/s";
            if (totalUploadSpeed > 0L) {
                speedStr += " · ↑ " + Formatter.formatShortFileSize(this, totalUploadSpeed) + "/s";
            }
            String title = activeCount == 1 && primaryName != null
                    ? primaryName
                    : getString(R.string.gopeed_notif_running_title, activeCount);
            int percent = (totalSize > 0L)
                    ? (int) Math.min(100L, (totalDownloaded * 100L) / totalSize)
                    : -1;
            String text = percent >= 0
                    ? (speedStr + " · " + percent + "%")
                    : speedStr;

            Notification notif = buildProgressNotification(title, text, Math.max(0, percent), percent < 0);
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(FOREGROUND_ID, notif);
            }
        } catch (Throwable t) {
            int errs = ++consecutiveErrors;
            if (errs >= MAX_CONSECUTIVE_ERRORS) {
                Log.e(TAG, "Polling Gopeed tasks failed " + errs + " consecutive times, stopping service", t);
                mainHandler.post(this::stopSelfSafely);
            }
        }
    }

    private Notification buildProgressNotification(@NonNull String title, @NonNull String text,
                                                   int percent, boolean indeterminate) {
        Intent pauseIntent = new Intent(this, GopeedDownloadService.class);
        pauseIntent.setAction(ACTION_PAUSE_ALL);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pausePending = PendingIntent.getService(this, 42101, pauseIntent, flags);
        return new NotificationCompat.Builder(this, CHANNEL_PROGRESS)
                .setSmallIcon(R.drawable.cloud_download_24px)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setProgress(100, percent, indeterminate)
                .setContentIntent(createOpenIntent(this))
                .addAction(R.drawable.pause_24px, getString(R.string.gopeed_action_pause_all), pausePending)
                .build();
    }

    private void stopSelfSafely() {
        int id = lastStartId;
        boolean stopped = id >= 0 ? stopSelfResult(id) : true;
        if (id < 0) {
            stopSelf();
        }
        if (stopped) {
            startingOrRunning.set(false);
            mainHandler.removeCallbacks(pollTick);
            try {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public void onDestroy() {
        startingOrRunning.set(false);
        mainHandler.removeCallbacksAndMessages(null);
        pollExecutor.shutdownNow();
        releaseWakeLock();
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void acquireWakeLock() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null && wakeLock == null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MPlite:GopeedDownload");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire(WAKELOCK_TIMEOUT_MS);
                lastWakeLockRenewMs = SystemClock.elapsedRealtime();
            }
        } catch (Throwable ignored) {
        }
    }

    private void renewWakeLock(boolean force) {
        long now = SystemClock.elapsedRealtime();
        if (!force && (now - lastWakeLockRenewMs) < WAKELOCK_RENEW_INTERVAL_MS) {
            return;
        }
        try {
            if (wakeLock == null) {
                acquireWakeLock();
            } else {
                wakeLock.acquire(WAKELOCK_TIMEOUT_MS);
                lastWakeLockRenewMs = now;
            }
        } catch (Throwable ignored) {
        }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Throwable ignored) {
        }
        wakeLock = null;
    }

    private static PendingIntent createOpenIntent(@NonNull Context context) {
        Intent intent = new Intent(context, GopeedDownloaderActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getActivity(context, 42100, intent, flags);
    }

    private static void ensureChannels(@NonNull Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (nm.getNotificationChannel(CHANNEL_PROGRESS) == null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_PROGRESS,
                    context.getString(R.string.mplite_download_label),
                    NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
        }
        if (nm.getNotificationChannel(CHANNEL_RESULT) == null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_RESULT,
                    context.getString(R.string.gopeed_notif_done_title),
                    NotificationManager.IMPORTANCE_DEFAULT);
            nm.createNotificationChannel(ch);
        }
    }
}
