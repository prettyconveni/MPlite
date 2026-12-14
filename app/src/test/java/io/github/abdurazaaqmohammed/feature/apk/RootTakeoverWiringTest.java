package io.github.abdurazaaqmohammed.feature.apk;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Guards the two decisions that cannot be seen in a screenshot:
 *
 * <ol>
 *   <li>No Xposed footprint. Any app holding {@code QUERY_ALL_PACKAGES} can read
 *       {@code xposedmodule}/{@code xposedminversion} meta-data and open this APK
 *       to look for {@code assets/xposed_init} — that is detectable regardless of
 *       hook scope, so the takeover deliberately does not ship one.</li>
 *   <li>The root takeover only disables one entry activity, and never trusts its
 *       own exit status: it verifies through {@code dumpsys ... disabledComponents}
 *       because on this ROM {@code pm enable ... >> file} fails with "Failure
 *       calling service package: Failed transaction".</li>
 * </ol>
 */
public class RootTakeoverWiringTest {

    private static final String MANIFEST = "app/src/main/AndroidManifest.xml";
    private static final String APP_GRADLE = "app/build.gradle";
    private static final String MANAGER =
            "app/src/main/java/io/github/abdurazaaqmohammed/feature/apk/DefaultInstallerManager.java";
    private static final String WATCHDOG_DIR = "watchdog_module";
    private static final String HOOK_CLASS =
            "app/src/main/java/io/github/abdurazaaqmohammed/feature/apk/SystemInstallerXposedHook.java";

    @Test
    public void apkCarriesNoXposedFootprint() throws IOException {
        String manifest = readRepoText(MANIFEST);
        assertFalse("manifest must not declare xposedmodule", manifest.contains("xposedmodule"));
        assertFalse("manifest must not declare xposedminversion", manifest.contains("xposedminversion"));
        assertFalse("manifest must not declare xposeddescription", manifest.contains("xposeddescription"));

        assertFalse("assets/xposed_init must not exist",
                locateRepoFileOrNull("app/src/main/assets/xposed_init") != null);
        assertFalse("the hook class must be gone", locateRepoFileOrNull(HOOK_CLASS) != null);

        String gradle = readRepoText(APP_GRADLE);
        assertFalse("the xposed api must not be a dependency",
                gradle.contains("de.robv.android.xposed"));
    }

    @Test
    public void takeoverDisablesOnlyTheInstallerEntryActivity() throws IOException {
        String manager = readRepoText(MANAGER);
        assertTrue("must target the entry activity, not the package",
                manager.contains("com.android.packageinstaller/.InstallStart"));
        // Disabling the whole package would break uninstall dialogs and session
        // confirmation; PackageInstallerService itself lives in system_server.
        assertFalse("must never disable the whole installer package",
                manager.contains("pm disable 'com.android.packageinstaller'"));
    }

    @Test
    public void takeoverVerifiesInsteadOfTrustingExitCodes() throws IOException {
        String manager = readRepoText(MANAGER);
        // Verified outcome, not assumption: the watchdog and the switch both read
        // disabledComponents back out of dumpsys.
        assertTrue("must verify through dumpsys disabledComponents",
                manager.contains("disabledComponents"));
        // Never hand pm a file as stdout: `pm enable ... >> file` fails on this ROM
        // while the same command piped to a reader succeeds.
        int pmEnable = manager.indexOf("pm enable '");
        int pmDisable = manager.indexOf("pm disable '");
        assertTrue("pm enable must be present", pmEnable > 0);
        assertTrue("pm disable must be present", pmDisable > 0);
        for (int idx : new int[]{pmEnable, pmDisable}) {
            String tail = manager.substring(idx, Math.min(manager.length(), idx + 120));
            assertFalse("pm must not be redirected to a file: " + tail, tail.contains(">>"));
        }
    }

    @Test
    public void takeoverAlsoNeutralisesTheCurrentThirdPartyHandler() throws IOException {
        String manager = readRepoText(MANAGER);
        // Measured on device: with only .InstallStart disabled, APK intents fell
        // through to com.rosan.installer.x.revived (the user's previous default),
        // so the takeover would never reach MPlite. The competing activity is
        // therefore disabled too and recorded for restore.
        assertTrue("must re-probe after disabling the platform entry",
                manager.contains("HandlerState next = queryApkHandler(context)"));
        assertTrue("the probe must happen after the first disable step",
                manager.indexOf("takeover step 1") < manager.indexOf("HandlerState next = queryApkHandler"));
        assertTrue("must record it for the watchdog", manager.contains("also_disabled="));
        String service = readRepoText(WATCHDOG_DIR + "/service.sh");
        assertTrue("watchdog must restore the competing entry", service.contains("also_disabled"));
        String boot = readRepoText(WATCHDOG_DIR + "/boot-completed.sh");
        assertTrue("a healthy boot must keep the competing entry recorded",
                boot.contains("also_disabled=${also_disabled:-}"));
    }

    @Test
    public void watchdogRestoresBeforeItClearsTheFlag() throws IOException {
        for (String script : new String[]{"post-fs-data.sh", "service.sh", "boot-completed.sh"}) {
            assertTrue(script + " must ship in " + WATCHDOG_DIR,
                    locateRepoFileOrNull(WATCHDOG_DIR + "/" + script) != null);
        }
        String service = readRepoText(WATCHDOG_DIR + "/service.sh");
        assertTrue("service.sh must confirm through dumpsys",
                service.contains("disabledComponents"));
        // Clearing the state before the component is really back would make the
        // guard report success while the device stays unable to resolve installs.
        int verify = service.indexOf("disabledComponents");
        int clear = service.indexOf("fail_count=0");
        assertTrue("service.sh must verify before clearing the state", verify > 0 && clear > verify);
        assertTrue("service.sh must wait for the package service",
                service.contains("service check package"));
    }

    private static String readRepoText(String relativePath) throws IOException {
        byte[] raw = Files.readAllBytes(locateRepoFile(relativePath).toPath());
        return new String(raw, StandardCharsets.UTF_8);
    }

    private static File locateRepoFile(String relativePath) {
        File found = locateRepoFileOrNull(relativePath);
        if (found == null) throw new AssertionError("Cannot locate " + relativePath);
        return found;
    }

    private static File locateRepoFileOrNull(String relativePath) {
        File direct = new File(relativePath);
        if (direct.exists()) return direct;
        File fromModule = new File("..", relativePath);
        if (fromModule.exists()) return fromModule;
        File dir = new File(".").getAbsoluteFile();
        for (int depth = 0; depth < 6 && dir != null; depth++) {
            File candidate = new File(dir, relativePath);
            if (candidate.exists()) return candidate;
            dir = dir.getParentFile();
        }
        return null;
    }
}
