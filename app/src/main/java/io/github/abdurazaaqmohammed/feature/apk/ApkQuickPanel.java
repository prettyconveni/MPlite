package io.github.abdurazaaqmohammed.feature.apk;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.text.TextUtils;
import android.view.View;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.button.MaterialButton;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.util.misc.AppExecutors;

/**
 * Package card for {@code SharedEntryActivity}: shows what the shared APK is and
 * installs it.
 *
 * <p>Why it exists instead of inline code in the activity: the activity is
 * already ~1500 lines and this panel needs its own background work (manifest
 * parse, signature verification, installed-version comparison) plus a cancel
 * token so a fast re-selection cannot paint stale data.
 *
 * <p>Everything reuses the app's own install stack:
 * {@link ApkInfoLoader} for label/version/SDK/signature,
 * {@link ApkInstallAnalysis} for the installed-vs-candidate comparison, and
 * {@link ApkInstallDialogHelper} for the actual install (root/Shizuku with a
 * plain-intent fallback).
 */
public final class ApkQuickPanel {

    public interface IconListener {
        void onIconLoaded(@Nullable Uri uri, @NonNull Drawable icon);
    }

    private final Activity activity;
    private final View card;
    private final TextView statusView;
    private final TextView metaView;
    private final TextView signatureView;
    private final TextView permissionView;
    private final TextView hintView;
    private final MaterialButton installButton;
    @Nullable
    private final MaterialButton silentInstallButton;
    @Nullable
    private IconListener iconListener;
    @Nullable
    private Uri currentUri;

    @Nullable
    private File apkFile;
    @Nullable
    private File splitArchive;
    @Nullable
    private List<File> batchFiles;
    @Nullable
    private String displayName;
    @Nullable
    private ApkInfoLoader loader;
    /** Invalidates callbacks from a previous selection. */
    private int generation;
    /** Caches content:// URIs already staged to app cache so re-binds do not re-copy. */
    private final Map<String, File> stagedByUri = new HashMap<>();
    @Nullable
    private String stagingUriKey;

    public ApkQuickPanel(@NonNull Activity activity, @NonNull View card,
                         @NonNull TextView statusView, @NonNull TextView metaView,
                         @NonNull TextView signatureView, @NonNull TextView permissionView,
                         @NonNull MaterialButton installButton, @NonNull TextView hintView) {
        this(activity, card, statusView, metaView, signatureView, permissionView,
                installButton, null, hintView);
    }

    public ApkQuickPanel(@NonNull Activity activity, @NonNull View card,
                         @NonNull TextView statusView, @NonNull TextView metaView,
                         @NonNull TextView signatureView, @NonNull TextView permissionView,
                         @NonNull MaterialButton installButton,
                         @Nullable MaterialButton silentInstallButton,
                         @NonNull TextView hintView) {
        this.activity = activity;
        this.card = card;
        this.statusView = statusView;
        this.metaView = metaView;
        this.signatureView = signatureView;
        this.permissionView = permissionView;
        this.installButton = installButton;
        this.silentInstallButton = silentInstallButton;
        this.hintView = hintView;
        installButton.setOnClickListener(v -> install());
        if (silentInstallButton != null) {
            silentInstallButton.setOnClickListener(v -> silentInstall());
        }
    }

    public void setIconListener(@Nullable IconListener listener) {
        this.iconListener = listener;
    }

    /**
     * Shows the card when the selection is an installable package.
     *
     * @param file     resolved on-disk file, or null when no readable path is known
     * @param name     display name used to detect the package kind
     * @param mime     intent mime, may be null
     */
    public void bind(@Nullable File file, @Nullable String name, @Nullable String mime) {
        bind(file, null, name, mime);
    }

    /**
     * Shows the card when the selection is an installable package.
     *
     * <p>When {@code file} is null or unreadable in the app sandbox (for example
     * a file inside another app's {@code Android/data/<pkg>/} directory), falls
     * back to staging {@code uri} via {@link ContentResolver} so APK details and
     * installation still work seamlessly.
     */
    public void bind(@Nullable File file, @Nullable Uri uri, @Nullable String name, @Nullable String mime) {
        bind(file, uri, name, mime, null);
    }

    public void bind(@Nullable File file, @Nullable Uri uri, @Nullable String name, @Nullable String mime, @Nullable String originPath) {
        int kind = kindOf(name, mime);
        if (kind == KIND_NONE) {
            hide();
            return;
        }
        String uriKey = uri != null ? uri.toString() : null;
        File usable = (file != null && file.isFile() && file.canRead()) ? file : null;
        if (usable == null && uriKey != null) {
            File cached = stagedByUri.get(uriKey);
            if (cached != null && cached.isFile() && cached.canRead()) {
                usable = cached;
                if (originPath != null && !originPath.trim().isEmpty()) {
                    io.github.abdurazaaqmohammed.feature.apk.installerx.MPliteInstallerXBridge.registerStagedOrigin(cached, originPath);
                }
            }
        }
        // If we are already staging this exact URI, avoid canceling and restarting the copy.
        if (usable == null && uriKey != null && uriKey.equals(stagingUriKey)) {
            return;
        }

        generation++;
        int token = generation;
        stagingUriKey = null;
        if (loader != null) {
            loader.cancel();
            loader = null;
        }
        apkFile = kind == KIND_APK ? usable : null;
        splitArchive = kind == KIND_SPLIT ? usable : null;
        displayName = name;
        currentUri = uri;

        card.setVisibility(View.VISIBLE);
        installButton.setVisibility(View.VISIBLE);
        if (silentInstallButton != null) silentInstallButton.setVisibility(View.VISIBLE);
        statusView.setText(R.string.shared_entry_apk_status_new);
        metaView.setText("");
        signatureView.setVisibility(View.GONE);
        permissionView.setText("");
        hintView.setVisibility(View.GONE);
        setInstallButtonsEnabled(true);

        if (usable == null) {
            if (uri != null) {
                stagingUriKey = uriKey;
                setInstallButtonsEnabled(false);
                metaView.setText(R.string.installerx_analyzing);
                stageContentUri(uri, uriKey, name, kind, token, originPath);
                return;
            }
            metaView.setText(R.string.shared_entry_apk_parse_failed);
            setInstallButtonsEnabled(false);
            hintView.setVisibility(View.VISIBLE);
            hintView.setText(R.string.shared_entry_apk_need_path);
            return;
        }

        if (kind == KIND_SPLIT) {
            installButton.setText(R.string.shared_entry_apk_install);
            loadSplitSummary(usable, token);
            return;
        }
        installButton.setText(R.string.shared_entry_apk_install);
        loadApkDetails(usable, token);
    }

    private void stageContentUri(@NonNull Uri uri,
                                 @NonNull String uriKey,
                                 @Nullable String name,
                                 int kind,
                                 int token,
                                 @Nullable String originPath) {
        AppExecutors.io().execute(() -> {
            File staged = copyUriToCache(uri, name, kind);
            if ((staged == null || !staged.isFile() || !staged.canRead())
                    && originPath != null && !originPath.trim().isEmpty()
                    && io.github.abdurazaaqmohammed.privilege.api.PrivilegeManager.Files.fileOpsOn(activity)) {
                try {
                    staged = io.github.abdurazaaqmohammed.privilege.api.PrivilegeManager.Files
                            .stageForRead(activity, originPath);
                } catch (Throwable ignored) {
                }
            }
            if (staged != null && originPath != null && !originPath.trim().isEmpty()) {
                io.github.abdurazaaqmohammed.feature.apk.installerx.MPliteInstallerXBridge.registerStagedOrigin(staged, originPath);
            }
            final File finalStaged = staged;
            AppExecutors.runOnUiIfAlive(activity, () -> {
                if (uriKey.equals(stagingUriKey)) {
                    stagingUriKey = null;
                }
                if (token != generation) return;
                if (finalStaged == null || !finalStaged.isFile() || !finalStaged.canRead()) {
                    metaView.setText(R.string.shared_entry_apk_parse_failed);
                    setInstallButtonsEnabled(false);
                    hintView.setVisibility(View.VISIBLE);
                    hintView.setText(R.string.shared_entry_apk_need_path);
                    return;
                }
                stagedByUri.put(uriKey, finalStaged);
                apkFile = kind == KIND_APK ? finalStaged : null;
                splitArchive = kind == KIND_SPLIT ? finalStaged : null;
                setInstallButtonsEnabled(true);
                installButton.setText(R.string.shared_entry_apk_install);
                if (kind == KIND_SPLIT) {
                    loadSplitSummary(finalStaged, token);
                } else {
                    loadApkDetails(finalStaged, token);
                }
            });
        });
    }

    @Nullable
    private File copyUriToCache(@NonNull Uri uri, @Nullable String name, int kind) {
        File dir = new File(activity.getCacheDir(), "shared_entry_apk");
        if (!dir.exists() && !dir.mkdirs()) return null;
        long cutoff = System.currentTimeMillis() - 6L * 60L * 60L * 1000L;
        File[] existing = dir.listFiles();
        if (existing != null) {
            for (File f : existing) {
                if (f.isFile() && f.lastModified() < cutoff) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
        }
        String safe = (name == null || name.trim().isEmpty())
                ? ("shared_" + Math.abs(uri.toString().hashCode()) + (kind == KIND_SPLIT ? ".apks" : ".apk"))
                : ApkIconHelper.stripObfuscatedPackageSuffix(name.replaceAll("[\\\\/:*?\"<>|]", "_"));
        String lower = safe.toLowerCase(Locale.ROOT);
        if (!lower.endsWith(".apk") && !lower.endsWith(".apks")
                && !lower.endsWith(".xapk") && !lower.endsWith(".apkm")) {
            safe = safe + (kind == KIND_SPLIT ? ".apks" : ".apk");
        }
        File out = new File(dir, Math.abs(uri.toString().hashCode()) + "_" + safe);
        ContentResolver resolver = activity.getContentResolver();
        try (InputStream in = resolver.openInputStream(uri);
             FileOutputStream fos = new FileOutputStream(out, false)) {
            if (in == null) return null;
            byte[] buf = new byte[32768];
            int n;
            while ((n = in.read(buf)) != -1) {
                fos.write(buf, 0, n);
            }
            fos.flush();
            return out.length() > 0 ? out : null;
        } catch (Throwable ignored) {
            //noinspection ResultOfMethodCallIgnored
            out.delete();
            return null;
        }
    }

    public void hide() {
        generation++;
        stagingUriKey = null;
        if (loader != null) {
            loader.cancel();
            loader = null;
        }
        apkFile = null;
        splitArchive = null;
        currentUri = null;
        card.setVisibility(View.GONE);
        installButton.setVisibility(View.GONE);
        if (silentInstallButton != null) silentInstallButton.setVisibility(View.GONE);
        hintView.setVisibility(View.GONE);
    }

    // ------------------------------------------------------------- detection --

    private static final int KIND_NONE = 0;
    private static final int KIND_APK = 1;
    private static final int KIND_SPLIT = 2;

    private static int kindOf(@Nullable String name, @Nullable String mime) {
        String lower = name == null ? "" : ApkIconHelper.stripObfuscatedPackageSuffix(name).toLowerCase(Locale.ROOT);
        if (lower.endsWith(".apks") || lower.endsWith(".xapk") || lower.endsWith(".apkm")) {
            return KIND_SPLIT;
        }
        if (lower.endsWith(".apk")) return KIND_APK;
        return "application/vnd.android.package-archive".equalsIgnoreCase(mime) ? KIND_APK : KIND_NONE;
    }

    // --------------------------------------------------------------- loading --

    private void loadApkDetails(@NonNull File apk, int token) {
        final Uri boundUri = currentUri;
        ApkInfoLoader localLoader = new ApkInfoLoader(activity, apk, new ApkInfoLoader.Listener() {
            @Override
            public void onBasic(ApkInfoLoader.Basic basic) {
                if (token != generation) return;
                AppExecutors.runOnUiIfAlive(activity, () -> {
                    if (token != generation) return;
                    metaView.setText(buildMeta(basic, apk));
                    if (basic.icon != null && iconListener != null) {
                        iconListener.onIconLoaded(boundUri, basic.icon);
                    }
                });
                if (basic.icon == null && iconListener != null) {
                    AppExecutors.io().execute(() -> {
                        Drawable fallback = null;
                        try {
                            fallback = ApkIconHelper.getApkIcon(activity, apk.getAbsolutePath());
                        } catch (Throwable ignored) {
                        }
                        if (fallback == null || token != generation) return;
                        Drawable finalFallback = fallback;
                        AppExecutors.runOnUiIfAlive(activity, () -> {
                            if (token != generation || iconListener == null) return;
                            iconListener.onIconLoaded(boundUri, finalFallback);
                        });
                    });
                }
            }

            @Override
            public void onEntries(int entryCount) {
            }

            @Override
            public void onSignature(String label, boolean analyzed, String certSha256, boolean clickable) {
                if (token != generation) return;
                AppExecutors.runOnUiIfAlive(activity, () -> {
                    if (token != generation) return;
                    String schemes = TextUtils.isEmpty(label)
                            ? activity.getString(R.string.shared_entry_apk_unknown) : label;
                    String sha = TextUtils.isEmpty(certSha256)
                            ? activity.getString(R.string.shared_entry_apk_unknown) : certSha256;
                    signatureView.setVisibility(View.VISIBLE);
                    signatureView.setText(activity.getString(R.string.shared_entry_apk_signature, schemes, sha));
                });
            }

            @Override
            public void onProtection(boolean protectedApk, String summary) {
            }

            @Override
            public void onNative(boolean il2cpp, boolean nativeLibs, boolean flutter) {
            }

            @Override
            public void onInvalid() {
                if (token != generation) return;
                AppExecutors.runOnUiIfAlive(activity, () -> {
                    if (token != generation) return;
                    metaView.setText(R.string.shared_entry_apk_parse_failed);
                    installButton.setEnabled(true);
                });
            }
        });
        loader = localLoader;
        localLoader.start();

        // Installed-vs-candidate comparison and permission/ABI facts are cheap
        // enough to run right after, but must not block the UI.
        AppExecutors.io().execute(() -> {
            String status = null;
            String permissions = null;
            try {
                ApkInstallAnalysis analysis = ApkInstallAnalysis.analyze(activity, apk);
                status = describe(analysis);
            } catch (Throwable ignored) {
            }
            try {
                permissions = permissionSummary(apk);
            } catch (Throwable ignored) {
            }
            String finalStatus = status;
            String finalPermissions = permissions;
            if (token != generation) return;
            AppExecutors.runOnUiIfAlive(activity, () -> {
                if (token != generation) return;
                if (finalStatus != null) statusView.setText(finalStatus);
                if (finalPermissions != null) permissionView.setText(finalPermissions);
            });
        });
    }

    /** Comparison against the installed copy, phrased for the card header. */
    @NonNull
    private String describe(@NonNull ApkInstallAnalysis analysis) {
        if (analysis.signerRelation == ApkInstallAnalysis.SIGNER_DIFFERENT) {
            return activity.getString(R.string.shared_entry_apk_status_signer_mismatch);
        }
        if (!analysis.installed) {
            return activity.getString(R.string.shared_entry_apk_status_new);
        }
        String installed = TextUtils.isEmpty(analysis.installedVersionName)
                ? activity.getString(R.string.shared_entry_apk_unknown) : analysis.installedVersionName;
        String candidate = TextUtils.isEmpty(analysis.versionName)
                ? activity.getString(R.string.shared_entry_apk_unknown) : analysis.versionName;
        switch (analysis.versionRelation) {
            case ApkInstallAnalysis.VERSION_NEWER:
                return activity.getString(R.string.shared_entry_apk_status_upgrade, installed, candidate);
            case ApkInstallAnalysis.VERSION_OLDER:
                return activity.getString(R.string.shared_entry_apk_status_downgrade, installed, candidate);
            case ApkInstallAnalysis.VERSION_SAME:
                return activity.getString(R.string.shared_entry_apk_status_same, installed);
            default:
                return activity.getString(R.string.shared_entry_apk_status_reinstall, candidate);
        }
    }

    @NonNull
    private String buildMeta(@NonNull ApkInfoLoader.Basic basic, @NonNull File apk) {
        List<String> rows = new ArrayList<>();
        rows.add(activity.getString(R.string.shared_entry_apk_meta_package) + ": "
                + (TextUtils.isEmpty(basic.packageName)
                ? activity.getString(R.string.shared_entry_apk_unknown) : basic.packageName));
        String version = TextUtils.isEmpty(basic.versionName)
                ? String.valueOf(basic.versionCode) : basic.versionName + " (" + basic.versionCode + ")";
        rows.add(activity.getString(R.string.shared_entry_apk_meta_version) + ": " + version);
        rows.add(activity.getString(R.string.shared_entry_apk_meta_sdk) + ": "
                + (basic.minSdk > 0 ? basic.minSdk : "?") + " → " + basic.targetSdk);
        rows.add(activity.getString(R.string.shared_entry_apk_meta_size) + ": "
                + android.text.format.Formatter.formatShortFileSize(activity, apk.length()));
        String abis = abiSummary(apk);
        if (!TextUtils.isEmpty(abis)) {
            rows.add(activity.getString(R.string.shared_entry_apk_meta_abi) + ": " + abis);
        }
        return TextUtils.join("\n", rows);
    }

    /** Reads the manifest directly: PackageManager needs a readable path too. */
    @Nullable
    private String permissionSummary(@NonNull File apk) {
        try {
            PackageManager pm = activity.getPackageManager();
            PackageInfo info = pm.getPackageArchiveInfo(apk.getPath(), PackageManager.GET_PERMISSIONS);
            if (info == null || info.requestedPermissions == null) return null;
            int total = info.requestedPermissions.length;
            int dangerous = 0;
            for (String permission : info.requestedPermissions) {
                try {
                    android.content.pm.PermissionInfo pi = pm.getPermissionInfo(permission, 0);
                    if ((pi.protectionLevel & android.content.pm.PermissionInfo.PROTECTION_DANGEROUS) != 0) {
                        dangerous++;
                    }
                } catch (Throwable ignored) {
                }
            }
            return activity.getString(R.string.shared_entry_apk_meta_permissions) + ": " + total
                    + (dangerous > 0 ? " (" + dangerous + "\u26a0)" : "");
        } catch (Throwable t) {
            return null;
        }
    }

    /** ABI list straight from the zip, so split/empty payloads are visible too. */
    @Nullable
    private static String abiSummary(@NonNull File apk) {
        TreeSet<String> abis = new TreeSet<>();
        try (ZipFile zip = new ZipFile(apk)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                String path = entries.nextElement().getName();
                if (!path.startsWith("lib/")) continue;
                int slash = path.indexOf('/', 4);
                if (slash > 4) abis.add(path.substring(4, slash));
            }
        } catch (Throwable ignored) {
        }
        return abis.isEmpty() ? null : TextUtils.join(", ", abis);
    }

    private void loadSplitSummary(@NonNull File archive, int token) {
        final Uri boundUri = currentUri;
        AppExecutors.io().execute(() -> {
            int count = 0;
            try (ZipFile zip = new ZipFile(archive)) {
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    String path = entries.nextElement().getName();
                    if (path.toLowerCase(Locale.ROOT).endsWith(".apk")) count++;
                }
            } catch (Throwable ignored) {
            }
            Drawable icon = null;
            try {
                icon = ApkIconHelper.getApkIcon(activity, archive.getAbsolutePath());
            } catch (Throwable ignored) {
            }
            int finalCount = count;
            Drawable finalIcon = icon;
            if (token != generation) return;
            AppExecutors.runOnUiIfAlive(activity, () -> {
                if (token != generation) return;
                metaView.setText(activity.getString(R.string.shared_entry_apk_meta_size) + ": "
                        + android.text.format.Formatter.formatShortFileSize(activity, archive.length()));
                installButton.setText(activity.getString(R.string.shared_entry_apk_install_splits, finalCount));
                setInstallButtonsEnabled(finalCount > 0);
                if (finalIcon != null && iconListener != null) {
                    iconListener.onIconLoaded(boundUri, finalIcon);
                }
                if (finalCount == 0) {
                    hintView.setVisibility(View.VISIBLE);
                    hintView.setText(R.string.shared_entry_apk_extract_failed);
                }
            });
        });
    }

    // ---------------------------------------------------------------- install --

    public void setBatchFiles(@Nullable List<File> files) {
        if (files != null && files.size() > 1) {
            this.batchFiles = new ArrayList<>(files);
        } else {
            this.batchFiles = null;
        }
    }

    private void setInstallButtonsEnabled(boolean enabled) {
        installButton.setEnabled(enabled);
        if (silentInstallButton != null) {
            silentInstallButton.setEnabled(enabled);
        }
    }

    private void install() {
        if (!installButton.isEnabled()) return;
        if (batchFiles != null && batchFiles.size() > 1) {
            setInstallButtonsEnabled(false);
            io.github.abdurazaaqmohammed.feature.apk.installerx.MPliteInstallerXBridge
                    .installFiles(activity, new ArrayList<>(batchFiles));
            setInstallButtonsEnabled(true);
            return;
        }
        File target = (splitArchive != null && splitArchive.isFile())
                ? splitArchive
                : (apkFile != null && apkFile.isFile() ? apkFile : null);
        if (target == null) return;
        setInstallButtonsEnabled(false);
        io.github.abdurazaaqmohammed.feature.apk.installerx.MPliteInstallerXBridge
                .installFile(activity, target, () -> {
                    if (!activity.isFinishing() && !activity.isDestroyed()) {
                        setInstallButtonsEnabled(true);
                    }
                });
    }

    private void silentInstall() {
        if (silentInstallButton != null && !silentInstallButton.isEnabled()) return;
        if (batchFiles != null && batchFiles.size() > 1) {
            setInstallButtonsEnabled(false);
            io.github.abdurazaaqmohammed.feature.apk.installerx.SilentBackgroundInstaller
                    .start(activity, new ArrayList<>(batchFiles), null);
            return;
        }
        File target = (splitArchive != null && splitArchive.isFile())
                ? splitArchive
                : (apkFile != null && apkFile.isFile() ? apkFile : null);
        if (target == null) return;
        setInstallButtonsEnabled(false);
        io.github.abdurazaaqmohammed.feature.apk.installerx.SilentBackgroundInstaller
                .start(activity, target);
    }

    private void installSplitArchive(@NonNull File archive) {
        io.github.abdurazaaqmohammed.feature.apk.installerx.MPliteInstallerXBridge.installFile(activity, archive);
    }

    private static void deleteChildren(@NonNull File dir) {
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            //noinspection ResultOfMethodCallIgnored
            child.delete();
        }
    }
}
