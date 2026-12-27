package io.github.abdurazaaqmohammed.feature.downloader;

import android.content.Context;
import android.os.Environment;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import com.gopeed.libgopeed.InvokeResultListener;
import com.gopeed.libgopeed.Libgopeed;
import com.gopeed.libgopeed.TaskEventListener;

import java.io.File;
import java.lang.reflect.Type;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Singleton bridge to the embedded Go {@link Libgopeed} download engine.
 * Supports full Gopeed v2 REST capabilities via in-process {@code invokeAsync}
 * and optional local HTTP API server toggle.
 */
public final class GopeedEngine {

    public interface EventObserver {
        void onTaskEvent(@NonNull GopeedModels.TaskEvent event);
    }

    private static final String TAG = "GopeedEngine";
    private static final Set<String> CURL_SKIP_VALUE_OPTS = new HashSet<>(Arrays.asList(
            "-x", "--proxy", "--doh-url", "-o", "--output",
            "-X", "--request", "-d", "--data", "--data-raw",
            "--data-binary", "--data-urlencode", "-u", "--user",
            "-m", "--max-time", "--connect-timeout"
    ));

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

    @NonNull
    private static JsonObject buildDownloadConfig(@NonNull Context app, @NonNull String resolvedDir) {
        JsonObject httpCfg = new JsonObject();
        httpCfg.addProperty("connections", GopeedPrefs.getConnections(app));
        httpCfg.addProperty("userAgent", GopeedPrefs.getUserAgent(app));
        int retries = GopeedPrefs.getMaxRetries(app);
        httpCfg.addProperty("maxRetries", retries);
        httpCfg.addProperty("retryTimes", retries);
        httpCfg.addProperty("useServerCtime", GopeedPrefs.isUseServerCtime(app));

        JsonObject btCfg = new JsonObject();
        btCfg.addProperty("listenPort", GopeedPrefs.getBtListenPort(app));
        btCfg.addProperty("autoTorrent", GopeedPrefs.isBtAutoTorrent(app));
        btCfg.addProperty("deleteTorrentAfterDownload", GopeedPrefs.isBtDeleteTorrentAfterDownload(app));
        btCfg.addProperty("seedKeep", GopeedPrefs.isBtSeedKeep(app));
        float seedRatio = GopeedPrefs.getBtSeedRatio(app);
        if (seedRatio > 0f) {
            btCfg.addProperty("seedRatio", seedRatio);
        }
        int seedTime = GopeedPrefs.getBtSeedTime(app);
        if (seedTime > 0) {
            btCfg.addProperty("seedTime", seedTime);
        }
        List<String> trackers = GopeedPrefs.getBtTrackersList(app);
        if (!trackers.isEmpty()) {
            btCfg.add("trackers", GSON.toJsonTree(trackers));
            btCfg.add("customTrackers", GSON.toJsonTree(trackers));
        }

        JsonObject protocolCfg = new JsonObject();
        protocolCfg.add("http", httpCfg);
        protocolCfg.add("bt", btCfg);

        JsonObject dlCfg = new JsonObject();
        dlCfg.addProperty("downloadDir", resolvedDir);
        dlCfg.addProperty("maxRunning", GopeedPrefs.getMaxRunning(app));
        dlCfg.addProperty("autoStartTasks", GopeedPrefs.isAutoStartTasks(app));
        dlCfg.addProperty("autoCategorize", GopeedPrefs.isAutoCategorize(app));
        dlCfg.addProperty("autoExtract", GopeedPrefs.isAutoExtract(app));
        dlCfg.addProperty("deleteAfterExtract", GopeedPrefs.isDeleteAfterExtract(app));
        dlCfg.add("protocolConfig", protocolCfg);

        JsonObject proxyCfg = new JsonObject();
        boolean proxyOn = GopeedPrefs.isProxyEnabled(app) && !TextUtils.isEmpty(GopeedPrefs.getProxyHost(app));
        proxyCfg.addProperty("enable", proxyOn);
        proxyCfg.addProperty("scheme", GopeedPrefs.getProxyScheme(app));
        proxyCfg.addProperty("host", GopeedPrefs.getProxyHost(app));
        String usr = GopeedPrefs.getProxyUsr(app);
        String pwd = GopeedPrefs.getProxyPwd(app);
        if (!TextUtils.isEmpty(usr)) proxyCfg.addProperty("usr", usr);
        if (!TextUtils.isEmpty(pwd)) proxyCfg.addProperty("pwd", pwd);
        dlCfg.add("proxy", proxyCfg);

        return dlCfg;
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

                JsonObject dlCfg = buildDownloadConfig(app, downloadDir);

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
    private static JsonObject buildRequestObject(@NonNull String url,
                                                 @Nullable Map<String, String> headers,
                                                 boolean skipVerifyCert) {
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
        return reqObj;
    }

    @NonNull
    public GopeedModels.ResolveResult resolve(@NonNull Context context, @NonNull String url,
                                              @Nullable Map<String, String> headers,
                                              boolean skipVerifyCert) throws Exception {
        JsonObject body = new JsonObject();
        body.add("req", buildRequestObject(url, headers, skipVerifyCert));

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
                             boolean skipVerifyCert,
                             boolean autoExtract) throws Exception {
        String resolvedSaveDir = resolveWritableDownloadDir(context, saveDir);

        JsonObject opts = new JsonObject();
        if (!TextUtils.isEmpty(fileName)) {
            String sanitized = GopeedModels.sanitizeFileName(fileName);
            if (!sanitized.isEmpty()) {
                opts.addProperty("name", sanitized);
            }
        }
        opts.addProperty("path", resolvedSaveDir);
        opts.addProperty("skipAutoCategorize", !GopeedPrefs.isAutoCategorize(context));
        if (autoExtract) {
            opts.addProperty("autoExtract", true);
        }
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
            body.add("req", buildRequestObject(url, headers, skipVerifyCert));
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

    public int createBatchTasks(@NonNull Context context,
                                @NonNull List<String> urls,
                                @Nullable Map<String, String> headers,
                                @NonNull String saveDir,
                                int connections,
                                boolean skipVerifyCert,
                                boolean autoExtract) throws Exception {
        String resolvedSaveDir = resolveWritableDownloadDir(context, saveDir);
        List<String> validUrls = new ArrayList<>();
        for (String u : urls) {
            if (!TextUtils.isEmpty(u) && !u.trim().isEmpty()) {
                validUrls.add(u.trim());
            }
        }
        if (validUrls.isEmpty()) {
            throw new IllegalArgumentException("No valid URLs");
        }

        // Try native /api/v1/tasks/batch first; only fall back sequentially if the endpoint is unsupported.
        boolean fallbackToSequential = false;
        try {
            JsonObject opts = new JsonObject();
            opts.addProperty("path", resolvedSaveDir);
            opts.addProperty("skipAutoCategorize", !GopeedPrefs.isAutoCategorize(context));
            if (autoExtract) opts.addProperty("autoExtract", true);
            JsonObject optsExtra = new JsonObject();
            optsExtra.addProperty("connections", Math.max(1, Math.min(256, connections)));
            opts.add("extra", optsExtra);

            JsonArray reqsArr = new JsonArray();
            for (String url : validUrls) {
                JsonObject item = new JsonObject();
                item.add("req", buildRequestObject(url, headers, skipVerifyCert));
                item.add("opts", opts.deepCopy());
                reqsArr.add(item);
            }
            JsonObject batchBody = new JsonObject();
            batchBody.add("reqs", reqsArr);

            String raw = invokeRaw(context, "POST", "/api/v1/tasks/batch", "", GSON.toJson(batchBody), 30L);
            Type type = new TypeToken<GopeedModels.ApiEnvelope<List<String>>>() {}.getType();
            GopeedModels.ApiEnvelope<List<String>> env = GSON.fromJson(raw, type);
            if (env != null && env.isOk() && env.data != null && !env.data.isEmpty()) {
                GopeedDownloadService.ensureRunning(context);
                return env.data.size();
            }
            if (isBatchEndpointUnsupported(null, env)) {
                fallbackToSequential = true;
            } else {
                throw new Exception(env != null && !TextUtils.isEmpty(env.msg)
                        ? env.msg
                        : "Batch create failed");
            }
        } catch (Throwable t) {
            if (!fallbackToSequential) {
                if (isBatchEndpointUnsupported(t, null)) {
                    fallbackToSequential = true;
                } else if (t instanceof Exception) {
                    throw (Exception) t;
                } else {
                    throw new Exception(t);
                }
            }
        }

        if (!fallbackToSequential) {
            throw new Exception("Batch create failed");
        }

        int created = 0;
        Exception lastErr = null;
        for (String url : validUrls) {
            try {
                createTask(context, null, url, headers, null, resolvedSaveDir,
                        connections, null, skipVerifyCert, autoExtract);
                created++;
            } catch (Exception e) {
                lastErr = e;
            }
        }
        if (created == 0 && lastErr != null) {
            throw lastErr;
        }
        return created;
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

    @Nullable
    public GopeedModels.TaskStats getTaskStats(@NonNull Context context, @NonNull String taskId) {
        if (TextUtils.isEmpty(taskId)) return null;
        try {
            String raw = invokeRaw(context, "GET", "/api/v1/tasks/" + taskId + "/stats", "", "", 8L);
            Type type = new TypeToken<GopeedModels.ApiEnvelope<GopeedModels.TaskStats>>() {}.getType();
            GopeedModels.ApiEnvelope<GopeedModels.TaskStats> env = GSON.fromJson(raw, type);
            if (env != null && env.isOk()) {
                return env.data;
            }
        } catch (Throwable ignored) {
        }
        return null;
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

    public void deleteTasksBatch(@NonNull Context context, @NonNull List<String> taskIds, boolean forceDeleteFiles) throws Exception {
        Exception firstError = null;
        for (String id : taskIds) {
            if (!TextUtils.isEmpty(id)) {
                try {
                    deleteTask(context, id, forceDeleteFiles);
                } catch (Exception e) {
                    Log.w(TAG, "Failed to delete task " + id + " in batch", e);
                    if (firstError == null) {
                        firstError = e;
                    }
                }
            }
        }
        if (firstError != null) {
            throw firstError;
        }
    }

    @NonNull
    public String redownloadTask(@NonNull Context context, @NonNull GopeedModels.TaskItem item) throws Exception {
        int conn = item.getConfiguredConnections();
        if (conn <= 0) conn = GopeedPrefs.getConnections(context);
        return redownloadTask(context, item, null, conn);
    }

    @NonNull
    public String redownloadTask(@NonNull Context context,
                                 @NonNull GopeedModels.TaskItem item,
                                 @Nullable String urlOverride,
                                 int connectionsOverride) throws Exception {
        String url = !TextUtils.isEmpty(urlOverride) ? urlOverride.trim() : item.getUrl();
        if (TextUtils.isEmpty(url)) {
            throw new IllegalArgumentException("Task URL is empty");
        }
        String dir = !TextUtils.isEmpty(item.getSaveDir()) ? item.getSaveDir() : GopeedPrefs.getDownloadDir(context);
        String name = (item.meta != null && item.meta.opts != null) ? item.meta.opts.name : null;
        boolean skipCert = item.meta != null && item.meta.req != null && item.meta.req.skipVerifyCert;
        Map<String, String> preservedHeaders = item.getRequestHeaders();
        int conn = Math.max(1, Math.min(256, connectionsOverride > 0 ? connectionsOverride : GopeedPrefs.getConnections(context)));
        List<Integer> selectFiles = (item.meta != null && item.meta.opts != null
                && item.meta.opts.selectFiles != null && !item.meta.opts.selectFiles.isEmpty())
                ? new ArrayList<>(item.meta.opts.selectFiles)
                : null;
        return createTask(context, null, url, preservedHeaders.isEmpty() ? null : preservedHeaders,
                name, dir, conn, selectFiles, skipCert, GopeedPrefs.isAutoExtract(context));
    }

    private static boolean isBatchEndpointUnsupported(@Nullable Throwable t,
                                                      @Nullable GopeedModels.ApiEnvelope<?> env) {
        if (env != null) {
            if (env.code == 404 || env.code == 405 || env.code == 501) {
                return true;
            }
            if (isUnsupportedMessage(env.msg)) {
                return true;
            }
        }
        if (t != null) {
            if (t instanceof SocketTimeoutException) {
                return false;
            }
            String msg = t.getMessage();
            if (msg != null) {
                String lower = msg.toLowerCase(Locale.ROOT);
                if (lower.contains("timed out") || lower.contains("timeout")) {
                    return false;
                }
                if (lower.contains("404") || lower.contains("405") || lower.contains("501")
                        || isUnsupportedMessage(msg)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isUnsupportedMessage(@Nullable String msg) {
        if (TextUtils.isEmpty(msg)) return false;
        String lower = msg.toLowerCase(Locale.ROOT);
        return lower.contains("not found")
                || lower.contains("not supported")
                || lower.contains("unsupported")
                || lower.contains("method not allowed")
                || lower.contains("not implemented")
                || lower.contains("unknown route")
                || lower.contains("no route");
    }

    public void syncConfig(@NonNull Context context) throws Exception {
        Context app = context.getApplicationContext();
        String resolvedDir = resolveWritableDownloadDir(app, GopeedPrefs.getDownloadDir(app));
        GopeedPrefs.setDownloadDir(app, resolvedDir);
        JsonObject cfg = buildDownloadConfig(app, resolvedDir);
        String raw = invokeRaw(app, "PUT", "/api/v1/config", "", GSON.toJson(cfg), 15L);
        checkOk(raw, "Update config failed");
    }

    @NonNull
    public String getApiServerState(@NonNull Context context) throws Exception {
        ensureStarted(context);
        String state = Libgopeed.getAPIServerState();
        return state != null ? state : "";
    }

    @NonNull
    public String startApiServer(@NonNull Context context) throws Exception {
        ensureStarted(context);
        String res = Libgopeed.startAPIServer();
        return res != null ? res : "";
    }

    @NonNull
    public String stopApiServer(@NonNull Context context) throws Exception {
        ensureStarted(context);
        String res = Libgopeed.stopAPIServer();
        return res != null ? res : "";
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
        return buildHeaders(referer, cookie, userAgent, null);
    }

    @NonNull
    public static Map<String, String> buildHeaders(@Nullable String referer,
                                                   @Nullable String cookie,
                                                   @Nullable String userAgent,
                                                   @Nullable String extraHeadersRaw) {
        Map<String, String> map = new java.util.LinkedHashMap<>();
        if (!TextUtils.isEmpty(extraHeadersRaw)) {
            for (String line : extraHeadersRaw.split("[\\r\\n]+")) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String k = line.substring(0, colon).trim();
                    String v = line.substring(colon + 1).trim();
                    if (!k.isEmpty() && !v.isEmpty()) {
                        map.put(k, v);
                    }
                }
            }
        }
        if (!TextUtils.isEmpty(referer)) map.put("Referer", referer.trim());
        if (!TextUtils.isEmpty(cookie)) map.put("Cookie", cookie.trim());
        if (!TextUtils.isEmpty(userAgent)) map.put("User-Agent", userAgent.trim());
        return map;
    }

    public static final class ParsedCurl {
        @NonNull public final String url;
        @Nullable public final String referer;
        @Nullable public final String cookie;
        @Nullable public final String userAgent;
        @NonNull public final String extraHeaders;
        public final boolean skipVerifyCert;

        ParsedCurl(@NonNull String url,
                   @Nullable String referer,
                   @Nullable String cookie,
                   @Nullable String userAgent,
                   @NonNull String extraHeaders,
                   boolean skipVerifyCert) {
            this.url = url;
            this.referer = referer;
            this.cookie = cookie;
            this.userAgent = userAgent;
            this.extraHeaders = extraHeaders;
            this.skipVerifyCert = skipVerifyCert;
        }
    }

    /**
     * Parses a copied {@code curl ...} command from browser DevTools or CLI into URL + HTTP headers.
     * Returns {@code null} if input does not look like a curl command with a valid URL.
     */
    @Nullable
    public static ParsedCurl parseCurlCommand(@Nullable String raw) {
        if (TextUtils.isEmpty(raw)) return null;
        String trimmed = raw.trim();
        if (!trimmed.regionMatches(true, 0, "curl ", 0, 5)
                && !trimmed.regionMatches(true, 0, "curl\t", 0, 5)
                && !trimmed.regionMatches(true, 0, "curl\n", 0, 5)
                && !trimmed.regionMatches(true, 0, "curl\r", 0, 5)) {
            return null;
        }
        String normalized = trimmed.replace("\\\r\n", " ").replace("\\\n", " ").replace("^\r\n", " ").replace("^\n", " ");
        List<String> tokens = tokenizeShell(normalized);
        String url = null;
        String referer = null;
        String cookie = null;
        String userAgent = null;
        boolean skipCert = false;
        StringBuilder extraSb = new StringBuilder();

        for (int i = 1; i < tokens.size(); i++) {
            String tok = tokens.get(i);
            if (tok.isEmpty()) continue;

            // Handle --opt=val syntax
            if (tok.startsWith("--")) {
                int eq = tok.indexOf('=');
                if (eq > 2) {
                    String opt = tok.substring(0, eq);
                    String val = tok.substring(eq + 1);
                    if ("--header".equals(opt)) {
                        String[] res = applyCurlHeader(val, referer, cookie, userAgent, extraSb);
                        referer = res[0];
                        cookie = res[1];
                        userAgent = res[2];
                    } else if ("--user-agent".equals(opt)) {
                        userAgent = val;
                    } else if ("--referer".equals(opt)) {
                        referer = val;
                    } else if ("--cookie".equals(opt)) {
                        cookie = appendCookie(cookie, val);
                    } else if ("--url".equals(opt)) {
                        url = val;
                    }
                    // Skip inline-valued options (including CURL_SKIP_VALUE_OPTS) without consuming next token.
                    continue;
                }
            }

            if ("-H".equals(tok) || "--header".equals(tok)) {
                if (i + 1 < tokens.size()) {
                    String[] res = applyCurlHeader(tokens.get(++i), referer, cookie, userAgent, extraSb);
                    referer = res[0];
                    cookie = res[1];
                    userAgent = res[2];
                }
            } else if ("-A".equals(tok) || "--user-agent".equals(tok)) {
                if (i + 1 < tokens.size()) userAgent = tokens.get(++i);
            } else if ("-e".equals(tok) || "--referer".equals(tok)) {
                if (i + 1 < tokens.size()) referer = tokens.get(++i);
            } else if ("-b".equals(tok) || "--cookie".equals(tok)) {
                if (i + 1 < tokens.size()) cookie = appendCookie(cookie, tokens.get(++i));
            } else if ("-k".equals(tok) || "--insecure".equals(tok)) {
                skipCert = true;
            } else if ("--url".equals(tok)) {
                if (i + 1 < tokens.size()) url = tokens.get(++i);
            } else if (CURL_SKIP_VALUE_OPTS.contains(tok)) {
                if (i + 1 < tokens.size()) i++;
            } else if (tok.startsWith("-") && !tok.startsWith("--") && tok.length() > 2) {
                // Combined short flags such as -kL, -sSLk, -Lk
                char first = tok.charAt(1);
                if (first != 'H' && first != 'A' && first != 'e' && first != 'b'
                        && first != 'x' && first != 'o' && first != 'X'
                        && first != 'd' && first != 'u' && first != 'm') {
                    if (tok.indexOf('k', 1) > 0) {
                        skipCert = true;
                    }
                }
            } else if (!tok.startsWith("-")) {
                String lower = tok.toLowerCase(java.util.Locale.ROOT);
                if (url == null && (lower.startsWith("http://") || lower.startsWith("https://")
                        || lower.startsWith("ftp://") || lower.startsWith("magnet:"))) {
                    url = tok;
                }
            }
        }
        if (TextUtils.isEmpty(url)) return null;
        return new ParsedCurl(url, referer, cookie, userAgent, extraSb.toString(), skipCert);
    }

    @NonNull
    private static String[] applyCurlHeader(@NonNull String hdr,
                                            @Nullable String referer,
                                            @Nullable String cookie,
                                            @Nullable String userAgent,
                                            @NonNull StringBuilder extraSb) {
        int colon = hdr.indexOf(':');
        if (colon > 0) {
            String k = hdr.substring(0, colon).trim();
            String v = hdr.substring(colon + 1).trim();
            if ("referer".equalsIgnoreCase(k)) {
                referer = v;
            } else if ("cookie".equalsIgnoreCase(k)) {
                cookie = appendCookie(cookie, v);
            } else if ("user-agent".equalsIgnoreCase(k)) {
                userAgent = v;
            } else if (!k.isEmpty() && !v.isEmpty()) {
                if (extraSb.length() > 0) extraSb.append('\n');
                extraSb.append(k).append(": ").append(v);
            }
        }
        return new String[]{referer, cookie, userAgent};
    }

    @Nullable
    private static String appendCookie(@Nullable String existing, @Nullable String addition) {
        if (TextUtils.isEmpty(addition)) return existing;
        String add = addition.trim();
        if (add.isEmpty()) return existing;
        if (TextUtils.isEmpty(existing)) return add;
        return existing + "; " + add;
    }

    @NonNull
    private static List<String> tokenizeShell(@NonNull String input) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        boolean ansiC = false;
        boolean escaping = false;
        int len = input.length();
        for (int i = 0; i < len; i++) {
            char c = input.charAt(i);
            if (escaping) {
                if (ansiC) {
                    switch (c) {
                        case 'n': cur.append('\n'); break;
                        case 'r': cur.append('\r'); break;
                        case 't': cur.append('\t'); break;
                        case '\'': cur.append('\''); break;
                        case '"': cur.append('"'); break;
                        case '\\': cur.append('\\'); break;
                        default: cur.append(c); break;
                    }
                } else {
                    cur.append(c);
                }
                escaping = false;
                continue;
            }
            if (c == '\\' && (quote != '\'' || ansiC)) {
                escaping = true;
                continue;
            }
            // Windows CMD caret escaping (^", ^&, ^^, ^|, ^<, ^>, ^%)
            if (c == '^' && quote != '\'' && i + 1 < len) {
                char next = input.charAt(i + 1);
                if (quote == 0 || next == '"' || next == '^' || next == '&'
                        || next == '|' || next == '<' || next == '>' || next == '%') {
                    cur.append(next);
                    i++;
                    continue;
                }
            }
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                    ansiC = false;
                } else {
                    cur.append(c);
                }
                continue;
            }
            // ANSI-C quoting: $'...'
            if (c == '$' && i + 1 < len && input.charAt(i + 1) == '\'') {
                quote = '\'';
                ansiC = true;
                i++;
                continue;
            }
            if (c == '\'' || c == '"') {
                quote = c;
                ansiC = false;
            } else if (Character.isWhitespace(c)) {
                if (cur.length() > 0) {
                    out.add(cur.toString());
                    cur.setLength(0);
                }
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }
}
