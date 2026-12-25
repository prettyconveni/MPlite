package io.github.abdurazaaqmohammed.feature.downloader;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;
import android.text.TextUtils;

import androidx.annotation.NonNull;

import java.io.File;

/**
 * Persistent preferences for the integrated Gopeed multi-threaded downloader.
 */
public final class GopeedPrefs {

    private static final String PREF_NAME = "mplite_gopeed_prefs";
    private static final String KEY_DOWNLOAD_DIR = "download_dir";
    private static final String KEY_CONNECTIONS = "connections";
    private static final String KEY_MAX_RUNNING = "max_running";
    private static final String KEY_USER_AGENT = "user_agent";

    public static final int DEFAULT_CONNECTIONS = 16;
    public static final int DEFAULT_MAX_RUNNING = 5;
    public static final String DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";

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

    @NonNull
    public static String getUserAgent(@NonNull Context context) {
        String ua = prefs(context).getString(KEY_USER_AGENT, null);
        return TextUtils.isEmpty(ua) ? DEFAULT_USER_AGENT : ua;
    }

    public static void setUserAgent(@NonNull Context context, @NonNull String ua) {
        String value = TextUtils.isEmpty(ua) ? DEFAULT_USER_AGENT : ua.trim();
        prefs(context).edit().putString(KEY_USER_AGENT, value).apply();
    }
}
