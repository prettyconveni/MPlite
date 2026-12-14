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
        /**
         * Dotted component name ({@code pkg/cls}) that currently receives APK
         * intents, or null. The takeover disables exactly this activity of a
         * competing installer so the chooser appears, and records it for restore.
         */
        public final String component;

        HandlerState(HandlerKind kind, String packageName, String label,
                     boolean mpliteListed, String component) {
            this.kind = kind;
            this.packageName = packageName;
            this.label = label;
            this.mpliteListed = mpliteListed;
            this.component = component;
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
            return new HandlerState(HandlerKind.UNSET_OR_SYSTEM, null, null, listed, null);
        }

        String pkg = resolved.activityInfo.packageName;
        if (context.getPackageName().equals(pkg)) {
            return new HandlerState(HandlerKind.MPLITE, pkg, null, listed, null);
        }
        // The platform installer is what the takeover disables itself; reporting it
        // as a "competing app" made the switch disable the same component twice and
        // leave the real competitor (InstallerX) untouched.
        if (INSTALLER_PKG.equals(pkg)) {
            return new HandlerState(HandlerKind.UNSET_OR_SYSTEM, null, null, listed, null);
        }
        // "android" means the framework ResolverActivity: several apps match but
        // none was picked yet, i.e. the user still gets a chooser. That is not the
        // system installer, so it must not be reported as an active takeover.
        if ("android".equals(pkg)) {
            return new HandlerState(HandlerKind.UNSET_OR_SYSTEM, null, null, listed, null);
        }
        CharSequence label = null;
        try {
            label = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0));
        } catch (Exception ignored) {
        }
        return new HandlerState(HandlerKind.OTHER_APP, pkg,
                label == null ? pkg : label.toString(), listed,
                pkg + "/" + resolved.activityInfo.name);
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

    // ------------------------------------------------------ root takeover ----

    /**
     * The single component the takeover disables. Only the entry activity, never
     * the package: {@code PackageInstallerService} lives in system_server, so this
     * cannot block installs — it only stops {@code content://} APK intents from
     * resolving to the platform installer. ColorOS pins those intents to this
     * activity (no preferred-activity entry is involved, which is exactly why
     * {@code clear-package-preferred-activities} never changed anything).
     */
    public static final String INSTALLER_COMPONENT = "com.android.packageinstaller/.InstallStart";
    public static final String INSTALLER_PKG = "com.android.packageinstaller";
    public static final String INSTALLER_CLS = "com.android.packageinstaller.InstallStart";

    /** State file the takeover writes and the mplite_watchdog module reads. */
    public static final String WATCHDOG_DIR = "/data/adb/mplite_watchdog";
    public static final String WATCHDOG_STATE_PATH = WATCHDOG_DIR + "/state";
    public static final String WATCHDOG_PROP = "/data/adb/modules/mplite_watchdog/module.prop";

    /** What the card needs to know about the root takeover channel. */
    public static final class TakeoverState {
        public final boolean rootAvailable;
        /** True while .InstallStart is disabled, i.e. the takeover is active. */
        public final boolean installerEntryDisabled;
        /** True when the mplite_watchdog module is installed (boot-loop guard). */
        public final boolean watchdogInstalled;

        TakeoverState(boolean rootAvailable, boolean installerEntryDisabled, boolean watchdogInstalled) {
            this.rootAvailable = rootAvailable;
            this.installerEntryDisabled = installerEntryDisabled;
            this.watchdogInstalled = watchdogInstalled;
        }
    }

    @NonNull
    public static TakeoverState queryTakeover(@NonNull Context context) {
        // The component flag is readable without root: PackageManager exposes the
        // same value the system keeps in package-restrictions.
        boolean disabled = false;
        try {
            int state = context.getPackageManager().getComponentEnabledSetting(
                    new android.content.ComponentName(INSTALLER_PKG, INSTALLER_CLS));
            disabled = state == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
        } catch (Exception e) {
            Log.w(TAG, "component state probe failed", e);
        }

        RootManager root = RootManager.getInstance(context);
        if (root == null || !root.isRootMode() || !root.isRootAvailable()) {
            return new TakeoverState(false, disabled, false);
        }
        String script = "[ -f '" + WATCHDOG_PROP + "' ] && echo WD_ON || echo WD_OFF\n"
                + "exit 0\n";
        boolean watchdog = runRoot(context, script, 15).output.contains("WD_ON");
        return new TakeoverState(true, disabled, watchdog);
    }

    /**
     * Enables or disables the takeover. Disabling re-enables the component FIRST
     * and clears the watchdog flag afterwards, so an interruption leaves the guard
     * armed instead of leaving the component disabled with nobody watching.
     *
     * <p>Note the absent output redirection: on this ROM
     * {@code pm enable ... >> file} dies with "Failure calling service package:
     * Failed transaction (2147483646)" while the same command piped to a reader
     * succeeds. Every command here is piped, and the outcome is reported with
     * markers verified through dumpsys rather than assumed.
     */
    @NonNull
    public static CommandResult setTakeoverEnabled(@NonNull Context context, boolean enabled) {
        if (enabled) return enableTakeover(context);
        return disableTakeover(context);
    }

    /**
     * Enabling is two steps on purpose. Disabling the platform entry first makes the
     * next handler visible: before that, {@code resolveActivity} only ever reports
     * the pinned platform installer, so probing once and disabling "whatever is
     * there" disabled the platform entry twice and left a third-party installer
     * (measured: com.rosan.installer.x.revived) holding APK intents.
     */
    @NonNull
    private static CommandResult enableTakeover(@NonNull Context context) {
        StringBuilder primary = new StringBuilder();
        primary.append("pm disable '").append(INSTALLER_COMPONENT).append("' 2>&1 | head -2\n");
        primary.append("if dumpsys package ").append(INSTALLER_PKG)
                .append(" | sed -n '/disabledComponents/,/User /p' | grep -q InstallStart; "
                        + "then echo OWN_ON; else echo OWN_FAIL; fi\n");
        primary.append("exit 0\n");
        CommandResult primaryResult = runRoot(context, primary.toString(), 25);
        Log.i(TAG, "takeover step 1: " + primaryResult.output);

        HandlerState next = queryApkHandler(context);
        String competing = next.kind == HandlerKind.OTHER_APP ? next.component : null;

        StringBuilder rest = new StringBuilder();
        if (competing != null && !competing.isEmpty()) {
            rest.append("pm disable '").append(shellQuote(competing)).append("' 2>&1 | head -2\n");
        }
        rest.append("mkdir -p '").append(WATCHDOG_DIR).append("'\n");
        rest.append("printf 'fail_count=0\\ndisabled_by_mplite=1\\nalso_disabled=")
                .append(competing == null ? "" : competing)
                .append("\\n' > '").append(WATCHDOG_STATE_PATH).append("'\n");
        rest.append("chmod 0644 '").append(WATCHDOG_STATE_PATH).append("'\n");
        rest.append("ok=1\n");
        rest.append("dumpsys package ").append(INSTALLER_PKG)
                .append(" | sed -n '/disabledComponents/,/User /p' | grep -q InstallStart || ok=0\n");
        if (competing != null && !competing.isEmpty()) {
            String pkg = competing.substring(0, competing.indexOf('/'));
            String cls = competing.substring(competing.indexOf('/') + 1);
            rest.append("dumpsys package '").append(shellQuote(pkg))
                    .append("' | sed -n '/disabledComponents/,/User /p' | grep -q '")
                    .append(shellQuote(cls)).append("' || ok=0\n");
        }
        rest.append("if [ $ok = 1 ]; then echo TAKEOVER_ON; else echo TAKEOVER_FAIL; fi\n");
        rest.append("exit 0\n");
        CommandResult restResult = runRoot(context, rest.toString(), 30);
        Log.i(TAG, "takeover step 2 (also_disabled=" + competing + "): " + restResult.output);

        String output = primaryResult.output + "\n" + restResult.output;
        boolean ok = output.contains("OWN_ON") && output.contains("TAKEOVER_ON");
        return new CommandResult(ok, output);
    }

    /**
     * Disabling restores the platform entry first and the recorded competitor
     * afterwards, then clears the state — an interruption leaves the guard armed
     * instead of leaving components disabled with nobody watching.
     */
    @NonNull
    private static CommandResult disableTakeover(@NonNull Context context) {
        StringBuilder s = new StringBuilder();
        s.append("A=$(sed -n 's/^also_disabled=//p' '").append(WATCHDOG_STATE_PATH)
                .append("' 2>/dev/null)\n");
        s.append("pm enable '").append(INSTALLER_COMPONENT).append("' 2>&1 | head -2\n");
        s.append("[ -n \"$A\" ] && pm enable \"$A\" 2>&1 | head -2\n");
        s.append("printf 'fail_count=0\\ndisabled_by_mplite=0\\nalso_disabled=\\n' > '")
                .append(WATCHDOG_STATE_PATH).append("'\n");
        s.append("chmod 0644 '").append(WATCHDOG_STATE_PATH).append("'\n");
        s.append("if dumpsys package ").append(INSTALLER_PKG)
                .append(" | sed -n '/disabledComponents/,/User /p' | grep -q InstallStart; "
                        + "then echo TAKEOVER_STILL_ON; else echo TAKEOVER_OFF; fi\n");
        s.append("exit 0\n");
        CommandResult result = runRoot(context, s.toString(), 30);
        Log.i(TAG, "takeover disabled: " + result.output);
        return result;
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
