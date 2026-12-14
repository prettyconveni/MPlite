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
 * {@code com.android.packageinstaller/.InstallStart} — {@code cmd package
 * resolve-activity} reports {@code isDefault=true} for the platform installer even
 * after clearing preferred activities. A third-party filter cannot win.
 *
 * <p>Why not the retired native Zygisk hook: it PLT-patched
 * {@code AndroidRuntime::getJNIEnv}, a symbol every zygote thread calls, and that
 * killed zygote64 (docs/INSTALLER_TAKEOVER.md).
 *
 * <p>Hook point: {@code ActivityStarter.execute()} — deliberately NOT
 * {@code executeRequest(Request)}. {@code execute()} resolves the request's
 * ActivityInfo itself, so rewriting the intent here (and clearing the cached
 * fields) makes AMS resolve our component for real. Hooking the later
 * {@code executeRequest} left a stale ActivityInfo behind and AMS tried to
 * instantiate our activity inside the platform installer's process:
 * {@code ClassNotFoundException ... OppoPackageInstaller.apk}.
 *
 * <p>Mutation is in place, so the launch keeps flowing through the caller's own
 * request: no re-send from system_server, therefore no StrictMode
 * {@code FileUriExposedException} for {@code file://} uris, and the caller's
 * content:// grant is applied to us because AMS grants to the resolved target.
 *
 * <p>Kill switch: {@code /data/local/tmp/mplite_takeover_enabled} (0644), polled
 * with a 1 s cache. It is not in /data/adb because system_server (uid 1000)
 * cannot read that 0700 root directory. Deleting the file stops interception
 * within a second, no reboot.
 */
public final class SystemInstallerXposedHook implements IXposedHookLoadPackage {

    private static final String TAG = "MPliteInstallerHook";
    private static final String GATE_PATH = "/data/local/tmp/mplite_takeover_enabled";
    private static final String TARGET_PKG_PATH = "/data/local/tmp/mplite_target_pkg";
    private static final String DEFAULT_TARGET_PKG = "com.system.power";
    private static final String APK_MIME = "application/vnd.android.package-archive";
    private static final String TARGET_CLS =
            "io.github.abdurazaaqmohammed.feature.apk.SystemPackageInstallerActivity";

    /** Gate and target package are re-read at most once per second. */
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
            // execute() is the last step before resolution; Verified present on this
            // ROM's services.jar (SDK 37): com.android.server.wm.ActivityStarter.execute:()I
            XposedHelpers.findAndHookMethod(starter, "execute", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    redirect(param);
                }
            });
            XposedBridge.log(TAG + ": ActivityStarter.execute() hooked");
        } catch (Throwable t) {
            // A missing method must degrade to "no takeover", never to a broken
            // system_server: nothing is hooked and every launch stays untouched.
            XposedBridge.log(TAG + ": hook registration failed: " + t);
        }
    }

    private static void redirect(XC_MethodHook.MethodHookParam param) {
        try {
            if (!gateOpen()) return;

            Object request = XposedHelpers.getObjectField(param.thisObject, "mRequest");
            if (request == null) return;
            Object raw = XposedHelpers.getObjectField(request, "intent");
            if (!(raw instanceof Intent)) return;

            Intent intent = (Intent) raw;
            String self = targetPkg();
            if (self == null || isAlreadyOurs(intent, self) || !isInstallIntent(intent, self)) return;

            // INSTALL_PACKAGE is the legacy spelling of "open this package"; keeping
            // it would make the relay see an action it does not expect.
            if (Intent.ACTION_INSTALL_PACKAGE.equals(intent.getAction())) {
                intent.setAction(Intent.ACTION_VIEW);
            }
            intent.setPackage(self);
            intent.setComponent(new ComponentName(self, TARGET_CLS));
            Uri data = intent.getData();
            if (data != null && "content".equalsIgnoreCase(data.getScheme())) {
                // Harmless when the caller already set it; covers senders that hold
                // the uri permission but forgot to grant it.
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            }
            // The request may already hold a resolved target (the platform installer
            // or another install app). Nulling those forces execute() to resolve our
            // component instead of instantiating it in the installer's process.
            clearField(request, "activityInfo");
            clearField(request, "resolveInfo");

            XposedBridge.log(TAG + ": redirected APK install intent to " + self
                    + " uri=" + (data == null ? "null" : data.getScheme()));
        } catch (Throwable t) {
            // Never swallow the user's install: an exception here just means the
            // original launch continues untouched.
            XposedBridge.log(TAG + ": redirect skipped: " + t);
        }
    }

    private static void clearField(Object target, String name) {
        try {
            XposedHelpers.setObjectField(target, name, null);
        } catch (Throwable ignored) {
            // Field name differs on some ROMs; the intent rewrite alone still helps.
        }
    }

    private static boolean isAlreadyOurs(Intent intent, String self) {
        ComponentName component = intent.getComponent();
        if (component != null && self.equals(component.getPackageName())) return true;
        return self.equals(intent.getPackage());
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
     * Accepts VIEW / INSTALL_PACKAGE of an APK, never our own launch (that would
     * loop) and never a PackageInstaller session confirmation: CONFIRM_INSTALL
     * carries no APK uri and must keep flowing to the platform, otherwise sessions
     * started by other apps dead-end (that is also why InxLocker's
     * PackageInstallerSession permission patch is not needed here).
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
