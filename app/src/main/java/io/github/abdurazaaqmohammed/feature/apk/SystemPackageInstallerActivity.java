package io.github.abdurazaaqmohammed.feature.apk;

import android.content.ClipData;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.mplite.installerx.InstallerXFacade;
import com.mplite.installerx.executor.ActiveSessionRegistry;
import com.mplite.installerx.model.AuthorizerMode;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.feature.apk.installerx.InstallerXDialog;
import io.github.abdurazaaqmohammed.feature.apk.installerx.InstallerXPrefs;
import io.github.abdurazaaqmohammed.feature.apk.installerx.SilentBackgroundInstaller;
import io.github.abdurazaaqmohammed.privilege.api.PrivilegeManager;
import io.github.abdurazaaqmohammed.privilege.internal.RootManager;
import io.github.abdurazaaqmohammed.ui.common.base.BaseActivity;
import io.github.abdurazaaqmohammed.ui.common.components.MpFeedback;
import io.github.abdurazaaqmohammed.ui.viewer.SharedPathResolver;
import io.github.abdurazaaqmohammed.util.misc.AppExecutors;

/**
 * Translucent installer host for APK install intents that reach MPlite — either
 * because the user set MPlite as the default APK handler (see
 * {@link DefaultInstallerManager}) or because an Xposed module such as InxLocker
 * redirected the install here.
 *
 * <p>Handles {@code ACTION_CONFIRM_INSTALL} / {@code ACTION_CONFIRM_PERMISSIONS}
 * first to break self-hijack loops immediately, and hosts {@link InstallerXDialog}
 * directly without bouncing through {@code SharedEntryActivity}.
 */
public class SystemPackageInstallerActivity extends BaseActivity {

    private static final String ACTION_CONFIRM_INSTALL = "android.content.pm.action.CONFIRM_INSTALL";
    private static final String ACTION_CONFIRM_PERMISSIONS = "android.content.pm.action.CONFIRM_PERMISSIONS";

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        handleIncomingIntent(getIntent());
    }

    @Override
    protected void onNewIntent(@NonNull Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    private void finishCleanly() {
        if (isTaskRoot()) {
            finishAndRemoveTask();
        } else {
            finish();
        }
    }

    private void handleIncomingIntent(@Nullable Intent incoming) {
        if (incoming == null) {
            finishCleanly();
            return;
        }

        String action = incoming.getAction();
        if (ACTION_CONFIRM_INSTALL.equals(action) || ACTION_CONFIRM_PERMISSIONS.equals(action)) {
            handleConfirmInstall(incoming);
            return;
        }

        Map<String, Uri> uniqueUris = new LinkedHashMap<>();
        addUri(uniqueUris, incoming.getData());
        ClipData clip = incoming.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                ClipData.Item item = clip.getItemAt(i);
                if (item != null) {
                    addUri(uniqueUris, item.getUri());
                }
            }
        }
        try {
            Object singleStream = incoming.getParcelableExtra(Intent.EXTRA_STREAM);
            if (singleStream instanceof Uri) {
                addUri(uniqueUris, (Uri) singleStream);
            }
        } catch (Exception ignored) {
        }
        try {
            ArrayList<Uri> multiStream = incoming.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (multiStream != null) {
                for (Uri u : multiStream) {
                    addUri(uniqueUris, u);
                }
            }
        } catch (Exception ignored) {
        }

        if (uniqueUris.isEmpty()) {
            int sessionId = incoming.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1);
            if (sessionId >= 0) {
                handleConfirmInstall(incoming);
                return;
            }
            MpFeedback.show(this, getString(R.string.installer_takeover_invalid_uri), null);
            finishCleanly();
            return;
        }

        final List<Uri> targetUris = new ArrayList<>(uniqueUris.values());
        AppExecutors.io().execute(() -> {
            List<File> resolvedFiles = new ArrayList<>();
            Map<String, File> seenPaths = new LinkedHashMap<>();
            for (Uri u : targetUris) {
                for (File f : resolveOrStageUri(u)) {
                    if (f != null && f.isFile()) {
                        String key = safeCanonicalKey(f);
                        if (!seenPaths.containsKey(key)) {
                            seenPaths.put(key, f);
                            resolvedFiles.add(f);
                        }
                    }
                }
            }
            AppExecutors.runOnUiIfAlive(this, () -> {
                if (!resolvedFiles.isEmpty()) {
                    Runnable cleanup = () -> deleteManagedTakeoverFilesAsync(resolvedFiles);
                    boolean isSingleZip = resolvedFiles.size() == 1
                            && resolvedFiles.get(0).getName().toLowerCase(Locale.ROOT).endsWith(".zip");
                    if (InstallerXPrefs.isSilentBackgroundInstall(this) && !isSingleZip) {
                        SilentBackgroundInstaller.start(this, resolvedFiles, cleanup);
                    } else {
                        InstallerXDialog.show(this, resolvedFiles, () -> {
                            cleanup.run();
                            finishCleanly();
                        });
                    }
                } else {
                    MpFeedback.show(this, getString(R.string.installer_takeover_invalid_uri), null);
                    finishCleanly();
                }
            });
        });
    }

    private void handleConfirmInstall(@NonNull Intent incoming) {
        int sessionId = incoming.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1);
        if (sessionId >= 0 && ActiveSessionRegistry.isSelfSession(sessionId)) {
            // Self-hijack loop detected (SYSTEM confirmation redirected back to MPlite).
            // Signal the waiting BinderPackageInstaller and exit immediately.
            ActiveSessionRegistry.notifyLoopDetected(sessionId);
            finishCleanly();
            return;
        }

        if (sessionId >= 0) {
            final AuthorizerMode requested = InstallerXPrefs.getAuthorizerMode(this);
            AppExecutors.io().execute(() -> {
                AuthorizerMode mode = InstallerXFacade.resolveEffectiveAuthorizer(requested);
                AppExecutors.runOnUiIfAlive(this, () -> {
                    if (mode == AuthorizerMode.ROOT || mode == AuthorizerMode.SHIZUKU) {
                        InstallerXFacade.approveSession(this, sessionId, true, mode, this::finishCleanly);
                        return;
                    }
                    MpFeedback.show(this, getString(R.string.installerx_error_confirm_hijacked), null);
                    finishCleanly();
                });
            });
            return;
        }
        MpFeedback.show(this, getString(R.string.installerx_error_confirm_hijacked), null);
        finishCleanly();
    }

    private static void addUri(@NonNull Map<String, Uri> target, @Nullable Uri uri) {
        if (uri == null) return;
        String key = uri.toString();
        if (!TextUtils.isEmpty(key) && !target.containsKey(key)) {
            target.put(key, uri);
        }
    }

    @NonNull
    private static String safeCanonicalKey(@NonNull File file) {
        try {
            return file.getCanonicalPath();
        } catch (Exception ignored) {
            return file.getAbsolutePath();
        }
    }

    @NonNull
    private List<File> resolveOrStageUri(@NonNull Uri uri) {
        List<File> out = new ArrayList<>();
        String scheme = uri.getScheme();
        if ("package".equalsIgnoreCase(scheme)) {
            String pkg = uri.getSchemeSpecificPart();
            if (!TextUtils.isEmpty(pkg)) {
                try {
                    ApplicationInfo ai = getPackageManager().getApplicationInfo(pkg, 0);
                    if (ai != null) {
                        if (!TextUtils.isEmpty(ai.sourceDir)) {
                            File base = new File(ai.sourceDir);
                            if (base.isFile() && base.canRead()) {
                                out.add(base);
                            }
                        }
                        if (ai.splitSourceDirs != null) {
                            for (String splitPath : ai.splitSourceDirs) {
                                if (!TextUtils.isEmpty(splitPath)) {
                                    File split = new File(splitPath);
                                    if (split.isFile() && split.canRead()) {
                                        out.add(split);
                                    }
                                }
                            }
                        }
                    }
                } catch (Exception ignored) {
                }
            }
            return out;
        }
        if ("file".equalsIgnoreCase(scheme) && uri.getPath() != null) {
            File direct = new File(uri.getPath());
            if (direct.isFile() && direct.canRead()) {
                out.add(direct);
                return out;
            }
        }
        String resolvedOriginPath = null;
        if ("content".equalsIgnoreCase(scheme)) {
            try {
                try {
                    RootManager.getInstance(this).autoEnableRootIfAvailable();
                } catch (Exception ignored) {
                }
                String sourcePkg = detectSourcePackage(uri);
                SharedPathResolver.Result resolved = SharedPathResolver.resolve(this, uri, sourcePkg, null);
                if (resolved != null && !TextUtils.isEmpty(resolved.path) && !resolved.otherProfile) {
                    resolvedOriginPath = resolved.path;
                    if (!resolved.inaccessible) {
                        File direct = new File(resolved.path);
                        if (direct.isFile() && direct.canRead()) {
                            out.add(direct);
                            return out;
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        File staged = stageUriToCache(uri, resolvedOriginPath);
        if (staged != null && staged.isFile()) {
            if (!TextUtils.isEmpty(resolvedOriginPath)) {
                io.github.abdurazaaqmohammed.feature.apk.installerx.MPliteInstallerXBridge
                        .registerStagedOrigin(staged, resolvedOriginPath);
            }
            out.add(staged);
        }
        return out;
    }

    @Nullable
    private File stageUriToCache(@NonNull Uri uri, @Nullable String knownOriginPath) {
        String scheme = uri.getScheme();
        if ("package".equalsIgnoreCase(scheme)) {
            String pkg = uri.getSchemeSpecificPart();
            if (!TextUtils.isEmpty(pkg)) {
                try {
                    ApplicationInfo ai = getPackageManager().getApplicationInfo(pkg, 0);
                    if (ai != null && !TextUtils.isEmpty(ai.sourceDir)) {
                        File apk = new File(ai.sourceDir);
                        if (apk.isFile() && apk.canRead()) {
                            return apk;
                        }
                    }
                } catch (Exception ignored) {
                }
            }
            return null;
        }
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
        }
        // Fallback: resolve underlying on-disk path and stage via root/Shizuku when available.
        try {
            try {
                RootManager.getInstance(this).autoEnableRootIfAvailable();
            } catch (Exception ignored) {
            }
            String sourcePkg = detectSourcePackage(uri);
            SharedPathResolver.Result resolved = SharedPathResolver.resolve(this, uri, sourcePkg, null);
            if (resolved != null && !TextUtils.isEmpty(resolved.path) && !resolved.inaccessible) {
                File direct = new File(resolved.path);
                if (direct.isFile() && direct.canRead()) {
                    return direct;
                }
                if (PrivilegeManager.Files.fileOpsOn(this)) {
                    File staged = PrivilegeManager.Files.stageForRead(this, resolved.path);
                    if (staged != null && staged.isFile() && staged.canRead()) {
                        return staged;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    @Nullable
    private String detectSourcePackage(@NonNull Uri uri) {
        try {
            String auth = SharedPathResolver.stripUserFromAuthority(uri.getAuthority());
            if (!TextUtils.isEmpty(auth)
                    && !auth.startsWith("com.android.")
                    && !auth.startsWith("android.")
                    && !auth.startsWith("com.google.android.providers.")) {
                ProviderInfo pi = getPackageManager().resolveContentProvider(auth, 0);
                if (pi != null && !TextUtils.isEmpty(pi.packageName)
                        && !pi.packageName.equals(getPackageName())) {
                    return pi.packageName;
                }
            }
        } catch (Exception ignored) {
        }
        try {
            Uri ref = getReferrer();
            if (ref != null && "android-app".equals(ref.getScheme())) {
                String host = ref.getHost();
                if (!TextUtils.isEmpty(host) && !host.equals(getPackageName())
                        && !"android".equals(host) && !"com.android.intentresolver".equals(host)) {
                    return host;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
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
        String clean = ApkIconHelper.stripObfuscatedPackageSuffix(raw.replaceAll("[\\\\/:*?\"<>|]", "_"));
        String lower = clean.toLowerCase(Locale.ROOT);
        if (!lower.endsWith(".apk") && !lower.endsWith(".apks")
                && !lower.endsWith(".xapk") && !lower.endsWith(".apkm")
                && !lower.endsWith(".zip")) {
            clean = clean + ".apk";
        }
        return clean;
    }

    private void deleteManagedTakeoverFilesAsync(@NonNull List<File> files) {
        File dir = new File(getCacheDir(), "installer_takeover");
        String dirPath = dir.getAbsolutePath();
        List<File> managed = new ArrayList<>();
        for (File file : files) {
            File parent = file.getParentFile();
            if (parent != null && parent.getAbsolutePath().equals(dirPath)) {
                managed.add(file);
            }
        }
        if (!managed.isEmpty()) {
            AppExecutors.io().execute(() -> {
                for (File f : managed) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            });
        }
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
