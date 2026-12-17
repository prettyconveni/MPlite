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
import java.util.Collections;
import java.util.List;

import io.github.abdurazaaqmohammed.feature.apk.InstallerConfig;
import io.github.abdurazaaqmohammed.privilege.api.PrivilegeManager;

/**
 * Thin adapter bridging MPlite's installer entry points to the ported
 * InstallerX-Revived core engine ({@code :installerx-core}).
 */
public final class MPliteInstallerXBridge {

    private MPliteInstallerXBridge() {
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
