package io.github.abdurazaaqmohammed.ui.viewer;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Verifies parsing of the root find stat output used by SharedPathResolver. */
public class SharedPathResolverStatTest {

    @Test
    public void picksSizeMatchOverFirstPath() {
        String out = ""
                + "100::/data/data/a/files/notes.txt\n"
                + "42::/data/user/0/b/cache/notes.txt\n";
        SharedPathResolver.Hit hit = SharedPathResolver.hitFromStatOutput(out, 42L);
        assertEquals("/data/user/0/b/cache/notes.txt", hit.path);
        assertTrue(hit.sizeMatched);
    }

    @Test
    public void fallsBackToFirstNameMatch() {
        String out = ""
                + "100::/data/data/a/files/notes.txt\n"
                + "200::/data/user/0/b/cache/notes.txt\n";
        SharedPathResolver.Hit hit = SharedPathResolver.hitFromStatOutput(out, 42L);
        assertEquals("/data/data/a/files/notes.txt", hit.path);
        assertTrue(!hit.sizeMatched);
    }

    @Test
    public void skipsGarbageAndEmptyLines() {
        String out = ""
                + "find: '/data/user_de/0/x': No such file or directory\n"
                + "\n"
                + "not-a-stat-line\n"
                + "55::/data/data/c/d/cfg.json\n";
        SharedPathResolver.Hit hit = SharedPathResolver.hitFromStatOutput(out, 55L);
        assertEquals("/data/data/c/d/cfg.json", hit.path);
        assertTrue(hit.sizeMatched);
    }

    @Test
    public void nullAndNoOutputYieldNull() {
        assertNull(SharedPathResolver.hitFromStatOutput(null, 10L));
        assertNull(SharedPathResolver.hitFromStatOutput("", 10L));
    }

    @Test
    public void stripUserFromAuthorityHandlesUserPrefix() {
        assertEquals("com.tencent.mm.external.fileprovider",
                SharedPathResolver.stripUserFromAuthority("0@com.tencent.mm.external.fileprovider"));
        assertEquals("com.example.provider",
                SharedPathResolver.stripUserFromAuthority("10@com.example.provider"));
        assertEquals("com.example.provider",
                SharedPathResolver.stripUserFromAuthority("com.example.provider"));
        assertEquals("notnum@com.example.provider",
                SharedPathResolver.stripUserFromAuthority("notnum@com.example.provider"));
        assertNull(SharedPathResolver.stripUserFromAuthority(null));
    }

    @Test
    public void matchesAuthorityHandlesSingleAndMulti() {
        assertTrue(SharedPathResolver.matchesAuthority("a.b.c", "a.b.c"));
        assertTrue(SharedPathResolver.matchesAuthority("a.b.c;d.e.f; g.h.i ", "d.e.f"));
        assertTrue(SharedPathResolver.matchesAuthority("a.b.c;d.e.f; g.h.i ", "g.h.i"));
        assertFalse(SharedPathResolver.matchesAuthority("a.b.c;d.e.f", "a.b"));
        assertFalse(SharedPathResolver.matchesAuthority(null, "a.b.c"));
    }

    @Test
    public void normalizeProcFdRawPathMapsAndroidPaths() {
        assertEquals("/data/user/0/com.tencent.mm/files/a.apk",
                SharedPathResolver.normalizeProcFdRawPath("/data_mirror/data_ce/null/0/com.tencent.mm/files/a.apk"));
        assertEquals("/data/user_de/0/com.example/cache/b.txt",
                SharedPathResolver.normalizeProcFdRawPath("/data_mirror/data_de/null/0/com.example/cache/b.txt"));
        assertEquals("/storage/emulated/0/Download/c.zip",
                SharedPathResolver.normalizeProcFdRawPath("/data/media/0/Download/c.zip"));
        assertEquals("/storage/emulated/0/Android/data/com.tencent.mm/MicroMsg/Download/d.pdf",
                SharedPathResolver.normalizeProcFdRawPath("/mnt/pass_through/0/emulated/0/Android/data/com.tencent.mm/MicroMsg/Download/d.pdf"));
        assertEquals("/storage/emulated/0/Download/e.apk",
                SharedPathResolver.normalizeProcFdRawPath("/mnt/user/0/self/primary/Download/e.apk"));
        assertEquals("/storage/emulated/0/Download/f.apk",
                SharedPathResolver.normalizeProcFdRawPath("/mnt/media_rw/emulated/0/Download/f.apk"));
        assertEquals("/storage/emulated/0/Download/g.apk",
                SharedPathResolver.normalizeProcFdRawPath("/storage/self/primary/Download/g.apk"));
        assertEquals("/storage/emulated/0/Download/h.apk",
                SharedPathResolver.normalizeProcFdRawPath("/sdcard/Download/h.apk"));
        assertNull(SharedPathResolver.normalizeProcFdRawPath("/storage/emulated/0/a.apk (deleted)"));
        assertNull(SharedPathResolver.normalizeProcFdRawPath("/memfd:test"));
        assertNull(SharedPathResolver.normalizeProcFdRawPath("pipe:[1234]"));
        assertNull(SharedPathResolver.normalizeProcFdRawPath("/proc/self/fd/3"));
    }

    @Test
    public void extractEmbeddedPathHandlesRawAndEncoded() {
        assertEquals("/storage/emulated/0/Download/test.apk",
                SharedPathResolver.extractEmbeddedPath("/external/storage/emulated/0/Download/test.apk"));
        assertEquals("/storage/emulated/0/Download/my+file.apk",
                SharedPathResolver.extractEmbeddedPath("/external/%2Fstorage%2Femulated%2F0%2FDownload%2Fmy+file.apk"));
        assertEquals("/storage/emulated/0/Pictures/a.png",
                SharedPathResolver.extractEmbeddedPath("/root/sdcard/Pictures/a.png"));
        assertEquals("/storage/emulated/0/Android/data/x/files/b.bin",
                SharedPathResolver.extractEmbeddedPath("/root/data/media/0/Android/data/x/files/b.bin"));
        assertEquals("/data/user/0/com.pkg/files/c.sh",
                SharedPathResolver.extractEmbeddedPath("/share/data/user/0/com.pkg/files/c.sh"));
        assertNull(SharedPathResolver.extractEmbeddedPath("/share/unrelated/file.txt"));
    }

    @Test
    public void toRootSearchPathRemapsEmulated() {
        assertEquals("/data/media", SharedPathResolver.toRootSearchPath("/storage/emulated"));
        assertEquals("/data/media/0/Android/data/com.tencent.mm",
                SharedPathResolver.toRootSearchPath("/storage/emulated/0/Android/data/com.tencent.mm"));
        assertEquals("/data/user/0/com.pkg",
                SharedPathResolver.toRootSearchPath("/data/user/0/com.pkg"));
    }
}
