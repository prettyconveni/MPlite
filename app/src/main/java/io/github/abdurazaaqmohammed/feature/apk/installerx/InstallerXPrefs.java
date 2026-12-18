// SPDX-License-Identifier: GPL-3.0-only
package io.github.abdurazaaqmohammed.feature.apk.installerx;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.preference.PreferenceManager;

import com.mplite.installerx.model.AuthorizerMode;

/**
 * Persists user-selected InstallerX backend and install option flags across sessions.
 */
public final class InstallerXPrefs {

    private static final String KEY_BACKEND = "installerx_backend_mode";
    private static final String KEY_ALLOW_DOWNGRADE = "installerx_opt_downgrade";
    private static final String KEY_ALLOW_TEST_ONLY = "installerx_opt_test_only";
    private static final String KEY_BYPASS_LOW_SDK = "installerx_opt_bypass_sdk";
    private static final String KEY_GRANT_ALL_PERMS = "installerx_opt_grant_perms";
    private static final String KEY_DONT_KILL = "installerx_opt_dont_kill";
    private static final String KEY_AUTO_DELETE = "installerx_opt_auto_delete";
    private static final String KEY_UNINSTALL_FIRST = "installerx_opt_uninstall_first";
    private static final String KEY_KEEP_DATA = "installerx_opt_keep_data";
    private static final String KEY_SILENT_BG = "installerx_opt_silent_bg";

    private InstallerXPrefs() {
    }

    private static SharedPreferences prefs(@NonNull Context context) {
        return PreferenceManager.getDefaultSharedPreferences(context.getApplicationContext());
    }

    @NonNull
    public static AuthorizerMode getAuthorizerMode(@NonNull Context context) {
        String raw = prefs(context).getString(KEY_BACKEND, null);
        if (raw != null) {
            try {
                return AuthorizerMode.valueOf(raw);
            } catch (IllegalArgumentException ignored) {
            }
        }
        return MPliteInstallerXBridge.resolveDefaultAuthorizer(context);
    }

    public static void setAuthorizerMode(@NonNull Context context, @NonNull AuthorizerMode mode) {
        prefs(context).edit().putString(KEY_BACKEND, mode.name()).apply();
    }

    public static boolean isAllowDowngrade(@NonNull Context context) {
        return prefs(context).getBoolean(KEY_ALLOW_DOWNGRADE, false);
    }

    public static void setAllowDowngrade(@NonNull Context context, boolean value) {
        prefs(context).edit().putBoolean(KEY_ALLOW_DOWNGRADE, value).apply();
    }

    public static boolean isAllowTestOnly(@NonNull Context context) {
        return prefs(context).getBoolean(KEY_ALLOW_TEST_ONLY, false);
    }

    public static void setAllowTestOnly(@NonNull Context context, boolean value) {
        prefs(context).edit().putBoolean(KEY_ALLOW_TEST_ONLY, value).apply();
    }

    public static boolean isBypassLowTargetSdk(@NonNull Context context) {
        return prefs(context).getBoolean(KEY_BYPASS_LOW_SDK, false);
    }

    public static void setBypassLowTargetSdk(@NonNull Context context, boolean value) {
        prefs(context).edit().putBoolean(KEY_BYPASS_LOW_SDK, value).apply();
    }

    public static boolean isGrantAllPermissions(@NonNull Context context) {
        return prefs(context).getBoolean(KEY_GRANT_ALL_PERMS, false);
    }

    public static void setGrantAllPermissions(@NonNull Context context, boolean value) {
        prefs(context).edit().putBoolean(KEY_GRANT_ALL_PERMS, value).apply();
    }

    public static boolean isDontKillApp(@NonNull Context context) {
        return prefs(context).getBoolean(KEY_DONT_KILL, false);
    }

    public static void setDontKillApp(@NonNull Context context, boolean value) {
        prefs(context).edit().putBoolean(KEY_DONT_KILL, value).apply();
    }

    public static boolean isAutoDeleteSource(@NonNull Context context) {
        return prefs(context).getBoolean(KEY_AUTO_DELETE, false);
    }

    public static void setAutoDeleteSource(@NonNull Context context, boolean value) {
        prefs(context).edit().putBoolean(KEY_AUTO_DELETE, value).apply();
    }

    public static boolean isUninstallFirst(@NonNull Context context) {
        return prefs(context).getBoolean(KEY_UNINSTALL_FIRST, false);
    }

    public static void setUninstallFirst(@NonNull Context context, boolean value) {
        prefs(context).edit().putBoolean(KEY_UNINSTALL_FIRST, value).apply();
    }

    public static boolean isKeepDataOnUninstall(@NonNull Context context) {
        return prefs(context).getBoolean(KEY_KEEP_DATA, false);
    }

    public static void setKeepDataOnUninstall(@NonNull Context context, boolean value) {
        prefs(context).edit().putBoolean(KEY_KEEP_DATA, value).apply();
    }

    public static boolean isSilentBackgroundInstall(@NonNull Context context) {
        return prefs(context).getBoolean(KEY_SILENT_BG, false);
    }

    public static void setSilentBackgroundInstall(@NonNull Context context, boolean value) {
        prefs(context).edit().putBoolean(KEY_SILENT_BG, value).apply();
    }
}
