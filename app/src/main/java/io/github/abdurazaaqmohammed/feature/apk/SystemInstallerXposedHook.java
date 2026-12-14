package io.github.abdurazaaqmohammed.feature.apk;

import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;

import java.io.File;
import java.util.Locale;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Installer takeover for system_server, in Java.
 *
 * <p>Why not an intent-filter: on this ROM (ColorOS / Android 17) the platform
 * pins {@code content://} APK VIEW intents to
 * {@code com.android.packageinstaller/.InstallStart} — verified with
 * {@code cmd package resolve-activity}, which reports {@code isDefault=true} for
 * the platform installer even after clearing preferred activities. A plain
 * intent-filter therefore cannot win; only rewriting the intent inside the
 * system process can.
 *
 * <p>Why not the previous native Zygisk hook: it PLT-patched
 * {@code AndroidRuntime::getJNIEnv}, a symbol every zygote thread calls, and that
 * killed zygote64 (docs/INSTALLER_TAKEOVER.md). This hook runs entirely in the
 * Java layer of system_server: no native symbol is patched, no C++ runtime is
 * loaded into the process, and every failure path simply lets the original
 * launch continue.
 *
 * <p>Kill switch: the gate file lives in {@code /data/local/tmp} because
 * system_server (uid 1000) cannot read {@code /data/adb} (0700 root). Deleting
 * the file disables interception within one second, no reboot needed.
 */
public final class SystemInstallerXposedHook implements IXposedHookLoadPackage {

    private static final String TAG = "MPliteInstallerHook";
    private static final String GATE_PATH = "/data/local/tmp/mplite_takeover_enabled";
    private static final String TARGET_PKG_PATH = "/data/local/tmp/mplite_target_pkg";
    private static final String DEFAULT_TARGET_PKG = "com.system.power";
    private static final String APK_MIME = "application/vnd.android.package-archive";
    private static final String TARGET_CLS =
            "io.github.abdurazaaqmohammed.feature.apk.SystemPackageInstallerActivity";

    /** Gate is re-stat'ed at most once per second: this runs on every launch. */
    private static final long GATE_TTL_MS = 1000L;

    private static long gateCheckedAt;
    private static boolean gateOpen;
    private static long pkgCheckedAt;
    private static String targetPkg;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || !"android".equals(lpparam.packageName)) return;
        try {
            Class<?> starter = XposedHelpers.findClass(
                    "com.android.server.wm.ActivityStarter", lpparam.classLoader);
            XposedBridge.hookAllMethods(starter, "executeRequest", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    redirectInstallIntent(param);
                }
            });
            XposedBridge.log(TAG + ": ActivityStarter.executeRequest hooked");
        } catch (Throwable t) {
            // A missing method must degrade to "no takeover", never to a broken
            // system_server: hookAllMethods simply ends up hooking nothing.
            XposedBridge.log(TAG + ": hook registration failed: " + t);
        }
    }

    private static void redirectInstallIntent(XC_MethodHook.MethodHookParam param) {
        try {
            if (param.args == null || param.args.length == 0 || param.args[0] == null) return;
            if (!gateOpen()) return;

            Object request = param.args[0];
            Object raw = XposedHelpers.getObjectField(request, "intent");
            if (!(raw instanceof Intent)) return;

            Intent intent = (Intent) raw;
            String self = targetPkg();
            if (self == null || !isInstallIntent(intent, self)) return;

            Intent rewritten = new Intent(intent);
            rewritten.setComponent(new ComponentName(self, TARGET_CLS));
            rewritten.setPackage(self);
            rewritten.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            XposedHelpers.setObjectField(request, "intent", rewritten);

            Object creator = null;
            try {
                creator = XposedHelpers.getObjectField(request, "intentCreatorPackage");
            } catch (Throwable ignored) {
            }
            XposedBridge.log(TAG + ": redirected APK install intent from "
                    + creator + " to " + self);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": redirect skipped: " + t);
        }
    }

    private static boolean gateOpen() {
        long now = System.currentTimeMillis();
        if (now - gateCheckedAt < GATE_TTL_MS) return gateOpen;
        gateCheckedAt = now;
        gateOpen = new File(GATE_PATH).exists();
        return gateOpen;
    }

    private static String targetPkg() {
        long now = System.currentTimeMillis();
        if (now - pkgCheckedAt < 10_000L) return targetPkg;
        pkgCheckedAt = now;
        targetPkg = readTargetPkg();
        return targetPkg;
    }

    private static String readTargetPkg() {
        try {
            File file = new File(TARGET_PKG_PATH);
            if (!file.isFile()) return DEFAULT_TARGET_PKG;
            byte[] buf = new byte[128];
            try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
                int n = in.read(buf);
                if (n <= 0) return DEFAULT_TARGET_PKG;
                String pkg = new String(buf, 0, n, "UTF-8").trim();
                return isPackageName(pkg) ? pkg : DEFAULT_TARGET_PKG;
            }
        } catch (Throwable t) {
            return DEFAULT_TARGET_PKG;
        }
    }

    private static boolean isPackageName(String pkg) {
        if (pkg == null || pkg.isEmpty() || pkg.length() > 255) return false;
        if (pkg.charAt(0) == '.' || pkg.charAt(pkg.length() - 1) == '.') return false;
        for (int i = 0; i < pkg.length(); i++) {
            char c = pkg.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '_';
            if (!ok) return false;
        }
        return true;
    }

    /**
     * Same acceptance rules as the retired native hook: VIEW / INSTALL_PACKAGE of
     * an APK, never our own launch (that would loop), and never a
     * PackageInstaller session confirmation (CONFIRM_INSTALL carries no APK uri
     * and must keep flowing to the platform).
     */
    private static boolean isInstallIntent(Intent intent, String self) {
        String action = intent.getAction();
        if (!Intent.ACTION_VIEW.equals(action) && !Intent.ACTION_INSTALL_PACKAGE.equals(action)) {
            return false;
        }
        if (self.equals(intent.getPackage())) return false;

        String type = intent.getType();
        if (type != null && APK_MIME.equals(type.toLowerCase(Locale.ROOT))) return true;

        Uri data = intent.getData();
        if (data == null) return false;
        String scheme = data.getScheme();
        if ("package".equalsIgnoreCase(scheme)) return true;

        String uri = data.toString().toLowerCase(Locale.ROOT);
        int query = uri.indexOf('?');
        if (query >= 0) uri = uri.substring(0, query);
        return uri.endsWith(".apk") || uri.endsWith(".apks")
                || uri.endsWith(".xapk") || uri.endsWith(".apkm");
    }
}
