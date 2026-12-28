package io.github.abdurazaaqmohammed.feature.system;

import static org.junit.Assert.assertEquals;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;

public class TerminalWorkingDirTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void privilegedKeepsInaccessibleWorkingDir() {
        String restricted = "/data/.000/hp/1/和平精英";
        String resolved = TerminalActivity.resolveWorkingDirPath(
                restricted, restricted + "/Vulkan启动.sh", true, "/storage/emulated/0");
        assertEquals(restricted, resolved);
    }

    @Test
    public void privilegedFallsBackToScriptParent() {
        String script = "/data/.000/hp/1/和平精英/Vulkan启动.sh";
        String expected = "/data/.000/hp/1/和平精英";
        String resolved = TerminalActivity.resolveWorkingDirPath(
                null, script, true, "/storage/emulated/0");
        assertEquals(expected, resolved);
    }

    @Test
    public void nonPrivilegedFallsBackWhenDirMissing() {
        String fallback = "/storage/emulated/0";
        String resolved = TerminalActivity.resolveWorkingDirPath(
                "/data/.000/hp/1/和平精英",
                "/data/.000/hp/1/和平精英/Vulkan启动.sh",
                false,
                fallback);
        assertEquals(fallback, resolved);
    }

    @Test
    public void nonPrivilegedReturnsExistingDirectory() throws Exception {
        File dir = tempFolder.newFolder("script_dir");
        String resolved = TerminalActivity.resolveWorkingDirPath(
                dir.getAbsolutePath(), null, false, "/storage/emulated/0");
        assertEquals(dir.getAbsolutePath(), resolved);
    }
}
