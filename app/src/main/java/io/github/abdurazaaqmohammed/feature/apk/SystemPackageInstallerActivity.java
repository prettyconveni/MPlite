package io.github.abdurazaaqmohammed.feature.apk;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.Locale;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.ui.viewer.SharedEntryActivity;
import io.github.abdurazaaqmohammed.util.misc.AppExecutors;

/**
 * Headless relay for install intents that reached this app — either because the
 * user picked it in the system resolver and tapped "Always" (see
 * {@link DefaultInstallerManager}), or because an Xposed module such as InxLocker
 * redirected the install here.
 *
 * <p>Deliberately a plain {@link Activity} with the translucent manifest theme:
 * it never inflates a layout, and going through {@code BaseActivity} would
 * reinstall the opaque app theme (ThemeRegistry.applySaved) before the window
 * is created, which is exactly the flash this relay must not show.
 */
public class SystemPackageInstallerActivity extends Activity {

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        handleIncomingIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    private void handleIncomingIntent(@Nullable Intent incoming) {
        if (incoming == null) {
            finish();
            return;
        }
        Uri dataUri = incoming.getData();
        if (dataUri == null) {
            Object stream = incoming.getParcelableExtra(Intent.EXTRA_STREAM);
            if (stream instanceof Uri) {
                dataUri = (Uri) stream;
            }
        }
        if (dataUri == null) {
            // No APK URI (e.g. a session-confirmation Intent): nothing to stage.
            // A Toast is used instead of the app's Snackbar helper because this
            // window is translucent and finishes immediately.
            Toast.makeText(this, R.string.installer_takeover_invalid_uri, Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        final Uri targetUri = dataUri;
        final String mime = incoming.getType();
        AppExecutors.io().execute(() -> {
            File stagedFile = stageUriToCache(targetUri);
            AppExecutors.runOnUiIfAlive(this, () -> {
                Intent forward = new Intent(this, SharedEntryActivity.class);
                forward.setAction(Intent.ACTION_VIEW);
                String resolvedMime = !TextUtils.isEmpty(mime)
                        ? mime
                        : "application/vnd.android.package-archive";
                if (stagedFile != null && stagedFile.isFile()) {
                    forward.setDataAndType(Uri.fromFile(stagedFile), resolvedMime);
                } else {
                    forward.setDataAndType(targetUri, resolvedMime);
                    forward.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                }
                startActivity(forward);
                finish();
            });
        });
    }

    @Nullable
    private File stageUriToCache(@NonNull Uri uri) {
        String scheme = uri.getScheme();
        if ("file".equalsIgnoreCase(scheme) && uri.getPath() != null) {
            File direct = new File(uri.getPath());
            if (direct.canRead()) {
                return direct;
            }
        }

        ContentResolver resolver = getContentResolver();
        String fileName = queryDisplayName(resolver, uri);
        if (TextUtils.isEmpty(fileName)) {
            fileName = "staged_" + System.currentTimeMillis() + ".apk";
        }
        fileName = sanitizeFileName(fileName);

        File dir = new File(getCacheDir(), "installer_takeover");
        if (!dir.exists() && !dir.mkdirs()) {
            return null;
        }
        cleanOldStagedFiles(dir);

        File outFile = new File(dir, System.currentTimeMillis() + "_" + fileName);
        try (InputStream in = resolver.openInputStream(uri);
             FileOutputStream out = new FileOutputStream(outFile, false)) {
            if (in == null) return null;
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            out.flush();
            return outFile;
        } catch (Exception ignored) {
            //noinspection ResultOfMethodCallIgnored
            outFile.delete();
            return null;
        }
    }

    @Nullable
    private static String queryDisplayName(@NonNull ContentResolver resolver, @NonNull Uri uri) {
        try (Cursor cursor = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    return cursor.getString(idx);
                }
            }
        } catch (Exception ignored) {
        }
        return uri.getLastPathSegment();
    }

    @NonNull
    private static String sanitizeFileName(@NonNull String raw) {
        String clean = raw.replaceAll("[\\\\/:*?\"<>|]", "_");
        String lower = clean.toLowerCase(Locale.ROOT);
        if (!lower.endsWith(".apk") && !lower.endsWith(".apks")
                && !lower.endsWith(".xapk") && !lower.endsWith(".apkm")) {
            clean = clean + ".apk";
        }
        return clean;
    }

    private static void cleanOldStagedFiles(@NonNull File dir) {
        File[] files = dir.listFiles();
        if (files == null) return;
        long cutoff = System.currentTimeMillis() - 6L * 60L * 60L * 1000L;
        for (File f : files) {
            if (f.isFile() && f.lastModified() < cutoff) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
    }
}
