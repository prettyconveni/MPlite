package io.github.abdurazaaqmohammed.feature.apk;

import android.content.Context;

import androidx.annotation.NonNull;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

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
    public static Status queryStatus() {
        CommandResult res = runSu(
                "echo ROOT_OK;" +
                "[ -f '" + MODULE_DIR + "/module.prop' ] && echo MOD_INSTALLED;" +
                "[ -f '" + MODULE_DIR + "/update' ] && echo REBOOT_REQ;" +
                "[ -f '" + FLAG_PATH + "' ] && echo FLAG_ON"
        );
        if (!res.success || !res.output.contains("ROOT_OK")) {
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
        return runSu(cmd);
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

        CommandResult res = runSu(installCmd);
        //noinspection ResultOfMethodCallIgnored
        outZip.delete();
        return res;
    }

    @NonNull
    private static CommandResult runSu(@NonNull String script) {
        Process process = null;
        try {
            process = new ProcessBuilder("su", "-c", script)
                    .redirectErrorStream(true)
                    .start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(line);
                }
            }
            boolean finished = process.waitFor(20, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return new CommandResult(false, "su command timed out");
            }
            return new CommandResult(process.exitValue() == 0, sb.toString().trim());
        } catch (Exception e) {
            return new CommandResult(false, e.getMessage() != null ? e.getMessage() : "su execution error");
        } finally {
            if (process != null) {
                process.destroy();
            }
        }
    }
}
