package io.github.abdurazaaqmohammed.feature.apk;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.core.content.FileProvider;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;

import io.github.abdurazaaqmohammed.privilege.api.ShellSession.ShellResult;
import io.github.abdurazaaqmohammed.privilege.internal.RootManager;

public final class DefaultInstallerManager {

    /** logcat tag for every step of the module install / status probe. */
    public static final String TAG = "MPliteInstaller";

    public static final String ASSET_ZIP_NAME = "mplite_installer_hook.zip";
    public static final String MODULE_ID = "mplite_installer_hook";
    public static final String MODULE_DIR = "/data/adb/modules/" + MODULE_ID;
    public static final String FLAG_PATH = "/data/adb/mplite_takeover_enabled";
    /**
     * Development switch for the getJNIEnv PLT hook. Absent by default: with it
     * absent the zygisk module loads but installs no hook at all. It exists
     * because hooking that symbol crashed zygote64 on Android 17 (see
     * docs/INSTALLER_TAKEOVER.md), so enabling it is an explicit, risky choice
     * rather than something installing the module does for you.
     */
    public static final String HOOK_FLAG_PATH = "/data/adb/mplite_hook_experimental";
    /** Read by the Zygisk module so the hook follows this build's real applicationId. */
    public static final String TARGET_PKG_PATH = "/data/adb/mplite_target_pkg";

    static final String MARKER_OK = "INSTALLED_OK";

    public static final class Status {
        public final boolean rootAvailable;
        public final boolean moduleInstalled;
        public final boolean rebootRequired;
        public final boolean takeoverEnabled;
        /**
         * True when some other enabled module in /data/adb/modules carries a
         * {@code zygisk/} payload. KernelSU / FinaSU do not implement the Zygisk
         * API themselves, so without a provider (Zygisk Next, ReZygisk, ...) the
         * module installs but nothing ever loads our .so.
         */
        public final boolean zygiskProvider;
        /** True when the experimental hook switch file exists (hook may be armed). */
        public final boolean experimentalHook;

        public Status(boolean rootAvailable, boolean moduleInstalled, boolean rebootRequired,
                      boolean takeoverEnabled, boolean zygiskProvider, boolean experimentalHook) {
            this.rootAvailable = rootAvailable;
            this.moduleInstalled = moduleInstalled;
            this.rebootRequired = rebootRequired;
            this.takeoverEnabled = takeoverEnabled;
            this.zygiskProvider = zygiskProvider;
            this.experimentalHook = experimentalHook;
        }
    }

    public static final class CommandResult {
        public final boolean success;
        public final String output;

        public CommandResult(boolean success, String output) {
            this.success = success;
            this.output = output;
        }
    }

    private DefaultInstallerManager() {}

    // ------------------------------------------------------------ APK handler ----

    /** Where an "open this APK" intent currently goes on this device. */
    public enum HandlerKind {
        /** MPlite owns the APK VIEW intent: the takeover is really active. */
        MPLITE,
        /** Another app owns it (InstallerX, a browser, MT Manager, ...). */
        OTHER_APP,
        /** Nobody claimed it yet, or the framework resolver/system installer handles it. */
        UNSET_OR_SYSTEM
    }

    /**
     * Result of {@link #queryApkHandler(Context)}. Deciding this needs no root,
     * no Zygisk module and no reboot: it is plain PackageManager resolution of
     * the very intent a file manager sends when a user taps an APK.
     */
    public static final class HandlerState {
        public final HandlerKind kind;
        /** Owner package for {@link HandlerKind#OTHER_APP}, null otherwise. */
        public final String packageName;
        /** Owner label (falls back to the package name), null when unknown. */
        public final String label;
        /** True when MPlite is at least offered as a choice for APK intents. */
        public final boolean mpliteListed;

        HandlerState(HandlerKind kind, String packageName, String label, boolean mpliteListed) {
            this.kind = kind;
            this.packageName = packageName;
            this.label = label;
            this.mpliteListed = mpliteListed;
        }

        public boolean isMplite() {
            return kind == HandlerKind.MPLITE;
        }
    }

    public static final String APK_MIME = "application/vnd.android.package-archive";

    /**
     * Resolves the current APK VIEW owner. A synthetic content:// uri is enough:
     * intent resolution only looks at action, category, scheme and mime type.
     */
    @NonNull
    public static HandlerState queryApkHandler(@NonNull Context context) {
        PackageManager pm = context.getPackageManager();
        Intent probe = buildProbeIntent(context);

        boolean listed = false;
        try {
            List<ResolveInfo> candidates = pm.queryIntentActivities(probe, 0);
            if (candidates != null) {
                for (ResolveInfo info : candidates) {
                    if (info != null && info.activityInfo != null
                            && context.getPackageName().equals(info.activityInfo.packageName)) {
                        listed = true;
                        break;
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "queryIntentActivities for APK intents failed", e);
        }

        ResolveInfo resolved = null;
        try {
            resolved = pm.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY);
        } catch (Exception e) {
            Log.w(TAG, "resolveActivity for APK intents failed", e);
        }
        if (resolved == null || resolved.activityInfo == null) {
            return new HandlerState(HandlerKind.UNSET_OR_SYSTEM, null, null, listed);
        }

        String pkg = resolved.activityInfo.packageName;
        if (context.getPackageName().equals(pkg)) {
            return new HandlerState(HandlerKind.MPLITE, pkg, null, listed);
        }
        // "android" means the framework ResolverActivity: several apps match but
        // none was picked yet, i.e. the user still gets a chooser. That is not the
        // system installer, so it must not be reported as an active takeover.
        if ("android".equals(pkg)) {
            return new HandlerState(HandlerKind.UNSET_OR_SYSTEM, null, null, listed);
        }
        CharSequence label = null;
        try {
            label = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0));
        } catch (Exception ignored) {
        }
        return new HandlerState(HandlerKind.OTHER_APP, pkg,
                label == null ? pkg : label.toString(), listed);
    }

    @NonNull
    private static Intent buildProbeIntent(@NonNull Context context) {
        Intent probe = new Intent(Intent.ACTION_VIEW);
        probe.addCategory(Intent.CATEGORY_DEFAULT);
        probe.setDataAndType(
                Uri.parse("content://" + context.getPackageName() + ".provider/probe.apk"), APK_MIME);
        return probe;
    }

    /**
     * The intent used to pop the system chooser so the user can pick MPlite and
     * "always". It points at this app's own base.apk through the FileProvider
     * (res/xml/paths.xml declares a root-path), so whichever app the user ends up
     * picking receives a genuinely installable APK instead of a bogus uri.
     */
    @NonNull
    public static Intent buildChooserProbeIntent(@NonNull Context context) {
        Intent intent = buildProbeIntent(context);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            String sourceDir = context.getPackageManager()
                    .getApplicationInfo(context.getPackageName(), 0).sourceDir;
            Uri uri = FileProvider.getUriForFile(context,
                    context.getPackageName() + ".provider", new File(sourceDir));
            intent.setDataAndType(uri, APK_MIME);
        } catch (Exception e) {
            Log.w(TAG, "FileProvider probe unavailable, keeping the synthetic uri", e);
        }
        return intent;
    }

    /**
     * Drops another app's "always open APKs" preference so the next APK intent
     * shows the system chooser again. Root only: the command needs
     * CLEAR_PACKAGE_PREFERRED_ACTIVITIES. Both the modern and the legacy spelling
     * are attempted because ROMs ship either one.
     */
    @NonNull
    public static CommandResult clearPreferredApkHandler(@NonNull Context context, @NonNull String pkg) {
        String quoted = shellQuote(pkg);
        String script = "cmd package clear-package-preferred-activities " + quoted + " 2>&1\n"
                + "pm clear-package-preferred-activities " + quoted + " 2>&1\n"
                + "exit 0\n";
        CommandResult result = runRoot(context, script, 20);
        Log.i(TAG, "clearPreferredApkHandler(" + pkg + "): " + result.output);
        return result;
    }

    // ---------------------------------------------------------- LSPosed hook ----

    /**
     * Kill switch of the system_server hook. It lives in /data/local/tmp, not
     * /data/adb, because system_server (uid 1000) cannot read /data/adb (0700
     * root) while it can read a 0644 file there. Deleting it disables
     * interception within a second, no reboot.
     */
    public static final String HOOK_GATE_PATH = "/data/local/tmp/mplite_takeover_enabled";
    /** Hook reads its own package name from here so forks keep working. */
    public static final String HOOK_TARGET_PKG_PATH = "/data/local/tmp/mplite_target_pkg";
    /** Zygisk-LSPosed payload directory: its presence means a hook host exists. */
    public static final String LSPOSED_MODULE_DIR = "/data/adb/modules/zygisk_lsposed";
    public static final String LSPOSED_MANAGER_PKG = "org.lsposed.manager";

    /** What the card needs to know about the LSPosed takeover channel. */
    public static final class HookState {
        public final boolean rootAvailable;
        public final boolean gateOpen;
        public final boolean lsposedInstalled;

        HookState(boolean rootAvailable, boolean gateOpen, boolean lsposedInstalled) {
            this.rootAvailable = rootAvailable;
            this.gateOpen = gateOpen;
            this.lsposedInstalled = lsposedInstalled;
        }
    }

    @NonNull
    public static HookState queryHookState(@NonNull Context context) {
        RootManager root = RootManager.getInstance(context);
        if (root == null || !root.isRootMode() || !root.isRootAvailable()) {
            return new HookState(false, false, false);
        }
        String script = "[ -f '" + HOOK_GATE_PATH + "' ] && echo GATE_ON || echo GATE_OFF\n"
                + "[ -d '" + LSPOSED_MODULE_DIR + "' ] && echo LSPOSED_ON || echo LSPOSED_OFF\n"
                + "exit 0\n";
        CommandResult result = runRoot(context, script, 15);
        boolean gate = result.output.contains("GATE_ON");
        boolean lsposed = result.output.contains("LSPOSED_ON");
        return new HookState(true, gate, lsposed);
    }

    /**
     * Writes (or removes) the hook gate. Enabling also publishes this build's
     * applicationId so the hook rewrites intents towards the installed variant,
     * including debug forks such as {@code com.system.power.editorregression}.
     */
    @NonNull
    public static CommandResult setHookEnabled(@NonNull Context context, boolean enabled) {
        StringBuilder s = new StringBuilder();
        if (enabled) {
            s.append("printf '%s' '").append(shellQuote(context.getPackageName()))
                    .append("' > '").append(HOOK_TARGET_PKG_PATH).append("'\n");
            s.append("chmod 0644 '").append(HOOK_TARGET_PKG_PATH).append("'\n");
            s.append(": > '").append(HOOK_GATE_PATH).append("'\n");
            s.append("chmod 0644 '").append(HOOK_GATE_PATH).append("'\n");
            s.append("echo GATE_WRITTEN\n");
        } else {
            s.append("rm -f '").append(HOOK_GATE_PATH).append("'\n");
            s.append("echo GATE_REMOVED\n");
        }
        s.append("exit 0\n");
        CommandResult result = runRoot(context, s.toString(), 20);
        Log.i(TAG, "setHookEnabled(" + enabled + "): " + result.output);
        return result;
    }

    @NonNull
    public static Status queryStatus(@NonNull Context context) {
        // Root availability comes from the app's own privilege layer, never from a
        // bare `su` probe: RootManager honours the configured su binary
        // ("su_command"), the enabled privilege channel and the cached tri-state
        // probe, and it reports "no root" only for a definitive answer. Shelling
        // out to "su" directly made this card claim "no root" on devices where
        // every other root feature worked (KernelSU does not put su on PATH for
        // app-spawned shells; the app reaches it through its own channel).
        RootManager root = RootManager.getInstance(context);
        if (root == null || !root.isRootMode() || !root.isRootAvailable()) {
            Log.i(TAG, "status: no root channel (rootMode="
                    + (root != null && root.isRootMode()) + ")");
            return new Status(false, false, false, false, false, false);
        }

        // Markers, not exit codes, carry the state: `[ -f ... ]` returns 1 when the
        // file is absent and the last command decides the script's status, so a
        // fresh device with no flag file used to be reported as "no root".
        StringBuilder s = new StringBuilder();
        s.append("echo ROOT_OK\n");
        s.append("[ -f '").append(MODULE_DIR).append("/module.prop' ] && echo MOD_INSTALLED\n");
        s.append("[ -f '").append(MODULE_DIR).append("/update' ] && echo REBOOT_REQ\n");
        s.append("[ -f '").append(FLAG_PATH).append("' ] && echo FLAG_ON\n");
        s.append("[ -f '").append(HOOK_FLAG_PATH).append("' ] && echo HOOK_FLAG_ON\n");
        s.append("Z=0\n");
        s.append("for d in /data/adb/modules/*; do\n");
        s.append("  [ -d \"$d\" ] || continue\n");
        s.append("  b=${d##*/}\n");
        s.append("  [ \"$b\" = \"").append(MODULE_ID).append("\" ] && continue\n");
        s.append("  [ -f \"$d/disable\" ] && continue\n");
        s.append("  [ -f \"$d/remove\" ] && continue\n");
        s.append("  if [ -d \"$d/zygisk\" ]; then Z=1; break; fi\n");
        s.append("  case \"$b\" in *[Zz]ygisk*) Z=1; break;; esac\n");
        s.append("done\n");
        s.append("[ \"$Z\" = \"1\" ] && echo ZYGISK_PROVIDER_OK || echo ZYGISK_PROVIDER_MISSING\n");
        s.append("exit 0\n");

        CommandResult res = runRoot(context, s.toString(), 30);
        if (!res.output.contains("ROOT_OK")) {
            // Root is granted but the shell never ran (channel turned off mid-flight,
            // or the manager rejected the call). Report "no root" so the card explains
            // itself instead of showing a half-filled state.
            Log.w(TAG, "status probe produced no ROOT_OK marker: " + res.output);
            return new Status(false, false, false, false, false, false);
        }
        boolean installed = res.output.contains("MOD_INSTALLED");
        boolean reboot = res.output.contains("REBOOT_REQ");
        boolean enabled = res.output.contains("FLAG_ON");
        boolean zygisk = res.output.contains("ZYGISK_PROVIDER_OK");
        boolean hookFlag = res.output.contains("HOOK_FLAG_ON");
        Log.i(TAG, "status: installed=" + installed + " rebootRequired=" + reboot
                + " takeoverEnabled=" + enabled + " zygiskProvider=" + zygisk
                + " experimentalHook=" + hookFlag);
        return new Status(true, installed, reboot, enabled, zygisk, hookFlag);
    }

    @NonNull
    public static CommandResult setTakeoverEnabled(@NonNull Context context, boolean enabled) {
        String cmd = enabled
                ? "mkdir -p /data/adb && touch '" + FLAG_PATH + "' && chmod 0644 '" + FLAG_PATH + "' && "
                        + writeTargetPkgCommand(context)
                : "rm -f '" + FLAG_PATH + "'";
        Log.i(TAG, "setTakeoverEnabled(" + enabled + ")");
        return runRoot(context, cmd, 30);
    }

    /**
     * Shell snippet that publishes this build's package name for the Zygisk hook.
     * Written as root but world-readable (0644): system_server only needs to read it.
     */
    @NonNull
    private static String writeTargetPkgCommand(@NonNull Context context) {
        return "printf '%s' '" + shellQuote(context.getPackageName()) + "' > '"
                + TARGET_PKG_PATH + "' && chmod 0644 '" + TARGET_PKG_PATH + "'";
    }

    /**
     * Installs or refreshes the bundled Zygisk module.
     *
     * <p>Two paths, because the first one is not guaranteed to exist on every
     * manager build: the module-manager CLI ({@code ksud module install} /
     * {@code apd module install} / {@code magisk --install-module}) is tried
     * first, and if it is missing — or it "succeeds" without leaving a
     * {@code module.prop} behind, which is what a CRLF-corrupted
     * {@code customize.sh} produces — the same tree is unzipped and copied into
     * {@code /data/adb/modules/mplite_installer_hook} directly. Both paths end
     * with an {@code update} marker so the next boot picks the module up.
     *
     * <p>Every step echoes a marker into stdout, the whole transcript is logged
     * with {@link #TAG}, and it is handed back to the UI on failure instead of
     * being swallowed.
     */
    @NonNull
    public static CommandResult installOrUpdateModule(@NonNull Context context) {
        File outZip = new File(context.getCacheDir(), ASSET_ZIP_NAME);
        try (InputStream in = context.getAssets().open(ASSET_ZIP_NAME);
             FileOutputStream out = new FileOutputStream(outZip, false)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            out.flush();
        } catch (IOException e) {
            Log.e(TAG, "asset extract failed", e);
            return new CommandResult(false, "Asset extract failed: " + e.getMessage());
        }
        Log.i(TAG, "asset extracted to " + outZip.getAbsolutePath()
                + " (" + outZip.length() + " bytes)");

        String script = buildInstallScript(context.getPackageName(), outZip.getAbsolutePath());
        Log.i(TAG, "install script:\n" + script);
        CommandResult res = runRoot(context, script, 90);
        //noinspection ResultOfMethodCallIgnored
        outZip.delete();

        boolean ok = res.success && res.output.contains(MARKER_OK);
        Log.i(TAG, "install result success=" + res.success + " marker="
                + res.output.contains(MARKER_OK) + "\n" + res.output);
        if (ok) {
            return new CommandResult(true, res.output);
        }
        return new CommandResult(false, res.output.isEmpty()
                ? "install script produced no output" : res.output);
    }

    /**
     * Builds the install script. Kept as one {@code su -c} invocation so a single
     * root grant covers the whole sequence (spawning su once per step made the
     * card appear to do nothing while prompts piled up).
     *
     * <p>Package-private and Android-free on purpose: {@code
     * ZygiskModuleInstallScriptTest} runs it through {@code sh -n} so a shell
     * syntax error fails the build instead of only failing on a phone.
     */
    @NonNull
    static String buildInstallScript(@NonNull String packageName, @NonNull String zipPath) {
        String zip = shellQuote(zipPath);
        String pkg = shellQuote(packageName);
        String mod = MODULE_DIR;
        StringBuilder s = new StringBuilder();
        s.append("echo STEP:start\n");
        s.append("mkdir -p /data/adb/modules || { echo FAIL:mkdir_data_adb; exit 3; }\n");
        s.append("printf '%s' '").append(pkg).append("' > '").append(TARGET_PKG_PATH)
                .append("' && chmod 0644 '").append(TARGET_PKG_PATH).append("'\n");
        s.append("ZIP='").append(zip).append("'\n");
        s.append("[ -f \"$ZIP\" ] || { echo FAIL:zip_missing:$ZIP; exit 2; }\n");
        s.append("echo STEP:zip_size:$(wc -c < \"$ZIP\" 2>/dev/null)\n");

        // --- preferred path: the module manager's own installer ---------------
        // ksud/apd/magisk are looked up both on PATH and at their absolute
        // install locations: the shell this app spawns does not always inherit
        // the manager's PATH.
        s.append("for B in $(command -v ksud 2>/dev/null) /data/adb/ksud "
                + "$(command -v apd 2>/dev/null) /data/adb/apd; do\n");
        s.append("  [ -n \"$B\" ] && [ -x \"$B\" ] || continue\n");
        s.append("  echo STEP:cli_try:$B\n");
        s.append("  \"$B\" module install \"$ZIP\" && { echo STEP:cli_ok:$B; break; }\n");
        s.append("  echo WARN:cli_failed:$B\n");
        s.append("done\n");
        s.append("for M in $(command -v magisk 2>/dev/null) /sbin/magisk "
                + "/system/bin/magisk /data/adb/magisk/magisk64; do\n");
        s.append("  [ -f '").append(mod).append("/module.prop' ] && break\n");
        s.append("  [ -n \"$M\" ] && [ -x \"$M\" ] || continue\n");
        s.append("  echo STEP:cli_try:$M\n");
        s.append("  \"$M\" --install-module \"$ZIP\" && { echo STEP:cli_ok:$M; break; }\n");
        s.append("  echo WARN:cli_failed:$M\n");
        s.append("done\n");

        // --- fallback: unzip the tree ourselves -------------------------------
        // Runs whenever the CLI path left no module.prop. That covers "no
        // manager CLI at all" and "the manager reported success but the module
        // never landed" (a CRLF customize.sh is the usual cause).
        s.append("if [ ! -f '").append(mod).append("/module.prop' ]; then\n");
        s.append("  echo STEP:manual_install\n");
        s.append("  STAGE=/data/local/tmp/mplite_mod_stage\n");
        s.append("  rm -rf \"$STAGE\"; mkdir -p \"$STAGE\" || { echo FAIL:mkdir_stage; exit 4; }\n");
        s.append("  UNZIP_OK=0\n");
        s.append("  if command -v unzip >/dev/null 2>&1; then\n");
        s.append("    unzip -oq \"$ZIP\" -d \"$STAGE\" && UNZIP_OK=1\n");
        s.append("  elif [ -x /data/adb/ksu/bin/busybox ]; then\n");
        s.append("    /data/adb/ksu/bin/busybox unzip -oq \"$ZIP\" -d \"$STAGE\" && UNZIP_OK=1\n");
        s.append("  elif [ -x /data/adb/magisk/busybox ]; then\n");
        s.append("    /data/adb/magisk/busybox unzip -oq \"$ZIP\" -d \"$STAGE\" && UNZIP_OK=1\n");
        s.append("  else\n");
        s.append("    echo FAIL:no_unzip_tool; rm -rf \"$STAGE\"; exit 6\n");
        s.append("  fi\n");
        s.append("  if [ \"$UNZIP_OK\" != \"1\" ]; then\n");
        s.append("    echo FAIL:unzip; rm -rf \"$STAGE\"; exit 5\n");
        s.append("  fi\n");
        // CRLF inside the archive breaks modules; strip it even though the packer
        // now normalises, so an older bundled asset still installs.
        s.append("  for f in \"$STAGE/module.prop\" \"$STAGE/customize.sh\" \"$STAGE/service.sh\"; do\n");
        s.append("    [ -f \"$f\" ] || continue\n");
        s.append("    tr -d '\\r' < \"$f\" > \"$f.lf\" && mv -f \"$f.lf\" \"$f\"\n");
        s.append("  done\n");
        s.append("  if [ ! -f \"$STAGE/module.prop\" ]; then\n");
        s.append("    echo FAIL:module_prop_missing_in_zip; rm -rf \"$STAGE\"; exit 7\n");
        s.append("  fi\n");
        s.append("  rm -rf '").append(mod).append("'\n");
        s.append("  mkdir -p '").append(mod).append("' || { echo FAIL:mkdir_module; rm -rf \"$STAGE\"; exit 9; }\n");
        s.append("  cp -rf \"$STAGE\"/. '").append(mod).append("'/ || { echo FAIL:copy_module; rm -rf \"$STAGE\"; exit 10; }\n");
        s.append("  rm -rf \"$STAGE\"\n");
        s.append("  chown -R 0:0 '").append(mod).append("' 2>/dev/null\n");
        s.append("  find '").append(mod).append("' -type d -exec chmod 0755 {} \\;\n");
        s.append("  find '").append(mod).append("' -type f -exec chmod 0644 {} \\;\n");
        s.append("  [ -f '").append(mod).append("/service.sh' ] && chmod 0755 '")
                .append(mod).append("/service.sh'\n");
        s.append("  echo STEP:manual_ok\n");
        s.append("fi\n");

        // --- post-check + reboot marker ---------------------------------------
        s.append("if [ ! -f '").append(mod).append("/module.prop' ]; then\n");
        s.append("  echo FAIL:postcheck_module_prop_missing\n");
        s.append("  ls -la '").append(mod).append("' 2>&1\n");
        s.append("  exit 11\n");
        s.append("fi\n");
        s.append("rm -f '").append(mod).append("/disable' '").append(mod).append("/remove'\n");
        s.append(": > '").append(mod).append("/update' && chmod 0644 '").append(mod).append("/update'\n");
        s.append("[ -f '").append(FLAG_PATH).append("' ] || : > '").append(FLAG_PATH).append("'\n");
        s.append("chmod 0644 '").append(FLAG_PATH).append("'\n");
        s.append("echo STEP:module_files:$(ls -1 '").append(mod).append("' | tr '\\n' ',')\n");
        s.append("echo ").append(MARKER_OK).append("\n");
        s.append("exit 0\n");
        return s.toString();
    }

    /** Escapes a value for single quotes inside the root shell script. */
    @NonNull
    private static String shellQuote(@NonNull String value) {
        return value.replace("'", "'\\''");
    }

    /**
     * Runs a script through the app's root channel ({@link RootManager}) instead of
     * spawning {@code su} directly. stdout and stderr are merged because callers
     * surface the combined text to the user.
     */
    @NonNull
    private static CommandResult runRoot(@NonNull Context context, @NonNull String script, int timeoutSeconds) {
        RootManager root = RootManager.getInstance(context);
        if (root == null) {
            return new CommandResult(false, "Root manager unavailable");
        }
        try {
            ShellResult result = root.execute(script, timeoutSeconds);
            if (result == null) {
                return new CommandResult(false, "Root shell returned no result");
            }
            String out = result.output() == null ? "" : result.output().trim();
            String err = result.error() == null ? "" : result.error().trim();
            String merged = out.isEmpty() ? err : (err.isEmpty() ? out : out + "\n" + err);
            boolean success = result.exitCode() == 0;
            if (!success) {
                Log.w(TAG, "root exit=" + result.exitCode() + " output=" + merged);
            }
            return new CommandResult(success, merged);
        } catch (Exception e) {
            Log.e(TAG, "root execution failed", e);
            return new CommandResult(false, e.getMessage() != null ? e.getMessage() : "Root execution error");
        }
    }
}
