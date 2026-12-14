package io.github.abdurazaaqmohammed.feature.apk;

import android.content.Context;

import androidx.annotation.NonNull;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

import io.github.abdurazaaqmohammed.privilege.api.ShellSession.ShellResult;
import io.github.abdurazaaqmohammed.privilege.internal.RootManager;

public final class DefaultInstallerManager {

    public static final String ASSET_ZIP_NAME = "mplite_installer_hook.zip";
    public static final String MODULE_ID = "mplite_installer_hook";
    public static final String MODULE_DIR = "/data/adb/modules/" + MODULE_ID;
    public static final String FLAG_PATH = "/data/adb/mplite_takeover_enabled";
    /** Read by the Zygisk module so the hook follows this build's real applicationId. */
    public static final String TARGET_PKG_PATH = "/data/adb/mplite_target_pkg";

    public static final class Status {
        public final boolean rootAvailable;
        public final boolean moduleInstalled;
        public final boolean rebootRequired;
        public final boolean takeoverEnabled;

        public Status(boolean rootAvailable, boolean moduleInstalled, boolean rebootRequired, boolean takeoverEnabled) {
            this.rootAvailable = rootAvailable;
            this.moduleInstalled = moduleInstalled;
            this.rebootRequired = rebootRequired;
            this.takeoverEnabled = takeoverEnabled;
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
            return new Status(false, false, false, false);
        }

        // The probes are `[ -f ... ] && echo ...` one-liners. When a file is absent
        // the test returns 1, and because they are chained with ';' the last one
        // decides the script's exit status — so a device with working root but no
        // flag file yet used to exit 1 and be reported as "no root". Terminate with
        // `exit 0`; the markers, not the status, carry the state.
        CommandResult res = runRoot(context,
                "echo ROOT_OK;" +
                "[ -f '" + MODULE_DIR + "/module.prop' ] && echo MOD_INSTALLED;" +
                "[ -f '" + MODULE_DIR + "/update' ] && echo REBOOT_REQ;" +
                "[ -f '" + FLAG_PATH + "' ] && echo FLAG_ON;" +
                "exit 0"
        );
        if (!res.output.contains("ROOT_OK")) {
            // Root is granted but the shell never ran (channel turned off mid-flight,
            // or the manager rejected the call). Report "no root" so the card explains
            // itself instead of showing a half-filled state.
            return new Status(false, false, false, false);
        }
        boolean installed = res.output.contains("MOD_INSTALLED");
        boolean reboot = res.output.contains("REBOOT_REQ");
        boolean enabled = res.output.contains("FLAG_ON");
        return new Status(true, installed, reboot, enabled);
    }

    @NonNull
    public static CommandResult setTakeoverEnabled(@NonNull Context context, boolean enabled) {
        String cmd = enabled
                ? "mkdir -p /data/adb && touch '" + FLAG_PATH + "' && chmod 0644 '" + FLAG_PATH + "' && "
                        + writeTargetPkgCommand(context)
                : "rm -f '" + FLAG_PATH + "'";
        return runRoot(context, cmd);
    }

    /**
     * Shell snippet that publishes this build's package name for the Zygisk hook.
     * Written as root but world-readable (0644): system_server only needs to read it.
     */
    @NonNull
    private static String writeTargetPkgCommand(@NonNull Context context) {
        String pkg = context.getPackageName().replace("'", "'\\''");
        return "printf '%s' '" + pkg + "' > '" + TARGET_PKG_PATH + "' && chmod 0644 '" + TARGET_PKG_PATH + "'";
    }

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
            return new CommandResult(false, "Asset extract failed: " + e.getMessage());
        }

        String p = outZip.getAbsolutePath().replace("'", "'\\''");
        // Publish the package name before installing so a module that is already
        // active (flag on, no reboot needed) resolves to this build right away.
        //
        // ksud/apd are invoked by absolute path as well as via PATH: under KernelSU
        // the module manager lives at /data/adb/ksud and is not always on PATH for
        // the shell this app spawns.
        String installCmd =
                "mkdir -p /data/adb; " + writeTargetPkgCommand(context) + "; " +
                "ZIP='" + p + "'; " +
                "if command -v ksud >/dev/null 2>&1; then ksud module install \"$ZIP\"; " +
                "elif [ -x /data/adb/ksud ]; then /data/adb/ksud module install \"$ZIP\"; " +
                "elif command -v apd >/dev/null 2>&1; then apd module install \"$ZIP\"; " +
                "elif [ -x /data/adb/apd ]; then /data/adb/apd module install \"$ZIP\"; " +
                "elif command -v magisk >/dev/null 2>&1; then magisk --install-module \"$ZIP\"; " +
                "elif [ -x /sbin/magisk ]; then /sbin/magisk --install-module \"$ZIP\"; " +
                "elif [ -x /system/bin/magisk ]; then /system/bin/magisk --install-module \"$ZIP\"; " +
                "else echo 'No supported module manager CLI (ksud/apd/magisk) found' >&2; exit 127; fi";

        CommandResult res = runRoot(context, installCmd);
        //noinspection ResultOfMethodCallIgnored
        outZip.delete();
        return res;
    }

    /**
     * Runs a script through the app's root channel ({@link RootManager}) instead of
     * spawning {@code su} directly. stdout and stderr are merged because callers
     * surface the combined text to the user.
     */
    @NonNull
    private static CommandResult runRoot(@NonNull Context context, @NonNull String script) {
        RootManager root = RootManager.getInstance(context);
        if (root == null) {
            return new CommandResult(false, "Root manager unavailable");
        }
        try {
            ShellResult result = root.execute(script, 20);
            if (result == null) {
                return new CommandResult(false, "Root shell returned no result");
            }
            String out = result.output() == null ? "" : result.output().trim();
            String err = result.error() == null ? "" : result.error().trim();
            String merged = out.isEmpty() ? err : (err.isEmpty() ? out : out + "\n" + err);
            return new CommandResult(result.exitCode() == 0, merged);
        } catch (Exception e) {
            return new CommandResult(false, e.getMessage() != null ? e.getMessage() : "Root execution error");
        }
    }
}
