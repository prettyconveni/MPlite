package io.github.abdurazaaqmohammed.feature.downloader;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.util.Base64;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import io.github.abdurazaaqmohammed.ui.common.base.BaseActivity;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.abdurazaaqmohammed.MPManager.R;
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
public final class MPliteDownloadReceiverActivity extends BaseActivity {

    @Override
    protected boolean themeAppliesSystemBars() {
        return false;
    }

    private static final Pattern URL_PATTERN = Pattern.compile(
            "(?i)((?:https?|ftp|magnet|thunder|ed2k|gopeed):[^\\s<>\"'\\u4e00-\\u9fa5]+)");

    private static final long TORRENT_CACHE_TTL_MS = TimeUnit.DAYS.toMillis(7);
    private static final long MAX_TORRENT_BYTES = 32L * 1024L * 1024L;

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
                boolean rejectedTorrent = TextUtils.isEmpty(staged) && TextUtils.isEmpty(fallbackUrl);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (rejectedTorrent) {
                        Toast.makeText(this,
                                getString(R.string.gopeed_resolve_failed, "Invalid .torrent (<=32MB)"),
                                Toast.LENGTH_LONG).show();
                        finish();
                        return;
                    }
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
                String safePath = validateExternalTorrentPath(data.getPath());
                if (!TextUtils.isEmpty(safePath)) return safePath;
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

    @Nullable
    private String validateExternalTorrentPath(@Nullable String path) {
        if (TextUtils.isEmpty(path)) return null;
        String trimmed = path.trim();
        if (!trimmed.toLowerCase(Locale.ROOT).endsWith(".torrent")) {
            return null;
        }
        try {
            File file = new File(trimmed);
            String canonical = file.getCanonicalPath();
            String canonicalLower = canonical.toLowerCase(Locale.ROOT);
            if (!canonicalLower.endsWith(".torrent")) {
                return null;
            }
            if (canonicalLower.startsWith("/data/data/")
                    || canonicalLower.startsWith("/data/user/")
                    || canonicalLower.startsWith("/data/user_de/")) {
                return null;
            }
            File dataDir = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N
                    ? getDataDir()
                    : (getApplicationInfo() != null && !TextUtils.isEmpty(getApplicationInfo().dataDir)
                    ? new File(getApplicationInfo().dataDir)
                    : null);
            if (dataDir != null) {
                String privateRoot = dataDir.getCanonicalPath();
                if (!privateRoot.endsWith(File.separator)) {
                    privateRoot = privateRoot + File.separator;
                }
                if (canonical.equals(dataDir.getCanonicalPath()) || canonical.startsWith(privateRoot)) {
                    return null;
                }
            }
            return canonical;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean hasAllowedDownloadScheme(@NonNull String url) {
        String lower = url.toLowerCase(Locale.ROOT);
        return lower.startsWith("http://")
                || lower.startsWith("https://")
                || lower.startsWith("ftp://")
                || lower.startsWith("magnet:")
                || lower.startsWith("ed2k://");
    }

    @Nullable
    static String normalizeSpecialScheme(@NonNull String raw) {
        return normalizeSpecialScheme(raw, 0);
    }

    @Nullable
    private static String normalizeSpecialScheme(@NonNull String raw, int depth) {
        if (depth > 2) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return null;
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("thunder://")) {
            try {
                String b64 = trimmed.substring("thunder://".length()).trim();
                byte[] decoded = Base64.decode(b64, Base64.DEFAULT);
                String str = new String(decoded, StandardCharsets.UTF_8);
                if (str.startsWith("AA") && str.endsWith("ZZ") && str.length() > 4) {
                    String inner = str.substring(2, str.length() - 2).trim();
                    return hasAllowedDownloadScheme(inner) ? inner : null;
                }
            } catch (Throwable ignored) {
            }
            return null;
        }
        if (lower.startsWith("gopeed://")) {
            try {
                Uri deepUri = Uri.parse(trimmed);
                String inner = deepUri.getQueryParameter("url");
                if (TextUtils.isEmpty(inner)) inner = deepUri.getQueryParameter("uri");
                if (TextUtils.isEmpty(inner)) inner = deepUri.getQueryParameter("link");
                if (TextUtils.isEmpty(inner)) inner = deepUri.getQueryParameter("target");
                if (!TextUtils.isEmpty(inner)) {
                    String normalized = normalizeSpecialScheme(inner.trim(), depth + 1);
                    if (!TextUtils.isEmpty(normalized) && hasAllowedDownloadScheme(normalized)) {
                        return normalized;
                    }
                }
            } catch (Throwable ignored) {
            }
            return null;
        }
        return trimmed;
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
        File out = null;
        try {
            String mime = getContentResolver().getType(uri);
            boolean mimeOk = mime != null && "application/x-bittorrent".equalsIgnoreCase(mime.trim());
            String displayName = null;
            long reportedSize = -1L;
            try (Cursor cursor = getContentResolver().query(
                    uri,
                    new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE},
                    null, null, null)) {
                if (cursor != null && cursor.moveToFirst()) {
                    int nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        displayName = cursor.getString(nameIdx);
                    }
                    int sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE);
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        reportedSize = cursor.getLong(sizeIdx);
                    }
                }
            } catch (Throwable ignored) {
            }
            if (TextUtils.isEmpty(displayName)) {
                displayName = uri.getLastPathSegment();
            }
            boolean extOk = displayName != null
                    && displayName.trim().toLowerCase(Locale.ROOT).endsWith(".torrent");
            if (!mimeOk && !extOk) {
                return null;
            }
            if (reportedSize > MAX_TORRENT_BYTES) {
                return null;
            }

            File dir = new File(getCacheDir(), "gopeed_torrents");
            if (!dir.exists()) dir.mkdirs();
            cleanupOldTorrents(dir);
            out = new File(dir, "incoming_" + System.currentTimeMillis() + ".torrent");
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) return null;
                byte[] buf = new byte[16384];
                int firstRead = in.read(buf);
                if (firstRead <= 0 || buf[0] != 'd') {
                    return null;
                }
                long total = firstRead;
                if (total > MAX_TORRENT_BYTES) {
                    return null;
                }
                try (FileOutputStream fos = new FileOutputStream(out)) {
                    fos.write(buf, 0, firstRead);
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        total += n;
                        if (total > MAX_TORRENT_BYTES) {
                            fos.close();
                            //noinspection ResultOfMethodCallIgnored
                            out.delete();
                            return null;
                        }
                        fos.write(buf, 0, n);
                    }
                }
            }
            return out.getAbsolutePath();
        } catch (Throwable ignored) {
            if (out != null && out.exists()) {
                //noinspection ResultOfMethodCallIgnored
                out.delete();
            }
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
                    String sanitized = GopeedModels.sanitizeFileName(trimmed);
                    if (!sanitized.isEmpty()) {
                        return sanitized;
                    }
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
    public static String readClipboardRawText(@NonNull Context context) {
        try {
            ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) return null;
            ClipData clip = cm.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) return null;
            CharSequence cs = clip.getItemAt(0).coerceToText(context);
            return cs != null ? cs.toString() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Nullable
    public static String readClipboardUrl(@NonNull Context context) {
        String text = readClipboardRawText(context);
        if (TextUtils.isEmpty(text)) return null;
        Matcher m = URL_PATTERN.matcher(text);
        if (m.find()) {
            return normalizeSpecialScheme(m.group(1).trim());
        }
        return null;
    }
}
