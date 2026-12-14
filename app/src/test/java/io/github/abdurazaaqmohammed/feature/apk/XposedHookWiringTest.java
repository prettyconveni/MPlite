package io.github.abdurazaaqmohammed.feature.apk;

import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Guards the LSPosed entry point against being silently compiled away.
 *
 * <p>LSPosed reads {@code assets/xposed_init} and instantiates that class by name
 * inside system_server. R8 cannot see that reference, so a release build without
 * an explicit keep rule drops the whole hook — it was checked on-device: the
 * class was simply absent from classes*.dex and the module loaded nothing at all
 * while looking perfectly installed. These assertions are cheap and catch exactly
 * that regression (removed keep rule, renamed class, missing asset).
 */
public class XposedHookWiringTest {

    private static final String HOOK_CLASS =
            "io.github.abdurazaaqmohammed.feature.apk.SystemInstallerXposedHook";
    private static final String INIT_ASSET = "app/src/main/assets/xposed_init";
    private static final String PROGUARD = "app/proguard-rules.pro";
    private static final String HOOK_SOURCE =
            "app/src/main/java/io/github/abdurazaaqmohammed/feature/apk/SystemInstallerXposedHook.java";

    @Test
    public void xposedInitNamesTheHookClass() throws IOException {
        String init = readRepoText(INIT_ASSET).trim();
        assertTrue("xposed_init must name exactly the hook class, was: " + init,
                HOOK_CLASS.equals(init));
    }

    @Test
    public void proguardKeepsTheHookClass() throws IOException {
        // Without this keep rule R8 treats the hook as dead code: nothing in the
        // app references it, only LSPosed does, by name.
        String rules = readRepoText(PROGUARD);
        assertTrue("proguard-rules.pro must keep " + HOOK_CLASS,
                rules.contains("-keep class " + HOOK_CLASS));
    }

    @Test
    public void hookTargetsTheResolvedAndroid17Method() throws IOException {
        String source = readRepoText(HOOK_SOURCE);
        // Confirmed on the device's own services.jar (SDK 37):
        //   com.android.server.wm.ActivityStarter.execute:()I
        //   com.android.server.wm.ActivityStarter.mRequest:L...ActivityStarter$Request;
        // Hooking executeRequest(Request) instead leaves a stale ActivityInfo and
        // AMS then instantiates our activity inside the installer's process
        // (ClassNotFoundException on OppoPackageInstaller.apk).
        assertTrue("hook must target ActivityStarter",
                source.contains("\"com.android.server.wm.ActivityStarter\""));
        assertTrue("hook must hook execute(), not executeRequest()",
                source.contains("\"execute\"") && !source.contains("\"executeRequest\""));
        assertTrue("hook must read the mRequest field", source.contains("\"mRequest\""));
        assertTrue("hook must rewrite the Request.intent field", source.contains("\"intent\""));
        assertTrue("hook must clear the cached resolution fields",
                source.contains("activityInfo") && source.contains("resolveInfo"));
        // The gate has to be readable by system_server (uid 1000); /data/adb is 0700 root.
        assertTrue("gate must live in /data/local/tmp",
                source.contains("/data/local/tmp/mplite_takeover_enabled"));
        assertTrue("only VIEW / INSTALL_PACKAGE are accepted",
                source.contains("Intent.ACTION_VIEW")
                        && source.contains("Intent.ACTION_INSTALL_PACKAGE"));
    }

    private static String readRepoText(String relativePath) throws IOException {
        File file = locateRepoFile(relativePath);
        byte[] raw = Files.readAllBytes(file.toPath());
        return new String(raw, StandardCharsets.UTF_8);
    }

    private static File locateRepoFile(String relativePath) {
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
        throw new AssertionError("Cannot locate " + relativePath);
    }
}
