package io.github.abdurazaaqmohammed.feature.downloader;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.Base64;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.abdurazaaqmohammed.util.misc.AppExecutors;

/**
 * Exported entry point registered in Android's downloader / browser-handler / share chooser
 * under the label "MPlite 下载" (MPlite Download).
 *
 * Handles:
 * - {@link android.app.DownloadManager#ACTION_VIEW_DOWNLOADS} (system/browser download manager list)
 * - {@code http/https/magnet/thunder/ed2k/ftp/gopeed} VIEW intents
 * - {@code .torrent} file/content intents
 * - {@code ACTION_SEND} text links
 */
public final class MPliteDownloadReceiverActivity extends AppCompatActivity {

    private static final Pattern URL_PATTERN = Pattern.compile(
            "(?i)((?:https?|ftp|magnet|thunder|ed2k|gopeed):[^\\s<>\"'\\u4e00-\\u9fa5]+)");

    private static final long TORRENT_CACHE_TTL_MS = TimeUnit.DAYS.toMillis(7);

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        handleIncomingIntent(getIntent());
    }

    private void handleIncomingIntent(@Nullable Intent intent) {
        if (intent == null) {
            startActivity(new Intent(this, GopeedDownloaderActivity.class));
            finish();
            return;
        }
        String action = intent.getAction();
        if ("android.intent.action.VIEW_DOWNLOADS".equals(action)) {
            Intent openList = new Intent(this, GopeedDownloaderActivity.class);
            openList.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(openList);
            finish();
            return;
        }

        Uri contentUri = extractContentUri(intent);
        String fileName = extractFileName(intent);
        HashMap<String, String> headers = extractHeaders(intent);

        if (contentUri != null) {
            AppExecutors.io().execute(() -> {
                String staged = stageTorrentContentUri(contentUri);
                String fallbackUrl = TextUtils.isEmpty(staged) ? extractTextOrDirectUrl(intent) : staged;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    launchDownloader(fallbackUrl, fileName, headers);
                    finish();
                });
            });
            return;
        }

        String resolvedUrl = extractTextOrDirectUrl(intent);
        launchDownloader(resolvedUrl, fileName, headers);
        finish();
    }

    private void launchDownloader(@Nullable String resolvedUrl,
                                  @Nullable String fileName,
                                  @NonNull HashMap<String, String> headers) {
        Intent target = new Intent(this, GopeedDownloaderActivity.class);
        target.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (!TextUtils.isEmpty(resolvedUrl)) {
            target.putExtra(GopeedDownloaderActivity.EXTRA_URL, resolvedUrl);
        }
        if (!TextUtils.isEmpty(fileName)) {
            target.putExtra(GopeedDownloaderActivity.EXTRA_FILENAME, fileName);
        }
        if (!headers.isEmpty()) {
            target.putExtra(GopeedDownloaderActivity.EXTRA_HEADERS, headers);
        }
        target.putExtra(GopeedDownloaderActivity.EXTRA_OPEN_CREATE, !TextUtils.isEmpty(resolvedUrl));
        startActivity(target);
    }

    @Nullable
    private static Uri extractContentUri(@NonNull Intent intent) {
        Uri data = intent.getData();
        if (data != null && "content".equalsIgnoreCase(data.getScheme())) {
            return data;
        }
        ClipData clip = intent.getClipData();
        if (clip != null && clip.getItemCount() > 0) {
            ClipData.Item item = clip.getItemAt(0);
            if (item != null && item.getUri() != null
                    && "content".equalsIgnoreCase(item.getUri().getScheme())) {
                return item.getUri();
            }
        }
        return null;
    }

    @Nullable
    private String extractTextOrDirectUrl(@NonNull Intent intent) {
        Uri data = intent.getData();
        if (data != null) {
            String scheme = data.getScheme();
            if ("file".equalsIgnoreCase(scheme)) {
                String path = data.getPath();
                if (!TextUtils.isEmpty(path)) return path;
            } else if (!"content".equalsIgnoreCase(scheme)) {
                String raw = data.toString();
                if (!TextUtils.isEmpty(raw)) {
                    return normalizeSpecialScheme(raw.trim());
                }
            }
        }

        String text = intent.getStringExtra(Intent.EXTRA_TEXT);
        if (TextUtils.isEmpty(text)) {
            text = intent.getStringExtra("url");
        }
        if (TextUtils.isEmpty(text)) {
            text = intent.getStringExtra("download_url");
        }
        if (TextUtils.isEmpty(text)) {
            ClipData clip = intent.getClipData();
            if (clip != null && clip.getItemCount() > 0) {
                ClipData.Item item = clip.getItemAt(0);
                if (item != null) {
                    CharSequence cs = item.coerceToText(this);
                    if (cs != null) text = cs.toString();
                }
            }
        }
        if (!TextUtils.isEmpty(text)) {
            Matcher m = URL_PATTERN.matcher(text);
            if (m.find()) {
                return normalizeSpecialScheme(m.group(1).trim());
            }
        }
        return null;
    }

    @NonNull
    private static String normalizeSpecialScheme(@NonNull String raw) {
        if (raw.toLowerCase(Locale.ROOT).startsWith("thunder://")) {
            try {
                String b64 = raw.substring("thunder://".length()).trim();
                byte[] decoded = Base64.decode(b64, Base64.DEFAULT);
                String str = new String(decoded, StandardCharsets.UTF_8);
                if (str.startsWith("AA") && str.endsWith("ZZ") && str.length() > 4) {
                    return str.substring(2, str.length() - 2);
                }
            } catch (Throwable ignored) {
            }
        }
        return raw;
    }

    private static void cleanupOldTorrents(@NonNull File dir) {
        File[] files = dir.listFiles();
        if (files == null) return;
        long cutoff = System.currentTimeMillis() - TORRENT_CACHE_TTL_MS;
        for (File f : files) {
            if (f != null && f.isFile()) {
                long modified = f.lastModified();
                if (modified > 0L && modified < cutoff) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
        }
    }

    @Nullable
    private String stageTorrentContentUri(@NonNull Uri uri) {
        try {
            File dir = new File(getCacheDir(), "gopeed_torrents");
            if (!dir.exists()) dir.mkdirs();
            cleanupOldTorrents(dir);
            File out = new File(dir, "incoming_" + System.currentTimeMillis() + ".torrent");
            try (InputStream in = getContentResolver().openInputStream(uri);
                 FileOutputStream fos = new FileOutputStream(out)) {
                if (in == null) return null;
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) {
                    fos.write(buf, 0, n);
                }
            }
            return out.getAbsolutePath();
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Nullable
    private static String extractFileName(@NonNull Intent intent) {
        String[] keys = {
                "filename", "file_name", "name", "title",
                Intent.EXTRA_TITLE, Intent.EXTRA_SUBJECT,
                "com.android.extra.FILENAME"
        };
        for (String key : keys) {
            String val = intent.getStringExtra(key);
            if (!TextUtils.isEmpty(val)) {
                String trimmed = val.trim();
                if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
                    return trimmed;
                }
            }
        }
        return null;
    }

    @NonNull
    private static HashMap<String, String> extractHeaders(@NonNull Intent intent) {
        HashMap<String, String> headers = new HashMap<>();
        putIfPresent(headers, "User-Agent", intent.getStringExtra("User-Agent"));
        putIfPresent(headers, "User-Agent", intent.getStringExtra("user_agent"));
        putIfPresent(headers, "User-Agent", intent.getStringExtra("useragent"));
        putIfPresent(headers, "Referer", intent.getStringExtra("Referer"));
        putIfPresent(headers, "Referer", intent.getStringExtra("referer"));
        putIfPresent(headers, "Cookie", intent.getStringExtra("Cookie"));
        putIfPresent(headers, "Cookie", intent.getStringExtra("cookie"));
        putIfPresent(headers, "Cookie", intent.getStringExtra("cookies"));

        Bundle headerBundle = intent.getBundleExtra("headers");
        if (headerBundle == null) headerBundle = intent.getBundleExtra("com.android.browser.headers");
        if (headerBundle != null) {
            for (String key : headerBundle.keySet()) {
                Object val = headerBundle.get(key);
                if (val instanceof String && !TextUtils.isEmpty((String) val)) {
                    headers.put(key, ((String) val).trim());
                }
            }
        }

        String[] headerArray = intent.getStringArrayExtra("headers");
        if (headerArray != null) {
            for (String line : headerArray) {
                if (line == null) continue;
                int colon = line.indexOf(':');
                if (colon > 0 && colon + 1 < line.length()) {
                    headers.put(line.substring(0, colon).trim(), line.substring(colon + 1).trim());
                }
            }
        }
        return headers;
    }

    private static void putIfPresent(@NonNull HashMap<String, String> map,
                                     @NonNull String key, @Nullable String value) {
        if (!TextUtils.isEmpty(value) && !map.containsKey(key)) {
            map.put(key, value.trim());
        }
    }

    @Nullable
    public static String readClipboardUrl(@NonNull Context context) {
        try {
            ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) return null;
            ClipData clip = cm.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) return null;
            CharSequence cs = clip.getItemAt(0).coerceToText(context);
            if (cs == null) return null;
            Matcher m = URL_PATTERN.matcher(cs.toString());
            if (m.find()) {
                return normalizeSpecialScheme(m.group(1).trim());
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}
