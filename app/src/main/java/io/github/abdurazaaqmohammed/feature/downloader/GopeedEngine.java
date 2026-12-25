package io.github.abdurazaaqmohammed.feature.downloader;

import android.content.Context;
import android.os.Environment;
import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import com.gopeed.libgopeed.InvokeResultListener;
import com.gopeed.libgopeed.Libgopeed;
import com.gopeed.libgopeed.TaskEventListener;

import java.io.File;
import java.lang.reflect.Type;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Singleton bridge to the embedded Go {@link Libgopeed} download engine.
 * Uses in-process {@code invokeAsync} and {@code subscribeTaskEvents} without
 * opening an external TCP port.
 */
public final class GopeedEngine {

    public interface EventObserver {
        void onTaskEvent(@NonNull GopeedModels.TaskEvent event);
    }

    private static final GopeedEngine INSTANCE = new GopeedEngine();
    private static final Gson GSON = new Gson();
    private static final AtomicLong REQUEST_IDS = new AtomicLong(1L);

    private final Object startLock = new Object();
    private final AtomicBoolean coreStarted = new AtomicBoolean(false);
    private final AtomicBoolean eventSubscribed = new AtomicBoolean(false);
    private final CopyOnWriteArraySet<EventObserver> observers = new CopyOnWriteArraySet<>();
    @Nullable
    private volatile Context appContext;

    private GopeedEngine() {}

    @NonNull
    public static GopeedEngine get() {
        return INSTANCE;
    }

    public void addObserver(@NonNull EventObserver observer) {
        observers.add(observer);
    }

    public void removeObserver(@NonNull EventObserver observer) {
        observers.remove(observer);
    }

    public boolean isStarted() {
        return coreStarted.get() && eventSubscribed.get();
    }

    @NonNull
    private static String resolveWritableDownloadDir(@NonNull Context context, @Nullable String candidate) {
        if (!TextUtils.isEmpty(candidate)) {
            File dir = new File(candidate);
            if (!dir.exists()) {
                dir.mkdirs();
            }
            if (dir.exists() && dir.isDirectory() && dir.canWrite()) {
                return dir.getAbsolutePath();
            }
        }
        File ext = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (ext != null) {
            if (!ext.exists()) {
                ext.mkdirs();
            }
            if (ext.exists() && ext.isDirectory() && ext.canWrite()) {
                return ext.getAbsolutePath();
            }
        }
        File internal = new File(context.getFilesDir(), "downloads");
        if (!internal.exists()) {
            internal.mkdirs();
        }
        return internal.getAbsolutePath();
    }

    public void ensureStarted(@NonNull Context context) throws Exception {
        Context app = context.getApplicationContext();
        this.appContext = app;
        if (coreStarted.get() && eventSubscribed.get()) return;
        synchronized (startLock) {
            if (!coreStarted.get()) {
                File storageDir = new File(app.getFilesDir(), "gopeed");
                if (!storageDir.exists()) storageDir.mkdirs();
                File tempDir = new File(app.getCacheDir(), "gopeed_tmp");
                if (!tempDir.exists()) tempDir.mkdirs();
                String downloadDir = resolveWritableDownloadDir(app, GopeedPrefs.getDownloadDir(app));

                JsonObject httpCfg = new JsonObject();
                httpCfg.addProperty("connections", GopeedPrefs.getConnections(app));
                httpCfg.addProperty("userAgent", GopeedPrefs.getUserAgent(app));
                httpCfg.addProperty("maxRetries", 5);

                JsonObject protocolCfg = new JsonObject();
                protocolCfg.add("http", httpCfg);

                JsonObject dlCfg = new JsonObject();
                dlCfg.addProperty("downloadDir", downloadDir);
                dlCfg.addProperty("maxRunning", GopeedPrefs.getMaxRunning(app));
                dlCfg.add("protocolConfig", protocolCfg);
                dlCfg.addProperty("autoStartTasks", false);

                JsonObject startCfg = new JsonObject();
                startCfg.addProperty("network", "tcp");
                startCfg.addProperty("address", "127.0.0.1:0");
                startCfg.addProperty("apiEnable", false);
                startCfg.addProperty("refreshInterval", 400);
                startCfg.addProperty("storage", "bolt");
                startCfg.addProperty("storageDir", storageDir.getAbsolutePath());
                startCfg.addProperty("tempDir", tempDir.getAbsolutePath());
                startCfg.add("downloadConfig", dlCfg);

                Libgopeed.start(GSON.toJson(startCfg));
                coreStarted.set(true);
            }
            if (!eventSubscribed.get()) {
                Libgopeed.subscribeTaskEvents(Libgopeed.liveActivityTaskEventMask(), new TaskEventListener() {
                    @Override
                    public void onTaskEvent(String payload) {
                        handleNativeEvent(payload);
                    }
                });
                eventSubscribed.set(true);
            }
        }
    }

    private void handleNativeEvent(@Nullable String payload) {
        if (TextUtils.isEmpty(payload)) return;
        GopeedModels.TaskEvent event;
        try {
            event = GSON.fromJson(payload, GopeedModels.TaskEvent.class);
        } catch (Throwable ignored) {
            return;
        }
        if (event == null || TextUtils.isEmpty(event.type)) return;

        Context ctx = appContext;
        if (ctx != null) {
            if ("task.start".equals(event.type) || "task.progress".equals(event.type)) {
                GopeedDownloadService.ensureRunning(ctx);
            } else if ("task.done".equals(event.type)) {
                GopeedDownloadService.notifyCompleted(ctx, event.name, event.taskId);
            } else if ("task.error".equals(event.type)) {
                GopeedDownloadService.notifyError(ctx, event.name, event.error);
            }
        }
        for (EventObserver observer : observers) {
            try {
                observer.onTaskEvent(event);
            } catch (Throwable ignored) {
            }
        }
    }

    @NonNull
    private String invokeRaw(@NonNull Context context, @NonNull String method, @NonNull String path,
                             @NonNull String query, @NonNull String body, long timeoutSec) throws Exception {
        ensureStarted(context);
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<String> payloadRef = new AtomicReference<>();
        AtomicReference<String> errorRef = new AtomicReference<>();
        long reqId = REQUEST_IDS.getAndIncrement();
        Libgopeed.invokeAsync(method, path, query, body, reqId, new InvokeResultListener() {
            @Override
            public void onResult(long requestID, boolean success, String payload) {
                if (success) {
                    payloadRef.set(payload != null ? payload : "");
                } else {
                    errorRef.set(payload != null ? payload : "Gopeed engine invoke failed");
                }
                latch.countDown();
            }
        });
        if (!latch.await(timeoutSec, TimeUnit.SECONDS)) {
            throw new Exception("Gopeed request timed out: " + method + " " + path);
        }
        String err = errorRef.get();
        if (err != null) {
            throw new Exception(err);
        }
        String raw = payloadRef.get();
        return raw != null ? raw : "";
    }

    @NonNull
    public GopeedModels.ResolveResult resolve(@NonNull Context context, @NonNull String url,
                                              @Nullable Map<String, String> headers,
                                              boolean skipVerifyCert) throws Exception {
        JsonObject reqObj = new JsonObject();
        reqObj.addProperty("url", url);
        reqObj.addProperty("skipVerifyCert", skipVerifyCert);
        if (headers != null && !headers.isEmpty()) {
            JsonObject extra = new JsonObject();
            JsonObject headerObj = new JsonObject();
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                if (!TextUtils.isEmpty(entry.getKey()) && !TextUtils.isEmpty(entry.getValue())) {
                    headerObj.addProperty(entry.getKey(), entry.getValue());
                }
            }
            extra.add("header", headerObj);
            reqObj.add("extra", extra);
        }
        JsonObject body = new JsonObject();
        body.add("req", reqObj);

        String raw = invokeRaw(context, "POST", "/api/v1/resolve", "", GSON.toJson(body), 45L);
        Type type = new TypeToken<GopeedModels.ApiEnvelope<GopeedModels.ResolveResult>>() {}.getType();
        GopeedModels.ApiEnvelope<GopeedModels.ResolveResult> env = GSON.fromJson(raw, type);
        if (env == null || !env.isOk() || env.data == null) {
            throw new Exception(env != null && !TextUtils.isEmpty(env.msg) ? env.msg : "Resolve failed");
        }
        return env.data;
    }

    @NonNull
    public String createTask(@NonNull Context context,
                             @Nullable String rid,
                             @NonNull String url,
                             @Nullable Map<String, String> headers,
                             @Nullable String fileName,
                             @NonNull String saveDir,
                             int connections,
                             @Nullable List<Integer> selectFiles,
                             boolean skipVerifyCert) throws Exception {
        String resolvedSaveDir = resolveWritableDownloadDir(context, saveDir);

        JsonObject opts = new JsonObject();
        if (!TextUtils.isEmpty(fileName)) {
            opts.addProperty("name", fileName.trim());
        }
        opts.addProperty("path", resolvedSaveDir);
        opts.addProperty("skipAutoCategorize", true);
        if (selectFiles != null && !selectFiles.isEmpty()) {
            opts.add("selectFiles", GSON.toJsonTree(selectFiles));
        }
        JsonObject optsExtra = new JsonObject();
        optsExtra.addProperty("connections", Math.max(1, Math.min(256, connections)));
        opts.add("extra", optsExtra);

        JsonObject body = new JsonObject();
        if (!TextUtils.isEmpty(rid)) {
            body.addProperty("rid", rid);
        } else {
            JsonObject reqObj = new JsonObject();
            reqObj.addProperty("url", url);
            reqObj.addProperty("skipVerifyCert", skipVerifyCert);
            if (headers != null && !headers.isEmpty()) {
                JsonObject extra = new JsonObject();
                JsonObject headerObj = new JsonObject();
                for (Map.Entry<String, String> entry : headers.entrySet()) {
                    if (!TextUtils.isEmpty(entry.getKey()) && !TextUtils.isEmpty(entry.getValue())) {
                        headerObj.addProperty(entry.getKey(), entry.getValue());
                    }
                }
                extra.add("header", headerObj);
                reqObj.add("extra", extra);
            }
            body.add("req", reqObj);
        }
        body.add("opts", opts);

        String raw = invokeRaw(context, "POST", "/api/v1/tasks", "", GSON.toJson(body), 30L);
        Type type = new TypeToken<GopeedModels.ApiEnvelope<String>>() {}.getType();
        GopeedModels.ApiEnvelope<String> env = GSON.fromJson(raw, type);
        if (env == null || !env.isOk() || TextUtils.isEmpty(env.data)) {
            throw new Exception(env != null && !TextUtils.isEmpty(env.msg) ? env.msg : "Create task failed");
        }
        GopeedDownloadService.ensureRunning(context);
        return env.data;
    }

    @NonNull
    public List<GopeedModels.TaskItem> getTasks(@NonNull Context context) throws Exception {
        String raw = invokeRaw(context, "GET", "/api/v1/tasks", "", "", 15L);
        Type type = new TypeToken<GopeedModels.ApiEnvelope<List<GopeedModels.TaskItem>>>() {}.getType();
        GopeedModels.ApiEnvelope<List<GopeedModels.TaskItem>> env = GSON.fromJson(raw, type);
        if (env == null || !env.isOk()) {
            throw new Exception(env != null && !TextUtils.isEmpty(env.msg) ? env.msg : "List tasks failed");
        }
        return env.data != null ? env.data : Collections.emptyList();
    }

    public void pauseTask(@NonNull Context context, @NonNull String taskId) throws Exception {
        if (TextUtils.isEmpty(taskId)) {
            throw new IllegalArgumentException("taskId is empty");
        }
        String raw = invokeRaw(context, "PUT", "/api/v1/tasks/" + taskId + "/pause", "", "", 15L);
        checkOk(raw, "Pause failed");
    }

    public void pauseAll(@NonNull Context context) throws Exception {
        String raw = invokeRaw(context, "PUT", "/api/v1/tasks/pause", "", "", 15L);
        checkOk(raw, "Pause all failed");
    }

    public void continueTask(@NonNull Context context, @NonNull String taskId) throws Exception {
        if (TextUtils.isEmpty(taskId)) {
            throw new IllegalArgumentException("taskId is empty");
        }
        String raw = invokeRaw(context, "PUT", "/api/v1/tasks/" + taskId + "/continue", "", "", 15L);
        checkOk(raw, "Continue failed");
        GopeedDownloadService.ensureRunning(context);
    }

    public void continueAll(@NonNull Context context) throws Exception {
        String raw = invokeRaw(context, "PUT", "/api/v1/tasks/continue", "", "", 15L);
        checkOk(raw, "Continue all failed");
        GopeedDownloadService.ensureRunning(context);
    }

    public void deleteTask(@NonNull Context context, @NonNull String taskId, boolean forceDeleteFiles) throws Exception {
        if (TextUtils.isEmpty(taskId)) {
            throw new IllegalArgumentException("taskId is empty");
        }
        String query = forceDeleteFiles ? "force=true" : "force=false";
        String raw = invokeRaw(context, "DELETE", "/api/v1/tasks/" + taskId, query, "", 15L);
        checkOk(raw, "Delete failed");
    }

    public void applySettings(@NonNull Context context, @NonNull String downloadDir,
                              int maxRunning, int connections, @NonNull String userAgent) throws Exception {
        String resolvedDir = resolveWritableDownloadDir(context, downloadDir);
        GopeedPrefs.setDownloadDir(context, resolvedDir);
        GopeedPrefs.setMaxRunning(context, maxRunning);
        GopeedPrefs.setConnections(context, connections);
        GopeedPrefs.setUserAgent(context, userAgent);

        JsonObject httpCfg = new JsonObject();
        httpCfg.addProperty("connections", GopeedPrefs.getConnections(context));
        httpCfg.addProperty("userAgent", GopeedPrefs.getUserAgent(context));
        httpCfg.addProperty("maxRetries", 5);

        JsonObject protocolCfg = new JsonObject();
        protocolCfg.add("http", httpCfg);

        JsonObject cfg = new JsonObject();
        cfg.addProperty("downloadDir", GopeedPrefs.getDownloadDir(context));
        cfg.addProperty("maxRunning", GopeedPrefs.getMaxRunning(context));
        cfg.add("protocolConfig", protocolCfg);

        String raw = invokeRaw(context, "PUT", "/api/v1/config", "", GSON.toJson(cfg), 15L);
        checkOk(raw, "Update config failed");
    }

    private static void checkOk(@NonNull String raw, @NonNull String fallback) throws Exception {
        if (TextUtils.isEmpty(raw)) return;
        Type type = new TypeToken<GopeedModels.ApiEnvelope<JsonElement>>() {}.getType();
        GopeedModels.ApiEnvelope<JsonElement> env = GSON.fromJson(raw, type);
        if (env != null && !env.isOk()) {
            throw new Exception(!TextUtils.isEmpty(env.msg) ? env.msg : fallback);
        }
    }

    @NonNull
    public static Map<String, String> buildHeaders(@Nullable String referer,
                                                   @Nullable String cookie,
                                                   @Nullable String userAgent) {
        Map<String, String> map = new HashMap<>();
        if (!TextUtils.isEmpty(referer)) map.put("Referer", referer.trim());
        if (!TextUtils.isEmpty(cookie)) map.put("Cookie", cookie.trim());
        if (!TextUtils.isEmpty(userAgent)) map.put("User-Agent", userAgent.trim());
        return map;
    }
}
