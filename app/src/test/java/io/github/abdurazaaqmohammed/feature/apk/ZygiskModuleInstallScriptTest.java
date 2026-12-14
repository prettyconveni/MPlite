package io.github.abdurazaaqmohammed.feature.apk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Guards the two things that made the "install / update Zygisk module" button
 * silently do nothing on a real device:
 *
 * <ol>
 *   <li>the bundled module archive carried CRLF {@code module.prop} /
 *       {@code customize.sh} / {@code service.sh}, which module managers feed
 *       straight into a shell ({@code set_perm_recursive ... 0644\r});</li>
 *   <li>the install script itself was never syntax-checked outside a phone.</li>
 * </ol>
 *
 * <p>Both are machine-checkable here, so a regression fails the build instead of
 * only failing in someone's hand.
 */
public class ZygiskModuleInstallScriptTest {

    private static final String ASSET_ZIP = "app/src/main/assets/mplite_installer_hook.zip";

    // ---------------------------------------------------------------- script --

    @Test
    public void installScriptIsPosixCleanAndCarriesEveryStep() {
        String script = DefaultInstallerManager.buildInstallScript(
                "com.system.power", "/data/data/com.system.power/cache/mplite_installer_hook.zip");

        assertFalse("Script must not contain CR characters", script.contains("\r"));
        assertTrue("Script must start from a STEP marker", script.contains("STEP:start"));
        assertTrue("Script must report a machine-readable success marker",
                script.contains(DefaultInstallerManager.MARKER_OK));
        assertTrue("Script must publish the target package",
                script.contains(DefaultInstallerManager.TARGET_PKG_PATH));
        assertTrue("Script must try the KernelSU/APatch CLI",
                script.contains("/data/adb/ksud") && script.contains("module install"));
        assertTrue("Script must try the Magisk CLI", script.contains("--install-module"));
        assertTrue("Script must fall back to a manual extract",
                script.contains("STEP:manual_install"));
        assertTrue("Manual path needs busybox when unzip is absent",
                script.contains("/data/adb/ksu/bin/busybox"));
        assertTrue("Manual path must strip CR from the extracted scripts",
                script.contains("tr -d '\\r'"));
        assertTrue("Module must be post-checked before reporting success",
                script.contains("FAIL:postcheck_module_prop_missing"));
        assertTrue("Reboot marker must be written",
                script.contains("/update'") || script.contains("/update\""));
        assertTrue("Takeover flag must exist after install",
                script.contains(DefaultInstallerManager.FLAG_PATH));
    }

    @Test
    public void installScriptQuotesSingleQuotesInPaths() {
        String script = DefaultInstallerManager.buildInstallScript(
                "com.system.power", "/data/data/com.system.power/cache/it's here.zip");
        assertTrue("A quote in the zip path must be escaped for the root shell",
                script.contains("it'\\''s here.zip"));
    }

    @Test
    public void installScriptPassesShSyntaxCheck() throws Exception {
        String script = DefaultInstallerManager.buildInstallScript(
                "com.system.power", "/data/data/com.system.power/cache/mplite_installer_hook.zip");
        File tmp = File.createTempFile("mplite_install", ".sh");
        try {
            Files.write(tmp.toPath(), script.getBytes(StandardCharsets.UTF_8));
            // Keep a copy in the build tree: when this test fails, the script that
            // was rejected is right there to read instead of being reconstructed.
            File dump = new File("build/tmp/mplite_install_script.sh");
            //noinspection ResultOfMethodCallIgnored
            dump.getParentFile().mkdirs();
            Files.write(dump.toPath(), script.getBytes(StandardCharsets.UTF_8));
            int rc = runShellSyntaxCheck(tmp);
            assertEquals("sh -n rejected the install script (rc=" + rc + ")", 0, rc);
        } catch (java.io.IOException noShell) {
            // Windows hosts without a POSIX sh: the string invariants above still
            // run; CI (Linux) always exercises the real syntax check.
            System.err.println("sh not available, skipping syntax check: " + noShell);
        } finally {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    // ------------------------------------------------------------------ asset --

    @Test
    public void bundledModuleArchiveHasNoCrLf() throws Exception {
        File zip = locateRepoFile(ASSET_ZIP);
        try (ZipFile zf = new ZipFile(zip)) {
            for (String member : new String[]{"module.prop", "customize.sh", "service.sh"}) {
                ZipEntry entry = zf.getEntry(member);
                assertTrue("Bundled module is missing " + member, entry != null);
                byte[] data = readAll(zf.getInputStream(entry));
                assertFalse(member + " in the bundled module must be LF-only",
                        new String(data, StandardCharsets.ISO_8859_1).contains("\r"));
            }
        }
    }

    @Test
    public void bundledModuleDeclaresTheDirectoryNameAsItsId() throws Exception {
        File zip = locateRepoFile(ASSET_ZIP);
        String prop;
        try (ZipFile zf = new ZipFile(zip)) {
            prop = new String(readAll(zf.getInputStream(zf.getEntry("module.prop"))),
                    StandardCharsets.UTF_8);
        }
        assertTrue("module.prop id must match the installed directory name",
                prop.startsWith("id=" + DefaultInstallerManager.MODULE_ID + "\n"));
        assertTrue("Hardcoded path and module id must agree",
                DefaultInstallerManager.MODULE_DIR.endsWith("/" + DefaultInstallerManager.MODULE_ID));
        try (ZipFile zf = new ZipFile(zip)) {
            assertTrue("The Zygisk payload for arm64 is missing",
                    zf.getEntry("zygisk/arm64-v8a.so") != null);
            assertTrue("The Zygisk payload for armv7 is missing",
                    zf.getEntry("zygisk/armeabi-v7a.so") != null);
            // A payload that drags a C++ runtime into zygote breaks Zygisk Next's
            // PLT trampoline on Android 17 and kills zygote64 (the libc++ build was
            // ~348 KB; the C-only one is ~17 KB). Fail the build if it grows back.
            long arm64 = zf.getEntry("zygisk/arm64-v8a.so").getSize();
            assertTrue("arm64 payload is " + arm64 + " bytes — is a C++ runtime linked in again?",
                    arm64 > 0 && arm64 < 64 * 1024);
            byte[] so = readAll(zf.getInputStream(zf.getEntry("zygisk/arm64-v8a.so")));
            assertTrue("payload still contains the experimental gate string",
                    indexOf(so, "mplite_hook_experimental".getBytes(StandardCharsets.US_ASCII)) >= 0);
            assertTrue("payload must not carry CONFIRM_INSTALL",
                    indexOf(so, "CONFIRM_INSTALL".getBytes(StandardCharsets.US_ASCII)) < 0);
            assertTrue("payload must not reference libc++_shared",
                    indexOf(so, "libc++_shared".getBytes(StandardCharsets.US_ASCII)) < 0);
        }
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= haystack.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    // ---------------------------------------------------------------- helpers --

    private static int runShellSyntaxCheck(File script) throws Exception {
        for (String shell : new String[]{"sh", "bash"}) {
            try {
                Process p = new ProcessBuilder(shell, "-n", script.getAbsolutePath())
                        .redirectErrorStream(true).start();
                byte[] out = readAll(p.getInputStream());
                int rc = p.waitFor();
                if (rc != 0) {
                    System.err.println(shell + " -n output: " + new String(out, StandardCharsets.UTF_8));
                }
                return rc;
            } catch (java.io.IOException notFound) {
                // try the next shell
            }
        }
        throw new java.io.IOException("no POSIX shell on PATH");
    }

    private static byte[] readAll(InputStream in) throws Exception {
        try (InputStream is = in) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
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
