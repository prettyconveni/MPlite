package io.github.abdurazaaqmohammed.feature.apk;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Guards the decisions that cannot be seen in a screenshot:
 *
 * <ol>
 *   <li><b>No component is ever disabled.</b> The default handler is a resolver
 *       preference, so nothing may call {@code pm disable}/{@code pm enable} and
 *       the watchdog module that used to undo that damage must stay deleted.</li>
 *   <li>The relay is a resolver candidate: without the intent filter the app can
 *       never be offered, whatever the preference says.</li>
 *   <li>The InxLocker fallback ships inside the APK, unmodified, with its notice,
 *       and is installed through {@code pm install} rather than extracted into
 *       the app's own storage where the package manager cannot read it.</li>
 *   <li>No Xposed footprint of our own: the bundled module is a separate package,
 *       so this APK must still carry no {@code xposedmodule} meta-data and no
 *       {@code assets/xposed_init}.</li>
 * </ol>
 */
public class DefaultHandlerWiringTest {

    private static final String MANIFEST = "app/src/main/AndroidManifest.xml";
    private static final String APP_GRADLE = "app/build.gradle";
    private static final String MANAGER =
            "app/src/main/java/io/github/abdurazaaqmohammed/feature/apk/DefaultInstallerManager.java";
    private static final String FALLBACK =
            "app/src/main/java/io/github/abdurazaaqmohammed/feature/apk/XposedFallbackInstaller.java";
    private static final String LOCKER_ASSET = "app/src/main/assets/inxlocker.apk";
    private static final String LOCKER_NOTICE = "app/src/main/assets/inxlocker-NOTICE.txt";
    private static final String HOOK_CLASS =
            "app/src/main/java/io/github/abdurazaaqmohammed/feature/apk/SystemInstallerXposedHook.java";

    @Test
    public void noComponentIsEverDisabled() throws IOException {
        String manager = readRepoText(MANAGER);
        assertFalse("the default-handler path must never disable a component",
                manager.contains("pm disable"));
        assertFalse("the default-handler path must never enable a component",
                manager.contains("pm enable"));
        assertFalse("InstallStart must not be targeted at all any more",
                manager.contains("InstallStart"));
        // The APatch module existed only to undo a disabled component. With nothing
        // disabled there is nothing to watch, and a stale copy on a device would
        // fight this code.
        assertTrue("the watchdog module directory must be gone",
                locateRepoFileOrNull("watchdog_module") == null);
    }

    @Test
    public void defaultSwitchOnlyTouchesPreferences() throws IOException {
        String manager = readRepoText(MANAGER);
        assertTrue("must clear preferences through the supported command",
                manager.contains("clear-package-preferred-activities"));
        // Reading the framework's own record is what makes "did Always stick"
        // answerable without root.
        assertTrue("must read the preferred-activity record back",
                manager.contains("getPreferredActivities"));
        // Only the framework resolver offers "Always"; a chooser we build would not.
        assertTrue("must hand the user to the system resolver",
                manager.contains("buildResolverIntent"));
        assertFalse("must not build a chooser: it has no Always button",
                manager.contains("Intent.createChooser"));
    }

    @Test
    public void relayIsAnApkIntentCandidate() throws IOException {
        String manifest = readRepoText(MANIFEST);
        assertTrue("relay activity must stay exported",
                manifest.contains("SystemPackageInstallerActivity"));
        assertTrue("must accept the APK mime type",
                manifest.contains("application/vnd.android.package-archive"));
        assertTrue("must handle VIEW", manifest.contains("android.intent.action.VIEW"));
        assertTrue("must be a DEFAULT candidate",
                manifest.contains("android.intent.category.DEFAULT"));
    }

    @Test
    public void inxLockerFallbackShipsUnmodified() throws IOException {
        File asset = locateRepoFileOrNull(LOCKER_ASSET);
        assertNotNull("the bundled module APK must exist", asset);
        // Guards against a text stub or a Git LFS pointer taking its place.
        assertTrue("bundled module looks truncated: " + asset.length(),
                asset.length() > 1_000_000);
        assertNotNull("its provenance notice must ship next to it",
                locateRepoFileOrNull(LOCKER_NOTICE));

        String fallback = readRepoText(FALLBACK);
        assertTrue("must install through pm install",
                fallback.contains("pm install"));
        // An APK inside this app's private cache is unreadable for the package
        // manager under SELinux; staging in /data/local/tmp is what makes it work.
        assertTrue("must stage the module where the installer can read it",
                fallback.contains("/data/local/tmp/"));
        assertTrue("must not silently claim the module is active",
                fallback.contains("isLsposedInstalled"));
    }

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