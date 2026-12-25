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
import android.text.TextUtils;
import android.text.format.Formatter;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.util.misc.ForegroundServices;

/**
 * Foreground service keeping the Gopeed engine alive during active multi-threaded downloads
 * and surfacing live progress / completion notifications.
 */
public final class GopeedDownloadService extends Service {

    private static final String CHANNEL_PROGRESS = "mplite_gopeed_progress";
    private static final String CHANNEL_RESULT = "mplite_gopeed_result";
    private static final int FOREGROUND_ID = 42100;
    private static final AtomicInteger RESULT_NOTIF_SEQ = new AtomicInteger(42110);
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService pollExecutor = Executors.newSingleThreadExecutor();
    @Nullable
    private PowerManager.WakeLock wakeLock;
    private int idleTicks = 0;

    private final Runnable pollTick = new Runnable() {
        @Override
        public void run() {
            if (!RUNNING.get()) return;
            pollExecutor.execute(GopeedDownloadService.this::refreshProgressNotification);
            mainHandler.postDelayed(this, 1000L);
        }
    };

    public static void ensureRunning(@NonNull Context context) {
        if (RUNNING.get()) return;
        Context app = context.getApplicationContext();
        Intent intent = new Intent(app, GopeedDownloadService.class);
        try {
            ContextCompat.startForegroundService(app, intent);
        } catch (Throwable ignored) {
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
            int id = taskId != null ? 42110 + Math.abs(taskId.hashCode() % 1000) : RESULT_NOTIF_SEQ.getAndIncrement();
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
        RUNNING.set(true);
        idleTicks = 0;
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
            int activeCount = 0;
            long totalSpeed = 0L;
            long totalSize = 0L;
            long totalDownloaded = 0L;
            String primaryName = null;

            for (GopeedModels.TaskItem task : tasks) {
                if (task != null && task.isActive()) {
                    activeCount++;
                    totalSpeed += task.getSpeed();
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

            String speedStr = Formatter.formatShortFileSize(this, totalSpeed) + "/s";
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
        } catch (Throwable ignored) {
        }
    }

    private Notification buildProgressNotification(@NonNull String title, @NonNull String text,
                                                   int percent, boolean indeterminate) {
        return new NotificationCompat.Builder(this, CHANNEL_PROGRESS)
                .setSmallIcon(R.drawable.cloud_download_24px)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setProgress(100, percent, indeterminate)
                .setContentIntent(createOpenIntent(this))
                .build();
    }

    private void stopSelfSafely() {
        RUNNING.set(false);
        mainHandler.removeCallbacks(pollTick);
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (Throwable ignored) {
        }
        stopSelf();
    }

    @Override
    public void onDestroy() {
        RUNNING.set(false);
        mainHandler.removeCallbacks(pollTick);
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
                wakeLock.acquire(30 * 60 * 1000L);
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
