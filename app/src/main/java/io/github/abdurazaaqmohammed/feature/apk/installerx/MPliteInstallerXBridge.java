// SPDX-License-Identifier: GPL-3.0-only
package io.github.abdurazaaqmohammed.feature.apk.installerx;

import android.app.Activity;
import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.mplite.installerx.model.AuthorizerMode;
import com.mplite.installerx.model.ContainerType;
import com.mplite.installerx.model.InstallOptions;
import com.mplite.installerx.model.RootMode;
import com.mplite.installerx.parser.ContainerAnalyzer;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import io.github.abdurazaaqmohammed.feature.apk.InstallerConfig;
import io.github.abdurazaaqmohammed.privilege.api.PrivilegeManager;

/**
 * Thin adapter bridging MPlite's installer entry points to the ported
 * InstallerX-Revived core engine ({@code :installerx-core}).
 */
public final class MPliteInstallerXBridge {

    private static final String SIBLING_STAGE_DIR = "installerx_siblings";
    private static final int MAX_PRIVILEGED_SIBLINGS = 32;
    private static final long MAX_SINGLE_SIBLING_BYTES = 512L * 1024L * 1024L;
    private static final long SIBLING_CACHE_TTL_MS = 2L * 60L * 60L * 1000L;
    private static final Map<String, String> STAGED_APK_ORIGINS = new ConcurrentHashMap<>();

    static {
        installSiblingProvider();
    }

    private MPliteInstallerXBridge() {
    }

    public static void installSiblingProvider() {
        ContainerAnalyzer.INSTANCE.setSiblingApkProvider(
                (context, primaryFile, targetPackageName, targetVersionCode) ->
                        discoverReadableSiblings(context, primaryFile, targetPackageName, targetVersionCode)
        );
    }

    public static void registerStagedOrigin(@Nullable File stagedFile, @Nullable String originPath) {
        if (stagedFile == null || originPath == null || originPath.trim().isEmpty()) return;
        String key = safeCanonicalPath(stagedFile);
        STAGED_APK_ORIGINS.put(key, originPath.trim());
    }

    @Nullable
    public static String resolveOriginPath(@Nullable File file) {
        if (file == null) return null;
        String key = safeCanonicalPath(file);
        String mapped = STAGED_APK_ORIGINS.get(key);
        if (mapped != null && !mapped.trim().isEmpty()) {
            return mapped;
        }
        String stagedOrigin = PrivilegeManager.Staging.originOf(file);
        if (stagedOrigin != null && !stagedOrigin.trim().isEmpty()) {
            return stagedOrigin;
        }
        return file.getAbsolutePath();
    }

    public static void cleanupSiblingStaging(@NonNull Context context, long maxAgeMs) {
        File root = new File(context.getCacheDir(), SIBLING_STAGE_DIR);
        if (!root.isDirectory()) return;
        long cutoff = System.currentTimeMillis() - Math.max(0L, maxAgeMs);
        File[] children = root.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isDirectory()) {
                if (child.lastModified() < cutoff) {
                    deleteRecursively(child);
                }
            } else if (child.isFile() && child.lastModified() < cutoff) {
                //noinspection ResultOfMethodCallIgnored
                child.delete();
            }
        }
    }

    @NonNull
    private static List<File> discoverReadableSiblings(@NonNull Context context,
                                                       @NonNull File primaryFile,
                                                       @NonNull String targetPackageName,
                                                       long targetVersionCode) {
        String originPath = resolveOriginPath(primaryFile);
        if (originPath == null || originPath.trim().isEmpty()) {
            return Collections.emptyList();
        }
        File originFile = new File(originPath);
        File originDir = originFile.getParentFile();
        if (originDir == null) {
            return Collections.emptyList();
        }
        String originDirAbs = originDir.getAbsolutePath();
        String primaryName = originFile.getName();
        String primaryCanonical = safeCanonicalPath(primaryFile);

        // 1. If primary was staged to cache from a readable directory, scan the origin dir directly.
        if (originDir.isDirectory() && originDir.canRead()) {
            File[] listed = originDir.listFiles();
            if (listed != null && listed.length > 0) {
                List<File> direct = new ArrayList<>();
                for (File f : listed) {
                    if (f == null || !f.isFile() || !f.canRead()) continue;
                    String lower = f.getName().toLowerCase(Locale.ROOT);
                    if (!lower.endsWith(".apk")) continue;
                    if (safeCanonicalPath(f).equals(primaryCanonical)) continue;
                    if (f.getAbsolutePath().equals(originPath)) continue;
                    direct.add(f);
                    if (direct.size() >= MAX_PRIVILEGED_SIBLINGS) break;
                }
                if (!direct.isEmpty()) {
                    return direct;
                }
            }
        }

        // 2. Otherwise use Root/Shizuku to list and stage sibling APKs from restricted directories.
        if (!PrivilegeManager.Files.fileOpsOn(context)) {
            return Collections.emptyList();
        }
        File[] remoteEntries = PrivilegeManager.Files.listWithStat(context, originDirAbs);
        if (remoteEntries == null || remoteEntries.length == 0) {
            return Collections.emptyList();
        }

        List<File> candidates = new ArrayList<>();
        for (File entry : remoteEntries) {
            if (entry == null || entry.isDirectory()) continue;
            String name = entry.getName();
            if (name.equals(primaryName)) continue;
            String lower = name.toLowerCase(Locale.ROOT);
            if (!lower.endsWith(".apk")) continue;
            long len = entry.length();
            if (len > MAX_SINGLE_SIBLING_BYTES) continue;
            candidates.add(entry);
        }
        if (candidates.isEmpty()) {
            return Collections.emptyList();
        }

        candidates.sort(Comparator
                .comparingInt((File f) -> siblingPriority(f.getName()))
                .thenComparingLong(File::length));

        cleanupSiblingStaging(context, SIBLING_CACHE_TTL_MS);
        String sessionKey = Integer.toHexString((originDirAbs + "|" + targetPackageName + "|" + targetVersionCode).hashCode());
        File stageDir = new File(new File(context.getCacheDir(), SIBLING_STAGE_DIR), sessionKey);
        if (!stageDir.exists() && !stageDir.mkdirs()) {
            return Collections.emptyList();
        }

        List<File> stagedOut = new ArrayList<>();
        int count = Math.min(candidates.size(), MAX_PRIVILEGED_SIBLINGS);
        for (int i = 0; i < count; i++) {
            File remote = candidates.get(i);
            String remoteName = remote.getName();
            String safeName = remoteName.replaceAll("[\\\\/:*?\"<>|]", "_");
            String srcAbs = new File(originDirAbs, remoteName).getAbsolutePath();
            File dst = new File(stageDir, safeName);
            if (dst.isFile() && dst.canRead() && dst.length() > 0L) {
                stagedOut.add(dst);
                continue;
            }
            try {
                PrivilegeManager.Files.stageFile(context, srcAbs, dst);
                if (dst.isFile() && dst.canRead() && dst.length() > 0L) {
                    registerStagedOrigin(dst, srcAbs);
                    stagedOut.add(dst);
                }
            } catch (Throwable ignored) {
                if (dst.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    dst.delete();
                }
            }
        }
        return stagedOut;
    }

    private static int siblingPriority(@NonNull String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.startsWith("split_config.") || lower.startsWith("config.") || lower.contains("split")) {
            return 0;
        }
        if (lower.equals("base.apk") || lower.startsWith("base-")) {
            return 1;
        }
        return 2;
    }

    @NonNull
    private static String safeCanonicalPath(@NonNull File file) {
        try {
            return file.getCanonicalPath();
        } catch (Throwable ignored) {
            return file.getAbsolutePath();
        }
    }

    private static void deleteRecursively(@NonNull File f) {
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) {
                if (c.isDirectory()) {
                    deleteRecursively(c);
                } else {
                    //noinspection ResultOfMethodCallIgnored
                    c.delete();
                }
            }
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    public static void installFile(@NonNull Activity activity, @NonNull File file) {
        installFile(activity, file, null);
    }

    public static void installFile(@NonNull Activity activity,
                                   @NonNull File file,
                                   @Nullable Runnable onDismiss) {
        if (activity.isFinishing() || activity.isDestroyed()) {
            if (onDismiss != null) onDismiss.run();
            return;
        }
        InstallerXDialog.show(activity, Collections.singletonList(file), onDismiss);
    }

    public static void installFiles(@NonNull Activity activity, @NonNull List<File> files) {
        if (activity.isFinishing() || activity.isDestroyed() || files.isEmpty()) return;
        InstallerXDialog.show(activity, files);
    }

    public static boolean isModuleZip(@Nullable File file) {
        if (file == null || !file.isFile()) return false;
        ContainerType type = ContainerAnalyzer.INSTANCE.detectContainerType(file);
        return type == ContainerType.MODULE_ZIP || type == ContainerType.MIXED_MODULE_APK;
    }

    @NonNull
    public static AuthorizerMode resolveDefaultAuthorizer(@NonNull Context context) {
        PrivilegeManager.Backend active = PrivilegeManager.active(context);
        if (active == PrivilegeManager.Backend.ROOT) {
            return AuthorizerMode.ROOT;
        }
        if (active == PrivilegeManager.Backend.SHIZUKU) {
            return AuthorizerMode.SHIZUKU;
        }
        return AuthorizerMode.AUTO;
    }

    static void applyFontTree(@NonNull android.view.View view) {
        if (view instanceof android.widget.TextView) {
            android.widget.TextView tv = (android.widget.TextView) view;
            if (tv.getTypeface() != android.graphics.Typeface.MONOSPACE) {
                io.github.abdurazaaqmohammed.ui.common.util.AppFont.applyTo(tv);
            }
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup vg = (android.view.ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                applyFontTree(vg.getChildAt(i));
            }
        }
    }

    @NonNull
    public static InstallOptions buildDefaultOptions(@NonNull Context context,
                                                     @NonNull AuthorizerMode mode,
                                                     boolean allowDowngrade,
                                                     boolean allowTestOnly,
                                                     boolean bypassLowTargetSdk,
                                                     boolean grantAllPermissions,
                                                     boolean dontKillApp,
                                                     boolean autoDeleteSource,
                                                     boolean uninstallFirst,
                                                     boolean keepDataOnUninstall) {
        String installerPkg = InstallerConfig.resolveInstallerPackageName(context);
        return new InstallOptions(
                mode,
                allowDowngrade,
                allowTestOnly,
                bypassLowTargetSdk,
                grantAllPermissions,
                dontKillApp,
                false,
                installerPkg,
                autoDeleteSource,
                uninstallFirst,
                keepDataOnUninstall,
                RootMode.AUTO
        );
    }
}
