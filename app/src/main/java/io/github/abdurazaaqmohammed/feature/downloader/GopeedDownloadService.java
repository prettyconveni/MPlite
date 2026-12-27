package io.github.abdurazaaqmohammed.feature.downloader;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiManager;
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

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.util.misc.AppExecutors;
import io.github.abdurazaaqmohammed.util.misc.ForegroundServices;

/**
 * Foreground service keeping the Gopeed engine alive during active multi-threaded downloads
 * and surfacing live progress / completion notifications.
 */
public final class GopeedDownloadService extends Service {

    private static final String TAG = "GopeedDownloadService";
    public static final String ACTION_PAUSE_ALL = "io.github.abdurazaaqmohammed.feature.downloader.ACTION_PAUSE_ALL";
    public static final String ACTION_EVALUATE_NETWORK = "io.github.abdurazaaqmohammed.feature.downloader.ACTION_EVALUATE_NETWORK";
    private static final String CHANNEL_PROGRESS = "mplite_gopeed_progress";
    private static final String CHANNEL_RESULT = "mplite_gopeed_result";
    private static final int FOREGROUND_ID = 42100;
    private static final long WAKELOCK_TIMEOUT_MS = 10 * 60 * 1000L;
    private static final long WAKELOCK_RENEW_INTERVAL_MS = 5 * 60 * 1000L;
    private static final int MAX_CONSECUTIVE_ERRORS = 5;
    private static final AtomicInteger RESULT_NOTIF_SEQ = new AtomicInteger(42110);
    private static final Object INSTANCE_LOCK = new Object();
    private static final AtomicBoolean startingOrRunning = new AtomicBoolean(false);
    @Nullable
    private static volatile GopeedDownloadService activeInstance;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService pollExecutor = Executors.newSingleThreadExecutor();
    private final Object lockGuard = new Object();
    @Nullable
    private PowerManager.WakeLock wakeLock;
    @Nullable
    private WifiManager.WifiLock wifiLock;
    @Nullable
    private ConnectivityManager.NetworkCallback networkCallback;
    private final Set<String> pausedByWifiPolicy = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final Set<String> lastActiveIds = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final Set<String> activeBeforeOutage = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final Set<String> failedDuringOutage = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private volatile boolean networkWasLost = false;
    private volatile boolean inForeground = false;
    private volatile boolean waitingWifiNotifShown = false;
    private volatile int lastStartId = -1;
    private volatile long lastWakeLockRenewMs = 0L;
    private final AtomicInteger idleTicks = new AtomicInteger(0);
    private final AtomicInteger consecutiveErrors = new AtomicInteger(0);

    private final Runnable pollTick = new Runnable() {
        @Override
        public void run() {
            if (activeInstance != GopeedDownloadService.this || !startingOrRunning.get() || pollExecutor.isShutdown()) return;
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
            synchronized (INSTANCE_LOCK) {
                if (activeInstance == null) {
                    startingOrRunning.set(false);
                }
            }
            Log.w(TAG, "Failed to start foreground service", t);
        }
    }

    /**
     * Re-evaluates Wi-Fi-only / auto-resume network policy immediately against the active default network.
     */
    public static void evaluateNetworkPolicy(@NonNull Context context) {
        GopeedDownloadService inst = activeInstance;
        if (inst != null) {
            inst.evaluateActiveNetworkPolicy();
            return;
        }
        if (startingOrRunning.get()) {
            Context app = context.getApplicationContext();
            Intent intent = new Intent(app, GopeedDownloadService.class);
            intent.setAction(ACTION_EVALUATE_NETWORK);
            try {
                app.startService(intent);
            } catch (Throwable ignored) {
            }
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
        synchronized (INSTANCE_LOCK) {
            activeInstance = this;
        }
        ensureChannels(this);
        acquireWakeLock();
        acquireWifiLock();
        registerNetworkCallback();
    }

    @Override
    public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
        lastStartId = startId;
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_PAUSE_ALL.equals(action)) {
            pausedByWifiPolicy.clear();
            failedDuringOutage.clear();
            activeBeforeOutage.clear();
            waitingWifiNotifShown = false;
            mainHandler.removeCallbacks(pollTick);
            if (!inForeground) {
                // Started via plain startService before foreground promotion; pause asynchronously and exit safely.
                AppExecutors.io().execute(() -> {
                    try {
                        GopeedEngine.get().pauseAll(getApplicationContext());
                    } catch (Throwable ignored) {
                    }
                    mainHandler.post(() -> stopSelfForced(startId));
                });
                return START_NOT_STICKY;
            }
            try {
                pollExecutor.execute(() -> {
                    try {
                        GopeedEngine.get().pauseAll(getApplicationContext());
                    } catch (Throwable ignored) {
                    }
                    mainHandler.post(() -> stopSelfForced(startId));
                });
            } catch (RejectedExecutionException ignored) {
                stopSelfForced(startId);
            }
            return START_NOT_STICKY;
        }
        if (ACTION_EVALUATE_NETWORK.equals(action)) {
            if (inForeground) {
                evaluateActiveNetworkPolicy();
            } else {
                AppExecutors.io().execute(() -> {
                    try {
                        evaluateActiveNetworkPolicySync();
                    } catch (Throwable ignored) {
                    }
                    mainHandler.post(() -> stopSelfForced(startId));
                });
            }
            return START_NOT_STICKY;
        }
        synchronized (INSTANCE_LOCK) {
            activeInstance = this;
            startingOrRunning.set(true);
        }
        idleTicks.set(0);
        consecutiveErrors.set(0);
        waitingWifiNotifShown = false;
        acquireWifiLock();
        renewWakeLock(true);
        Notification initial = buildProgressNotification(
                getString(R.string.mplite_download_label),
                getString(R.string.gopeed_status_downloading),
                0, true);
        ForegroundServices.start(this, FOREGROUND_ID, initial, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        inForeground = true;
        evaluateActiveNetworkPolicy();
        mainHandler.removeCallbacks(pollTick);
        mainHandler.postDelayed(pollTick, 600L);
        return START_NOT_STICKY;
    }

    @Override
    public void onTimeout(int startId) {
        handleTimeout(startId);
    }

    @Override
    public void onTimeout(int startId, int fgsType) {
        handleTimeout(startId);
    }

    private void handleTimeout(int startId) {
        Log.w(TAG, "Foreground service dataSync timeout reached (startId=" + startId + "), pausing and stopping safely");
        pausedByWifiPolicy.clear();
        failedDuringOutage.clear();
        activeBeforeOutage.clear();
        waitingWifiNotifShown = false;
        mainHandler.removeCallbacks(pollTick);
        final Context app = getApplicationContext();
        CountDownLatch pauseLatch = new CountDownLatch(1);
        AppExecutors.io().execute(() -> {
            try {
                GopeedEngine.get().pauseAll(app);
            } catch (Throwable ignored) {
            } finally {
                pauseLatch.countDown();
            }
        });
        try {
            pauseLatch.await(1500L, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        stopSelfForced(startId);
    }

    private void refreshProgressNotification() {
        try {
            List<GopeedModels.TaskItem> tasks = GopeedEngine.get().getTasks(this);
            consecutiveErrors.set(0);
            int activeCount = 0;
            long totalSpeed = 0L;
            long totalUploadSpeed = 0L;
            long totalSize = 0L;
            long totalDownloaded = 0L;
            String primaryName = null;

            Set<String> livePausedIds = new HashSet<>();
            Set<String> liveActiveIds = new HashSet<>();
            Set<String> liveErrorIds = new HashSet<>();

            for (GopeedModels.TaskItem task : tasks) {
                if (task == null) continue;
                boolean hasId = !TextUtils.isEmpty(task.id);
                if (hasId && (task.isPaused() || (!task.isDone() && !task.isError() && !task.isRunning()))) {
                    livePausedIds.add(task.id);
                }
                if (task.isActive()) {
                    activeCount++;
                    totalSpeed += task.getSpeed();
                    totalUploadSpeed += task.getUploadSpeed();
                    totalSize += task.getTotalSize();
                    totalDownloaded += task.getDownloadedSize();
                    if (primaryName == null) {
                        primaryName = task.getDisplayName();
                    }
                    if (hasId) {
                        liveActiveIds.add(task.id);
                    }
                } else if (task.isError()) {
                    if (hasId) {
                        liveErrorIds.add(task.id);
                        if (networkWasLost && activeBeforeOutage.contains(task.id)) {
                            failedDuringOutage.add(task.id);
                        }
                    }
                }
            }

            if (!pausedByWifiPolicy.isEmpty()) {
                pausedByWifiPolicy.retainAll(livePausedIds);
            }
            if (!networkWasLost) {
                lastActiveIds.clear();
                lastActiveIds.addAll(liveActiveIds);
            } else {
                activeBeforeOutage.addAll(liveActiveIds);
                failedDuringOutage.retainAll(liveErrorIds);
            }

            if (activeCount == 0 && pausedByWifiPolicy.isEmpty()) {
                waitingWifiNotifShown = false;
                if (idleTicks.incrementAndGet() >= 2) {
                    mainHandler.post(this::stopSelfSafely);
                }
                return;
            }
            if (activeCount == 0 && !pausedByWifiPolicy.isEmpty()) {
                // Keep service alive while waiting for Wi-Fi, release locks to save power, and deduplicate notification updates.
                releaseWakeLock();
                releaseWifiLock();
                if (!waitingWifiNotifShown) {
                    waitingWifiNotifShown = true;
                    Notification waitingNotif = buildProgressNotification(
                            getString(R.string.mplite_download_label),
                            getString(R.string.gopeed_wifi_only_waiting),
                            0, false);
                    NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                    if (nm != null) {
                        nm.notify(FOREGROUND_ID, waitingNotif);
                    }
                }
                return;
            }
            idleTicks.set(0);
            waitingWifiNotifShown = false;
            acquireWifiLock();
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
            int errs = consecutiveErrors.incrementAndGet();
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

    private void stopSelfForced(int startId) {
        synchronized (INSTANCE_LOCK) {
            if (activeInstance == this) {
                startingOrRunning.set(false);
                activeInstance = null;
            }
        }
        inForeground = false;
        waitingWifiNotifShown = false;
        mainHandler.removeCallbacks(pollTick);
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (Throwable ignored) {
        }
        boolean stopped = startId >= 0 && stopSelfResult(startId);
        if (!stopped) {
            stopSelf();
        }
    }

    private void stopSelfSafely() {
        int id = lastStartId;
        boolean stopped = id >= 0 ? stopSelfResult(id) : true;
        if (id < 0) {
            stopSelf();
        }
        if (stopped) {
            synchronized (INSTANCE_LOCK) {
                if (activeInstance == this) {
                    startingOrRunning.set(false);
                    activeInstance = null;
                }
            }
            inForeground = false;
            waitingWifiNotifShown = false;
            mainHandler.removeCallbacks(pollTick);
            try {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public void onDestroy() {
        synchronized (INSTANCE_LOCK) {
            if (activeInstance == this) {
                startingOrRunning.set(false);
                activeInstance = null;
            }
        }
        inForeground = false;
        waitingWifiNotifShown = false;
        mainHandler.removeCallbacksAndMessages(null);
        unregisterNetworkCallback();
        pollExecutor.shutdownNow();
        releaseWifiLock();
        releaseWakeLock();
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void acquireWakeLock() {
        synchronized (lockGuard) {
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
    }

    private void renewWakeLock(boolean force) {
        long now = SystemClock.elapsedRealtime();
        if (!force && (now - lastWakeLockRenewMs) < WAKELOCK_RENEW_INTERVAL_MS) {
            return;
        }
        synchronized (lockGuard) {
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
    }

    private void releaseWakeLock() {
        synchronized (lockGuard) {
            try {
                if (wakeLock != null && wakeLock.isHeld()) {
                    wakeLock.release();
                }
            } catch (Throwable ignored) {
            }
            wakeLock = null;
            lastWakeLockRenewMs = 0L;
        }
    }

    @SuppressWarnings("deprecation")
    private void acquireWifiLock() {
        synchronized (lockGuard) {
            try {
                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wm != null && wifiLock == null) {
                    int mode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                            ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                            : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
                    wifiLock = wm.createWifiLock(mode, "MPlite:GopeedWifi");
                    wifiLock.setReferenceCounted(false);
                    wifiLock.acquire();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private void releaseWifiLock() {
        synchronized (lockGuard) {
            try {
                if (wifiLock != null && wifiLock.isHeld()) {
                    wifiLock.release();
                }
            } catch (Throwable ignored) {
            }
            wifiLock = null;
        }
    }

    private boolean isWifiOrEthernet(@Nullable NetworkCapabilities caps) {
        if (caps == null) return false;
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET);
    }

    private boolean hasValidatedInternet(@Nullable NetworkCapabilities caps) {
        if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            return false;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        }
        return true;
    }

    private void registerNetworkCallback() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null || networkCallback != null) return;
            networkCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(@NonNull Network network) {
                    evaluateActiveNetworkPolicy();
                }

                @Override
                public void onCapabilitiesChanged(@NonNull Network network, @NonNull NetworkCapabilities caps) {
                    if (!hasValidatedInternet(caps)) {
                        activeBeforeOutage.addAll(lastActiveIds);
                        networkWasLost = true;
                    }
                    evaluateActiveNetworkPolicy();
                }

                @Override
                public void onLost(@NonNull Network network) {
                    activeBeforeOutage.addAll(lastActiveIds);
                    networkWasLost = true;
                    evaluateActiveNetworkPolicy();
                }
            };
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                cm.registerDefaultNetworkCallback(networkCallback);
            } else {
                NetworkRequest req = new NetworkRequest.Builder()
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .build();
                cm.registerNetworkCallback(req, networkCallback);
            }
        } catch (Throwable ignored) {
        }
    }

    private void unregisterNetworkCallback() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null && networkCallback != null) {
                cm.unregisterNetworkCallback(networkCallback);
            }
        } catch (Throwable ignored) {
        }
        networkCallback = null;
    }

    private void evaluateActiveNetworkPolicy() {
        if (pollExecutor.isShutdown()) return;
        try {
            pollExecutor.execute(this::evaluateActiveNetworkPolicySync);
        } catch (RejectedExecutionException ignored) {
        }
    }

    private void evaluateActiveNetworkPolicySync() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            Network active = cm != null ? cm.getActiveNetwork() : null;
            NetworkCapabilities caps = (cm != null && active != null) ? cm.getNetworkCapabilities(active) : null;
            boolean hasInternet = hasValidatedInternet(caps);
            boolean wifi = isWifiOrEthernet(caps);
            boolean wifiOnly = GopeedPrefs.isWifiOnly(this);
            boolean autoResume = GopeedPrefs.isAutoResumeNetwork(this);

            if (!hasInternet) {
                activeBeforeOutage.addAll(lastActiveIds);
                networkWasLost = true;
                try {
                    List<GopeedModels.TaskItem> outageTasks = GopeedEngine.get().getTasks(this);
                    for (GopeedModels.TaskItem t : outageTasks) {
                        if (t == null || TextUtils.isEmpty(t.id)) continue;
                        if (t.isActive()) {
                            activeBeforeOutage.add(t.id);
                        } else if (t.isError() && activeBeforeOutage.contains(t.id)) {
                            failedDuringOutage.add(t.id);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }

            if (wifiOnly && !wifi) {
                List<GopeedModels.TaskItem> tasks = GopeedEngine.get().getTasks(this);
                for (GopeedModels.TaskItem t : tasks) {
                    if (t != null && t.isActive() && !TextUtils.isEmpty(t.id)) {
                        pausedByWifiPolicy.add(t.id);
                        try {
                            GopeedEngine.get().pauseTask(this, t.id);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            } else if ((!wifiOnly || wifi) && !pausedByWifiPolicy.isEmpty()) {
                List<String> toResume = new java.util.ArrayList<>(pausedByWifiPolicy);
                pausedByWifiPolicy.clear();
                waitingWifiNotifShown = false;
                for (String id : toResume) {
                    try {
                        GopeedEngine.get().continueTask(this, id);
                    } catch (Throwable ignored) {
                    }
                }
            }

            if (hasInternet && networkWasLost && autoResume && (!wifiOnly || wifi)) {
                networkWasLost = false;
                List<GopeedModels.TaskItem> tasks = GopeedEngine.get().getTasks(this);
                for (GopeedModels.TaskItem t : tasks) {
                    if (t != null && t.isError() && !TextUtils.isEmpty(t.id)) {
                        if (failedDuringOutage.contains(t.id) || activeBeforeOutage.contains(t.id)) {
                            try {
                                GopeedEngine.get().continueTask(this, t.id);
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
                failedDuringOutage.clear();
                activeBeforeOutage.clear();
            } else if (hasInternet && networkWasLost && !autoResume) {
                networkWasLost = false;
                failedDuringOutage.clear();
                activeBeforeOutage.clear();
            }
        } catch (Throwable ignored) {
        }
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
