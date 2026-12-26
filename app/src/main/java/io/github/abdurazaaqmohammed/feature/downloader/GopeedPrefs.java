package io.github.abdurazaaqmohammed.feature.downloader;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;
import android.text.TextUtils;

import androidx.annotation.NonNull;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Persistent preferences for the integrated Gopeed multi-threaded downloader.
 * Covers general settings, HTTP/SOCKS5 proxy, BitTorrent/magnet options, and UI sort state.
 */
public final class GopeedPrefs {

    private static final String PREF_NAME = "mplite_gopeed_prefs";
    private static final String KEY_DOWNLOAD_DIR = "download_dir";
    private static final String KEY_CONNECTIONS = "connections";
    private static final String KEY_MAX_RUNNING = "max_running";
    private static final String KEY_MAX_RETRIES = "max_retries";
    private static final String KEY_USER_AGENT = "user_agent";
    private static final String KEY_AUTO_START = "auto_start_tasks";
    private static final String KEY_AUTO_CATEGORIZE = "auto_categorize";
    private static final String KEY_AUTO_EXTRACT = "auto_extract";
    private static final String KEY_DELETE_AFTER_EXTRACT = "delete_after_extract";
    private static final String KEY_USE_SERVER_CTIME = "use_server_ctime";
    private static final String KEY_SMART_CONNECTIONS = "smart_connections";
    private static final String KEY_WIFI_ONLY = "wifi_only";
    private static final String KEY_AUTO_RESUME_NETWORK = "auto_resume_network";

    // Proxy
    private static final String KEY_PROXY_ENABLE = "proxy_enable";
    private static final String KEY_PROXY_SCHEME = "proxy_scheme";
    private static final String KEY_PROXY_HOST = "proxy_host";
    private static final String KEY_PROXY_USR = "proxy_usr";
    private static final String KEY_PROXY_PWD = "proxy_pwd";

    // BitTorrent
    private static final String KEY_BT_LISTEN_PORT = "bt_listen_port";
    private static final String KEY_BT_AUTO_TORRENT = "bt_auto_torrent";
    private static final String KEY_BT_DELETE_TORRENT = "bt_delete_torrent";
    private static final String KEY_BT_SEED_KEEP = "bt_seed_keep";
    private static final String KEY_BT_SEED_RATIO = "bt_seed_ratio";
    private static final String KEY_BT_SEED_TIME = "bt_seed_time";
    private static final String KEY_BT_TRACKERS = "bt_trackers";

    // UI state
    private static final String KEY_SORT_MODE = "ui_sort_mode";

    public static final int DEFAULT_CONNECTIONS = 32;
    public static final int DEFAULT_MAX_RUNNING = 5;
    public static final int DEFAULT_MAX_RETRIES = 8;
    public static final String DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";

    public static final int SORT_NEWEST = 0;
    public static final int SORT_OLDEST = 1;
    public static final int SORT_NAME = 2;
    public static final int SORT_SIZE = 3;
    public static final int SORT_PROGRESS = 4;

    public static final String BUILTIN_PUBLIC_TRACKERS =
            "udp://tracker.opentrackr.org:1337/announce\n"
                    + "udp://open.stealth.si:80/announce\n"
                    + "udp://tracker.torrent.eu.org:451/announce\n"
                    + "udp://tracker.bittor.pw:1337/announce\n"
                    + "udp://public.popcorn-tracker.org:6969/announce\n"
                    + "udp://tracker.dler.org:6969/announce\n"
                    + "udp://exodus.desync.com:6969/announce\n"
                    + "udp://open.demonii.com:1337/announce\n"
                    + "https://tracker.tamersunion.org:443/announce\n"
                    + "https://tracker.gbitt.info:443/announce";

    private GopeedPrefs() {}

    private static SharedPreferences prefs(@NonNull Context context) {
        return context.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    @NonNull
    public static String getDefaultDownloadDir() {
        File downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        File mpliteDir = new File(downloads, "MPlite");
        return mpliteDir.getAbsolutePath();
    }

    @NonNull
    public static String getDownloadDir(@NonNull Context context) {
        String saved = prefs(context).getString(KEY_DOWNLOAD_DIR, null);
        if (TextUtils.isEmpty(saved)) {
            return getDefaultDownloadDir();
        }
        return saved.trim();
    }

    public static void setDownloadDir(@NonNull Context context, @NonNull String dir) {
        String value = TextUtils.isEmpty(dir) ? getDefaultDownloadDir() : dir.trim();
        prefs(context).edit().putString(KEY_DOWNLOAD_DIR, value).apply();
    }

    public static int getConnections(@NonNull Context context) {
        int v = prefs(context).getInt(KEY_CONNECTIONS, DEFAULT_CONNECTIONS);
        return Math.max(1, Math.min(256, v));
    }

    public static void setConnections(@NonNull Context context, int connections) {
        int clamped = Math.max(1, Math.min(256, connections));
        prefs(context).edit().putInt(KEY_CONNECTIONS, clamped).apply();
    }

    public static int getMaxRunning(@NonNull Context context) {
        int v = prefs(context).getInt(KEY_MAX_RUNNING, DEFAULT_MAX_RUNNING);
        return Math.max(1, Math.min(20, v));
    }

    public static void setMaxRunning(@NonNull Context context, int maxRunning) {
        int clamped = Math.max(1, Math.min(20, maxRunning));
        prefs(context).edit().putInt(KEY_MAX_RUNNING, clamped).apply();
    }

    public static int getMaxRetries(@NonNull Context context) {
        int v = prefs(context).getInt(KEY_MAX_RETRIES, DEFAULT_MAX_RETRIES);
        return Math.max(0, Math.min(50, v));
    }

    public static void setMaxRetries(@NonNull Context context, int retries) {
        int clamped = Math.max(0, Math.min(50, retries));
        prefs(context).edit().putInt(KEY_MAX_RETRIES, clamped).apply();
    }

    @NonNull
    public static String getUserAgent(@NonNull Context context) {
        String ua = prefs(context).getString(KEY_USER_AGENT, null);
        return TextUtils.isEmpty(ua) ? DEFAULT_USER_AGENT : ua;
    }

    public static void setUserAgent(@NonNull Context context, @NonNull String ua) {
        String value = TextUtils.isEmpty(ua) ? DEFAULT_USER_AGENT : ua.trim();
        prefs(context).edit().putString(KEY_USER_AGENT, value).apply();
    }

    public static boolean isAutoStartTasks(@NonNull Context context) {
        return prefs(context).getBoolean(KEY_AUTO_START, false);
    }

    public static void setAutoStartTasks(@NonNull Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_AUTO_START, enabled).apply();
    }

    public static boolean isAutoCategorize(@NonNull Context context) {
        return prefs(context).getBoolean(KEY_AUTO_CATEGORIZE, false);
    }

    public static void setAutoCategorize(@NonNull Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_AUTO_CATEGORIZE, enabled).apply();
    }

    public static boolean isAutoExtract(@NonNull Context context) {
        return prefs(context).getBoolean(KEY_AUTO_EXTRACT, false);
    }

    public static void setAutoExtract(@NonNull Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_AUTO_EXTRACT, enabled).apply();
    }

    public static boolean isDeleteAfterExtract(@NonNull Context context) {
        return prefs(context).getBoolean(KEY_DELETE_AFTER_EXTRACT, false);
    }

    public static void setDeleteAfterExtract(@NonNull Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_DELETE_AFTER_EXTRACT, enabled).apply();
    }

    public static boolean isUseServerCtime(@NonNull Context context) {
        return prefs(context).getBoolean(KEY_USE_SERVER_CTIME, false);
    }

    public static void setUseServerCtime(@NonNull Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_USE_SERVER_CTIME, enabled).apply();
    }

    public static boolean isSmartConnections(@NonNull Context context) {
        return prefs(context).getBoolean(KEY_SMART_CONNECTIONS, true);
    }

    public static void setSmartConnections(@NonNull Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_SMART_CONNECTIONS, enabled).apply();
    }

    public static boolean isWifiOnly(@NonNull Context context) {
        return prefs(context).getBoolean(KEY_WIFI_ONLY, false);
    }

    public static void setWifiOnly(@NonNull Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_WIFI_ONLY, enabled).apply();
    }

    public static boolean isAutoResumeNetwork(@NonNull Context context) {
        return prefs(context).getBoolean(KEY_AUTO_RESUME_NETWORK, true);
    }

    public static void setAutoResumeNetwork(@NonNull Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_AUTO_RESUME_NETWORK, enabled).apply();
    }

    /**
     * Recommends an optimal thread count based on file size and Range support.
     * Avoids connection handshake overhead on tiny files and avoids server 429s
     * when HTTP Range is unsupported.
     */
    public static int recommendConnections(long fileSizeBytes, boolean rangeSupported, int userDefault) {
        if (!rangeSupported) return 1;
        int base = Math.max(1, Math.min(256, userDefault));
        if (fileSizeBytes <= 0L) return base;
        if (fileSizeBytes < 2L * 1024L * 1024L) {
            return Math.min(base, 4);
        }
        if (fileSizeBytes < 32L * 1024L * 1024L) {
            return Math.min(base, 16);
        }
        if (fileSizeBytes < 256L * 1024L * 1024L) {
            return Math.min(base, 32);
        }
        return base;
    }

    // --- Proxy ---

    public static boolean isProxyEnabled(@NonNull Context context) {
        return prefs(context).getBoolean(KEY_PROXY_ENABLE, false);
    }

    public static void setProxyEnabled(@NonNull Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_PROXY_ENABLE, enabled).apply();
    }

    @NonNull
    public static String getProxyScheme(@NonNull Context context) {
        String s = prefs(context).getString(KEY_PROXY_SCHEME, "http");
        return TextUtils.isEmpty(s) ? "http" : s;
    }

    public static void setProxyScheme(@NonNull Context context, @NonNull String scheme) {
        prefs(context).edit().putString(KEY_PROXY_SCHEME, TextUtils.isEmpty(scheme) ? "http" : scheme.trim()).apply();
    }

    @NonNull
    public static String getProxyHost(@NonNull Context context) {
        String h = prefs(context).getString(KEY_PROXY_HOST, "");
        return h != null ? h.trim() : "";
    }

    public static void setProxyHost(@NonNull Context context, @NonNull String host) {
        prefs(context).edit().putString(KEY_PROXY_HOST, host.trim()).apply();
    }

    @NonNull
    public static String getProxyUsr(@NonNull Context context) {
        String u = prefs(context).getString(KEY_PROXY_USR, "");
        return u != null ? u.trim() : "";
    }

    public static void setProxyUsr(@NonNull Context context, @NonNull String usr) {
        prefs(context).edit().putString(KEY_PROXY_USR, usr.trim()).apply();
    }

    @NonNull
    public static String getProxyPwd(@NonNull Context context) {
        String p = prefs(context).getString(KEY_PROXY_PWD, "");
        return p != null ? p : "";
    }

    public static void setProxyPwd(@NonNull Context context, @NonNull String pwd) {
        prefs(context).edit().putString(KEY_PROXY_PWD, pwd).apply();
    }

    // --- BitTorrent ---

    public static int getBtListenPort(@NonNull Context context) {
        int port = prefs(context).getInt(KEY_BT_LISTEN_PORT, 0);
        return Math.max(0, Math.min(65535, port));
    }

    public static void setBtListenPort(@NonNull Context context, int port) {
        int clamped = Math.max(0, Math.min(65535, port));
        prefs(context).edit().putInt(KEY_BT_LISTEN_PORT, clamped).apply();
    }

    public static boolean isBtAutoTorrent(@NonNull Context context) {
        return prefs(context).getBoolean(KEY_BT_AUTO_TORRENT, true);
    }

    public static void setBtAutoTorrent(@NonNull Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_BT_AUTO_TORRENT, enabled).apply();
    }

    public static boolean isBtDeleteTorrentAfterDownload(@NonNull Context context) {
        return prefs(context).getBoolean(KEY_BT_DELETE_TORRENT, false);
    }

    public static void setBtDeleteTorrentAfterDownload(@NonNull Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_BT_DELETE_TORRENT, enabled).apply();
    }

    public static boolean isBtSeedKeep(@NonNull Context context) {
        return prefs(context).getBoolean(KEY_BT_SEED_KEEP, false);
    }

    public static void setBtSeedKeep(@NonNull Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_BT_SEED_KEEP, enabled).apply();
    }

    public static float getBtSeedRatio(@NonNull Context context) {
        float r = prefs(context).getFloat(KEY_BT_SEED_RATIO, 0f);
        return Math.max(0f, r);
    }

    public static void setBtSeedRatio(@NonNull Context context, float ratio) {
        prefs(context).edit().putFloat(KEY_BT_SEED_RATIO, Math.max(0f, ratio)).apply();
    }

    public static int getBtSeedTime(@NonNull Context context) {
        return Math.max(0, prefs(context).getInt(KEY_BT_SEED_TIME, 0));
    }

    public static void setBtSeedTime(@NonNull Context context, int minutes) {
        prefs(context).edit().putInt(KEY_BT_SEED_TIME, Math.max(0, minutes)).apply();
    }

    @NonNull
    public static String getBtTrackersRaw(@NonNull Context context) {
        String raw = prefs(context).getString(KEY_BT_TRACKERS, "");
        return raw != null ? raw : "";
    }

    public static void setBtTrackersRaw(@NonNull Context context, @NonNull String raw) {
        prefs(context).edit().putString(KEY_BT_TRACKERS, raw.trim()).apply();
    }

    @NonNull
    public static List<String> getBtTrackersList(@NonNull Context context) {
        String raw = getBtTrackersRaw(context);
        List<String> list = new ArrayList<>();
        if (TextUtils.isEmpty(raw)) return list;
        for (String line : raw.split("[\\r\\n,]+")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                list.add(trimmed);
            }
        }
        return list;
    }

    // --- UI Sort ---

    public static int getSortMode(@NonNull Context context) {
        return prefs(context).getInt(KEY_SORT_MODE, SORT_NEWEST);
    }

    public static void setSortMode(@NonNull Context context, int mode) {
        prefs(context).edit().putInt(KEY_SORT_MODE, mode).apply();
    }
}
