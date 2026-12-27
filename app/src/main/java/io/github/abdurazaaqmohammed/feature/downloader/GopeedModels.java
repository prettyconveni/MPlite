package io.github.abdurazaaqmohammed.feature.downloader;

import android.net.Uri;
import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.net.URLDecoder;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Gson models mirroring Gopeed v2 REST/native-bridge JSON schemas
 * (pkg/base/model.go, pkg/download/model.go, pkg/api/events.go).
 */
public final class GopeedModels {

    private GopeedModels() {}

    private static final Pattern MAGNET_DN_PATTERN = Pattern.compile("(?:[?&])dn=([^&]+)");

    public static final String STATUS_READY = "ready";
    public static final String STATUS_RUNNING = "running";
    public static final String STATUS_PAUSE = "pause";
    public static final String STATUS_WAIT = "wait";
    public static final String STATUS_ERROR = "error";
    public static final String STATUS_DONE = "done";

    public static final class ApiEnvelope<T> {
        public int code;
        public String msg;
        public T data;

        public boolean isOk() {
            return code == 0;
        }
    }

    public static final class TaskItem {
        public String id;
        public String protocol;
        public String status;
        public FetcherMeta meta;
        public Progress progress;
        public TaskError error;
        public String createdAt;
        public String updatedAt;
        public String doneAt;

        @NonNull
        public String getDisplayName() {
            if (meta != null) {
                if (meta.opts != null && !TextUtils.isEmpty(meta.opts.name)) {
                    return meta.opts.name;
                }
                if (meta.res != null) {
                    if (!TextUtils.isEmpty(meta.res.name)) {
                        return meta.res.name;
                    }
                    if (meta.res.files != null && !meta.res.files.isEmpty()) {
                        FileInfo first = meta.res.files.get(0);
                        if (first != null && !TextUtils.isEmpty(first.name)) {
                            return first.name;
                        }
                    }
                }
                if (meta.req != null && !TextUtils.isEmpty(meta.req.url)) {
                    return guessNameFromUrl(meta.req.url);
                }
            }
            return id != null ? id : "download";
        }

        @NonNull
        public String getUrl() {
            if (meta != null && meta.req != null) {
                if (!TextUtils.isEmpty(meta.req.url)) return meta.req.url;
                if (!TextUtils.isEmpty(meta.req.rawUrl)) return meta.req.rawUrl;
            }
            return "";
        }

        public long getTotalSize() {
            if (meta != null && meta.opts != null && meta.opts.selectFiles != null
                    && !meta.opts.selectFiles.isEmpty()
                    && meta.res != null && meta.res.files != null) {
                long selectedSum = 0L;
                int fileCount = meta.res.files.size();
                Set<Integer> seen = new HashSet<>();
                for (Integer idx : meta.opts.selectFiles) {
                    if (idx != null && idx >= 0 && idx < fileCount && seen.add(idx)) {
                        FileInfo f = meta.res.files.get(idx);
                        if (f != null && f.size > 0L) selectedSum += f.size;
                    }
                }
                if (selectedSum > 0L) return selectedSum;
            }
            if (meta != null && meta.res != null && meta.res.size > 0) {
                return meta.res.size;
            }
            if (meta != null && meta.res != null && meta.res.files != null) {
                long sum = 0;
                for (FileInfo f : meta.res.files) {
                    if (f != null && f.size > 0) sum += f.size;
                }
                if (sum > 0) return sum;
            }
            return 0L;
        }

        public long getDownloadedSize() {
            return progress != null ? Math.max(0L, progress.downloaded) : 0L;
        }

        public long getSpeed() {
            return progress != null ? Math.max(0L, progress.speed) : 0L;
        }

        public long getUploadSpeed() {
            return progress != null ? Math.max(0L, progress.uploadSpeed) : 0L;
        }

        public long getUploadedSize() {
            return progress != null ? Math.max(0L, progress.uploaded) : 0L;
        }

        public long getUsedTimeMs() {
            return progress != null ? Math.max(0L, progress.used) : 0L;
        }

        public long getAverageSpeed() {
            long usedMs = getUsedTimeMs();
            long dl = getDownloadedSize();
            if (usedMs <= 0L || dl <= 0L) return 0L;
            return (dl * 1000L) / usedMs;
        }

        public boolean isRangeSupported() {
            return meta != null && meta.res != null && meta.res.range;
        }

        public int getConfiguredConnections() {
            if (meta != null && meta.opts != null && meta.opts.extra instanceof Map) {
                Object val = ((Map<?, ?>) meta.opts.extra).get("connections");
                if (val instanceof Number) {
                    int n = ((Number) val).intValue();
                    if (n > 0) return n;
                }
            }
            return 0;
        }

        @NonNull
        public Map<String, String> getRequestHeaders() {
            Map<String, String> result = new java.util.LinkedHashMap<>();
            if (meta != null && meta.req != null && meta.req.extra instanceof Map) {
                Object headerObj = ((Map<?, ?>) meta.req.extra).get("header");
                if (headerObj instanceof Map) {
                    for (Map.Entry<?, ?> e : ((Map<?, ?>) headerObj).entrySet()) {
                        if (e.getKey() != null && e.getValue() != null) {
                            String k = String.valueOf(e.getKey()).trim();
                            String v = String.valueOf(e.getValue()).trim();
                            if (!k.isEmpty() && !v.isEmpty()) {
                                result.put(k, v);
                            }
                        }
                    }
                }
            }
            return result;
        }

        public int getProgressPercent() {
            if (isDone()) return 100;
            long total = getTotalSize();
            if (total <= 0L) return -1;
            long dl = getDownloadedSize();
            return (int) Math.min(100L, Math.max(0L, (dl * 100L) / total));
        }

        public boolean isBitTorrent() {
            if ("bt".equalsIgnoreCase(protocol)) return true;
            String url = getUrl().toLowerCase(Locale.ROOT);
            return url.startsWith("magnet:") || url.endsWith(".torrent");
        }

        public boolean isMultiFile() {
            return meta != null && meta.res != null && meta.res.files != null && meta.res.files.size() > 1;
        }

        public int getTotalFileCount() {
            if (meta != null && meta.res != null && meta.res.files != null) {
                return meta.res.files.size();
            }
            return 1;
        }

        public int getSelectedFileCount() {
            if (meta != null && meta.opts != null && meta.opts.selectFiles != null && !meta.opts.selectFiles.isEmpty()) {
                return meta.opts.selectFiles.size();
            }
            return getTotalFileCount();
        }

        @Nullable
        public String getSaveDir() {
            if (meta != null && meta.opts != null && !TextUtils.isEmpty(meta.opts.path)) {
                return meta.opts.path;
            }
            return null;
        }

        @Nullable
        public String getResolvedFilePath() {
            String dir = getSaveDir();
            if (TextUtils.isEmpty(dir)) return null;
            File saveDirFile = new File(dir);
            if (meta != null && meta.res != null) {
                boolean isMultiFile = meta.res.files != null && meta.res.files.size() > 1;
                if (!TextUtils.isEmpty(meta.res.name)) {
                    String folder = (meta.opts != null && !TextUtils.isEmpty(meta.opts.name))
                            ? meta.opts.name : meta.res.name;
                    File candidate = new File(saveDirFile, folder);
                    if (candidate.exists()) {
                        return candidate.getAbsolutePath();
                    }
                    if (isMultiFile) {
                        return saveDirFile.exists() ? saveDirFile.getAbsolutePath() : dir;
                    }
                }
                if (meta.res.files != null && !meta.res.files.isEmpty()) {
                    if (isMultiFile) {
                        return saveDirFile.exists() ? saveDirFile.getAbsolutePath() : dir;
                    }
                    FileInfo f = meta.res.files.get(0);
                    String fileName = (meta.opts != null && !TextUtils.isEmpty(meta.opts.name))
                            ? meta.opts.name : (f != null ? f.name : null);
                    if (!TextUtils.isEmpty(fileName)) {
                        File candidate = (f != null && !TextUtils.isEmpty(f.path))
                                ? new File(new File(saveDirFile, f.path), fileName)
                                : new File(saveDirFile, fileName);
                        if (candidate.exists()) {
                            return candidate.getAbsolutePath();
                        }
                        if (saveDirFile.exists()) {
                            return saveDirFile.getAbsolutePath();
                        }
                        return candidate.getAbsolutePath();
                    }
                }
            }
            String name = getDisplayName();
            File fallback = new File(saveDirFile, name);
            if (fallback.exists()) {
                return fallback.getAbsolutePath();
            }
            return saveDirFile.exists() ? saveDirFile.getAbsolutePath() : fallback.getAbsolutePath();
        }

        public boolean isActive() {
            return STATUS_RUNNING.equals(status) || STATUS_WAIT.equals(status) || STATUS_READY.equals(status);
        }

        public boolean isRunning() {
            return STATUS_RUNNING.equals(status);
        }

        public boolean isDone() {
            return STATUS_DONE.equals(status);
        }

        public boolean isPaused() {
            return STATUS_PAUSE.equals(status);
        }

        public boolean isError() {
            return STATUS_ERROR.equals(status);
        }

        @NonNull
        public String getErrorMessage() {
            if (error == null) return "";
            if (!TextUtils.isEmpty(error.detail)) return error.detail;
            return error.code != null ? error.code : "";
        }
    }

    public static final class FetcherMeta {
        public Request req;
        public Resource res;
        public Options opts;
    }

    public static final class Request {
        public String rawUrl;
        public String url;
        public Object extra;
        public Map<String, String> labels;
        public boolean skipVerifyCert;
    }

    public static final class Resource {
        public String name;
        public long size;
        public boolean range;
        public List<FileInfo> files;
        public String hash;
    }

    public static final class FileInfo {
        public String name;
        public String path;
        public long size;
    }

    public static final class Options {
        public String name;
        public String path;
        public List<Integer> selectFiles;
        public Object extra;
    }

    public static final class Progress {
        public long used;
        public long speed;
        public long downloaded;
        public long uploadSpeed;
        public long uploaded;
        public String extractStatus;
        public int extractProgress;
    }

    public static final class TaskError {
        public String code;
        public String detail;
    }

    public static final class ResolveResult {
        public String id;
        public Resource res;
        public String suggestedDownloadDir;
    }

    public static final class TaskEvent {
        public String type;
        public String taskId;
        public String name;
        public String error;
    }

    /**
     * Detailed task runtime stats returned by {@code GET /api/v1/tasks/{id}/stats}.
     */
    public static final class TaskStats {
        public int activePeers;
        public int connectedSeeders;
        public int connectedLeechers;
        public int totalPeers;
        public int completedPieces;
        public int pieceCount;
        public long pieceSize;
        public long downloadSpeed;
        public long uploadSpeed;
        public double seedRatio;
        public int connections;
    }

    @NonNull
    public static String sanitizeFileName(@Nullable String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c >= 0x20 && c != 0x7F && c != '/' && c != '\\') {
                sb.append(c);
            }
        }
        String s = sb.toString();
        while (s.contains("..")) {
            s = s.replace("..", "");
        }
        int start = 0;
        int end = s.length();
        while (start < end && (s.charAt(start) == '.' || s.charAt(start) == ' ')) {
            start++;
        }
        while (end > start && (s.charAt(end - 1) == '.' || s.charAt(end - 1) == ' ')) {
            end--;
        }
        s = s.substring(start, end);
        final int maxLen = 200;
        if (s.length() > maxLen) {
            int dot = s.lastIndexOf('.');
            if (dot > 0 && s.length() - dot <= 16) {
                String ext = s.substring(dot);
                int baseMax = Math.max(1, maxLen - ext.length());
                s = s.substring(0, baseMax) + ext;
            } else {
                s = s.substring(0, maxLen);
            }
            int newEnd = s.length();
            while (newEnd > 0 && (s.charAt(newEnd - 1) == '.' || s.charAt(newEnd - 1) == ' ')) {
                newEnd--;
            }
            s = s.substring(0, newEnd);
        }
        return s;
    }

    @NonNull
    public static String guessNameFromUrl(@Nullable String url) {
        if (TextUtils.isEmpty(url)) return "download";
        if (url.toLowerCase(Locale.ROOT).startsWith("magnet:")) {
            Matcher m = MAGNET_DN_PATTERN.matcher(url);
            if (m.find()) {
                String raw = m.group(1);
                if (!TextUtils.isEmpty(raw)) {
                    String decoded;
                    try {
                        decoded = URLDecoder.decode(raw, "UTF-8").trim();
                    } catch (Throwable ignored) {
                        decoded = Uri.decode(raw).trim();
                    }
                    if (!decoded.isEmpty()) return decoded;
                }
            }
            return "Magnet Download";
        }
        String clean = url;
        int q = clean.indexOf('?');
        if (q >= 0) clean = clean.substring(0, q);
        int hash = clean.indexOf('#');
        if (hash >= 0) clean = clean.substring(0, hash);
        int slash = clean.lastIndexOf('/');
        if (slash >= 0 && slash + 1 < clean.length()) {
            String candidate = Uri.decode(clean.substring(slash + 1)).trim();
            if (!candidate.isEmpty()) return candidate;
        }
        return "download";
    }
}
