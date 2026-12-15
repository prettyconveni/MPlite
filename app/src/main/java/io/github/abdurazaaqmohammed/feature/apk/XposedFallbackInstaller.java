package io.github.abdurazaaqmohammed.feature.apk;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.provider.Settings;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Fallback path for ROMs that pin APK intents in framework code: ship the
 * {@code InxLocker} Xposed module inside this APK and offer to install it.
 *
 * <p>This is deliberately the <em>fallback</em>, not the default. The primary
 * switch ({@link DefaultInstallerManager}) touches nothing but a resolver
 * preference, works without Xposed and needs no reboot. InxLocker exists for the
 * cases where the resolver never shows up because the OEM routes installs
 * itself — there, hooking the framework is the only option left.
 *
 * <p>The bundled binary is unmodified, taken from the upstream GPL-3.0 project
 * (see {@code assets/inxlocker-NOTICE.txt} for version, source URL and licence).
 * Installation is the only thing this class does: activating an Xposed module and
 * picking its scope is LSPosed's job, so the UI hands over to the LSPosed manager
 * right after a successful install.
 */
public final class XposedFallbackInstaller {

    private static final String TAG = DefaultInstallerManager.TAG;

    /** Upstream application id of InxLocker. */
    public static final String LOCKER_PKG = "io.github.chimio.inxlocker";
    /** Asset file name of the bundled, unmodified module APK. */
    public static final String LOCKER_ASSET = "inxlocker.apk";
    /** Version of the bundled binary; bump together with the asset. */
    public static final String LOCKER_VERSION = "1.6.75";
    /** Upstream project, shown in the card so the source stays reachable. */
    public static final String LOCKER_SOURCE = "https://github.com/Chimioo/InxLocker";

    /** LSPosed manager, the only manager this module is documented to work with. */
    public static final String LSPOSED_PKG = "org.lsposed.manager";
    private static final String LSPOSED_MAIN =
            "org.lsposed.manager.ui.activity.MainActivity";

    private static final String STAGING_PATH = "/data/local/tmp/mplite_inxlocker.apk";

    private XposedFallbackInstaller() {}

    // ------------------------------------------------------------------ state ----

    public static boolean isLockerInstalled(@NonNull Context context) {
        return packageInfo(context, LOCKER_PKG) != null;
    }

    @Nullable
    public static String installedLockerVersion(@NonNull Context context) {
        PackageInfo info = packageInfo(context, LOCKER_PKG);
        if (info == null) return null;
        String name = info.versionName;
        if (name != null) return name;
        // getLongVersionCode() is API 28+; minSdk here is 23.
        return String.valueOf(android.os.Build.VERSION.SDK_INT >= 28
                ? info.getLongVersionCode()
                : info.versionCode);
    }

    public static boolean isLsposedInstalled(@NonNull Context context) {
        return packageInfo(context, LSPOSED_PKG) != null;
    }

    /** Module directories the KernelSU/APatch packaging of LSPosed uses. */
    private static final String[] LSPOSED_MODULE_DIRS = {
            "/data/adb/modules/zygisk_lsposed",
            "/data/adb/modules/riru_lsposed",
            "/data/adb/modules/lsposed",
    };
    private static final String LSPOSED_DAEMON_DIR = "/data/adb/lspd";

    /** LSPosed 2.x opens its module-hosted manager through this secret code. */
    private static final String LSPOSED_SECRET_CODE = "android_secret_code://5776733";

    /** How the framework is present on this device. */
    public enum FrameworkState {
        /** No manager package and no module directory: nothing to hook with. */
        ABSENT,
        /** A regular manager package is installed. */
        MANAGER,
        /**
         * The module is installed and the framework hosts the manager itself, so
         * there is no launcher icon to start; LSPosed 2.x reaches it through a
         * secret-code broadcast.
         */
        PARASITIC
    }

    @NonNull
    public static FrameworkState frameworkState(@NonNull Context context) {
        if (isLsposedInstalled(context)) return FrameworkState.MANAGER;
        return lsposedModuleInstalled(context) ? FrameworkState.PARASITIC : FrameworkState.ABSENT;
    }

    private static boolean lsposedModuleInstalled(@NonNull Context context) {
        if (!DefaultInstallerManager.hasRoot(context)) return false;
        StringBuilder probe = new StringBuilder();
        for (String dir : LSPOSED_MODULE_DIRS) {
            probe.append("[ -d ").append(dir).append(" ] && exit 0\n");
        }
        probe.append("[ -d ").append(LSPOSED_DAEMON_DIR).append(" ] && exit 0\nexit 1\n");
        return DefaultInstallerManager.runRoot(context, probe.toString(), 10).success;
    }

    /** Version the module reports in its {@code module.prop}, or null. */
    @Nullable
    public static String lsposedModuleVersion(@NonNull Context context) {
        if (!DefaultInstallerManager.hasRoot(context)) return null;
        StringBuilder script = new StringBuilder();
        for (String dir : LSPOSED_MODULE_DIRS) {
            script.append("[ -f ").append(dir).append("/module.prop ] && grep '^version=' ")
                    .append(dir).append("/module.prop && exit 0\n");
        }
        script.append("exit 1\n");
        DefaultInstallerManager.CommandResult res =
                DefaultInstallerManager.runRoot(context, script.toString(), 10);
        if (!res.success) return null;
        for (String line : res.output.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("version=")) {
                String version = trimmed.substring("version=".length()).trim();
                return version.isEmpty() ? null : version;
            }
        }
        return null;
    }

    /**
     * Starts the LSPosed manager. An installed manager gets a normal intent; a
     * module-hosted one is opened with the framework's secret-code broadcast,
     * which is the only entry point LSPosed 2.x exposes without a package.
     */
    @NonNull
    public static DefaultInstallerManager.CommandResult openManager(@NonNull Context context) {
        Intent direct = buildManagerIntent(context);
        if (direct != null) {
            try {
                context.startActivity(direct);
                return new DefaultInstallerManager.CommandResult(true, "");
            } catch (Exception e) {
                Log.w(TAG, "manager intent failed, falling back to the secret code", e);
            }
        }
        String script = "am broadcast -a android.telephony.action.SECRET_CODE -d "
                + LSPOSED_SECRET_CODE + " android || "
                + "am broadcast -a android.provider.Telephony.SECRET_CODE -d "
                + LSPOSED_SECRET_CODE + " android\n";
        return DefaultInstallerManager.runRoot(context, script, 15);
    }

    @Nullable
    private static PackageInfo packageInfo(@NonNull Context context, @NonNull String pkg) {
        try {
            return context.getPackageManager().getPackageInfo(pkg, 0);
        } catch (Exception ignored) {
            return null;
        }
    }

    // ---------------------------------------------------------------- install ----

    /**
     * Extracts the bundled module and installs it through the app's root channel.
     *
     * <p>Why the file is copied to {@code /data/local/tmp} first: {@code pm} is
     * executed by the package manager as a different uid, and an APK sitting in
     * this app's private cache directory is not readable for it under scoped
     * storage/SELinux. The staging copy is removed afterwards in every case.
     */
    @NonNull
    public static DefaultInstallerManager.CommandResult installLocker(@NonNull Context context) {
        File staged = null;
        try {
            staged = extractAsset(context);
            if (staged == null) {
                return new DefaultInstallerManager.CommandResult(false,
                        "asset " + LOCKER_ASSET + " missing");
            }
            String script = "cp '" + DefaultInstallerManager.shellQuote(staged.getAbsolutePath())
                    + "' " + STAGING_PATH + " 2>&1\n"
                    + "chmod 0644 " + STAGING_PATH + "\n"
                    + "pm install -r -d " + STAGING_PATH + " 2>&1 | head -5\n"
                    + "rm -f " + STAGING_PATH + "\n"
                    + "exit 0\n";
            DefaultInstallerManager.CommandResult result =
                    DefaultInstallerManager.runRoot(context, script, 120);
            Log.i(TAG, "installLocker: " + result.output);
            boolean installed = result.output.contains("Success") || isLockerInstalled(context);
            return new DefaultInstallerManager.CommandResult(installed, result.output);
        } catch (Exception e) {
            Log.e(TAG, "installLocker failed", e);
            return new DefaultInstallerManager.CommandResult(false,
                    e.getMessage() == null ? e.toString() : e.getMessage());
        } finally {
            if (staged != null) {
                //noinspection ResultOfMethodCallIgnored
                staged.delete();
            }
        }
    }

    @Nullable
    private static File extractAsset(@NonNull Context context) {
        File out = new File(context.getCacheDir(), "mplite_inxlocker.apk");
        try (InputStream in = context.getAssets().open(LOCKER_ASSET);
             OutputStream os = new FileOutputStream(out, false)) {
            byte[] buffer = new byte[16384];
            int read;
            while ((read = in.read(buffer)) != -1) {
                os.write(buffer, 0, read);
            }
            os.flush();
            return out;
        } catch (Exception e) {
            Log.e(TAG, "cannot extract " + LOCKER_ASSET, e);
            //noinspection ResultOfMethodCallIgnored
            out.delete();
            return null;
        }
    }

    // ------------------------------------------------------------ LSPosed jump ----

    /**
     * Opens the LSPosed manager so the user can enable the module and tick
     * "System Framework" in its scope. Falls back to the app's info page when the
     * manager has no launcher activity under the expected name.
     */
    @Nullable
    public static Intent buildManagerIntent(@NonNull Context context) {
        if (!isLsposedInstalled(context)) return null;
        Intent direct = new Intent(Intent.ACTION_MAIN);
        direct.setClassName(LSPOSED_PKG, LSPOSED_MAIN);
        direct.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (direct.resolveActivity(context.getPackageManager()) != null) return direct;

        Intent launch = context.getPackageManager().getLaunchIntentForPackage(LSPOSED_PKG);
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            return launch;
        }
        Intent details = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
        details.setData(Uri.parse("package:" + LSPOSED_PKG));
        details.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return details;
    }
}