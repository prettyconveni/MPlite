package io.github.abdurazaaqmohammed.feature.apk;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.core.content.FileProvider;

import java.io.File;
import java.util.List;

import io.github.abdurazaaqmohammed.privilege.api.ShellSession.ShellResult;
import io.github.abdurazaaqmohammed.privilege.internal.RootManager;

/**
 * Switches which app receives "open this APK" intents.
 *
 * <p><b>Nothing here disables or enables a package or a component — not ours, not
 * the platform installer's, not a third-party installer's.</b> On Android the only
 * supported way to become the APK handler is the resolver's default, i.e. a
 * {@code PreferredActivity} record for the intent. So the takeover is:
 *
 * <ol>
 *   <li>optionally clear a stale preference that keeps another app in front
 *       ({@code cmd package clear-package-preferred-activities PACKAGE} — this
 *       drops a preference record, it does not touch the app's enabled state);</li>
 *   <li>fire a real, implicit {@code ACTION_VIEW} for an installable APK so the
 *       system resolver shows up; the user picks this app once and taps
 *       "Always", which is what writes the preference.</li>
 * </ol>
 *
 * <p>Step 2 is the part that cannot be automated: writing a preferred activity
 * needs {@code SET_PREFERRED_APPLICATIONS}, which is not reachable from an app
 * process. If a ROM pins the platform installer in framework code and never shows
 * the resolver, no user-space trick can beat it without either disabling it
 * (forbidden here) or hooking the installer — which is what the bundled
 * {@link XposedFallbackInstaller InxLocker module} is for.
 */
public final class DefaultInstallerManager {

    /** logcat tag for every step of the default-handler flow. */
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
        /** MPlite owns the APK VIEW intent: the switch really took effect. */
        MPLITE,
        /** Another app owns it (a third-party installer, a browser, ...). */
        OTHER_APP,
        /** Nobody claimed it yet, or the framework resolver/system installer handles it. */
        UNSET_OR_SYSTEM
    }

    /**
     * Result of {@link #queryApkHandler(Context)}. Deciding this needs no root and
     * no reboot: it is plain PackageManager resolution of the very intent a file
     * manager sends when a user taps an APK.
     */
    public static final class HandlerState {
        public final HandlerKind kind;
        /** Owner package for {@link HandlerKind#OTHER_APP}, null otherwise. */
        public final String packageName;
        /** Owner label (falls back to the package name), null when unknown. */
        public final String label;
        /** True when MPlite is at least offered as a choice for APK intents. */
        public final boolean mpliteListed;
        /** Dotted component ({@code pkg/cls}) currently receiving APK intents, or null. */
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

    /** The platform installer. Only ever used as a value to clear a preference for. */
    public static final String INSTALLER_PKG = "com.android.packageinstaller";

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
        // The platform installer is never treated as a "competing app": it is the
        // fallback we are trying to sit in front of, and its preference is not ours
        // to clear on behalf of a third-party installer either.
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

    /**
     * Reads the resolver preference directly. {@code getPreferredActivities} is the
     * same list the framework uses, so this answers "did the user really tap
     * Always" without guessing from the resolved component.
     */
    public static boolean hasMplitePreference(@NonNull Context context) {
        try {
            PackageManager pm = context.getPackageManager();
            List<IntentFilter> filters = new java.util.ArrayList<>();
            List<ComponentName> components = new java.util.ArrayList<>();
            pm.getPreferredActivities(filters, components, context.getPackageName());
            return components.contains(new ComponentName(
                    context.getPackageName(), SystemPackageInstallerActivity.class.getName()));
        } catch (Exception e) {
            Log.w(TAG, "getPreferredActivities failed", e);
            return false;
        }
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
     * The intent that pops the system resolver so the user can pick MPlite and
     * "Always". It points at this app's own base.apk through the FileProvider
     * (res/xml/paths.xml declares a root-path), so whichever app the user ends up
     * picking receives a genuinely installable APK instead of a bogus uri.
     *
     * <p>Deliberately implicit, never wrapped in a hand-built chooser: only the
     * framework resolver offers the "Always" button, and only that button writes
     * the preferred activity record.
     */
    @NonNull
    public static Intent buildResolverIntent(@NonNull Context context) {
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
     * Drops an app's "always open APKs" preference so the next APK intent shows the
     * system resolver again. Root only, and preference-only: the app keeps its
     * enabled state, its data and its other intent filters.
     *
     * <p>Both the modern {@code cmd} spelling and the legacy {@code pm} one are
     * attempted because ROMs ship either.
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

    /**
     * Step 1 of the takeover: clear whatever currently holds the APK intent, then
     * let the caller pop the resolver ({@link #buildResolverIntent}).
     *
     * <p>Only preference records are cleared. In particular the platform
     * installer is only ever asked to give up a preference — it is never disabled,
     * so a failed or interrupted takeover cannot leave the device unable to
     * install anything.
     */
    @NonNull
    public static CommandResult clearCompetingHandlers(@NonNull Context context) {
        HandlerState current = queryApkHandler(context);
        StringBuilder out = new StringBuilder();
        boolean otherOk = true;

        if (current.kind == HandlerKind.OTHER_APP && current.packageName != null) {
            CommandResult r = clearPreferredApkHandler(context, current.packageName);
            otherOk = r.success;
            out.append("cleared ").append(current.packageName).append(": ").append(r.output).append('\n');
        }
        // Clearing the platform entry's own preference is the only way to unhide a
        // second candidate on ROMs that pre-pick the system installer for the user.
        // It changes no enabled state, so installs keep working throughout.
        CommandResult platform = clearPreferredApkHandler(context, INSTALLER_PKG);
        out.append("cleared ").append(INSTALLER_PKG).append(": ").append(platform.output).append('\n');
        boolean ok = platform.success && otherOk;

        return new CommandResult(ok, out.toString().trim());
    }

    /** Restores the "system installer handles it" state by dropping our preference. */
    @NonNull
    public static CommandResult releaseDefaultHandler(@NonNull Context context) {
        CommandResult result = clearPreferredApkHandler(context, context.getPackageName());
        Log.i(TAG, "releaseDefaultHandler: " + result.output);
        return result;
    }

    // -------------------------------------------------------------- root shell ----

    /** True when the app's root channel is enabled and {@code su} answers. */
    public static boolean hasRoot(@NonNull Context context) {
        RootManager root = RootManager.getInstance(context);
        if (root == null) return false;
        try {
            return root.isRootMode() && root.isRootAvailable();
        } catch (Exception e) {
            Log.w(TAG, "root probe failed", e);
            return false;
        }
    }

    /** Escapes a value for single quotes inside the root shell script. */
    @NonNull
    static String shellQuote(@NonNull String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    /**
     * Runs a script through the app's root channel ({@link RootManager}) instead of
     * spawning {@code su} directly. stdout and stderr are merged because callers
     * surface the combined text to the user.
     */
    @NonNull
    public static CommandResult runRoot(@NonNull Context context, @NonNull String script, int timeoutSeconds) {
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