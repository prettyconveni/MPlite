package io.github.abdurazaaqmohammed.i18n;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Checks that language tags map to the supported language packs. */
public class LanguagePacksTagTest {

    @Test
    public void chineseTagsUseBundledApkResources() {
        assertNull(LanguagePacks.normalizeTag("zh-TW"));
        assertNull(LanguagePacks.normalizeTag("zh-Hant-TW"));
        assertNull(LanguagePacks.normalizeTag("zh-Hant"));
        assertNull(LanguagePacks.normalizeTag("zh-HK"));
        assertNull(LanguagePacks.normalizeTag("zh-rHK"));
        assertNull(LanguagePacks.normalizeTag("zh-MO"));
        assertNull(LanguagePacks.normalizeTag("zh-Hant-MO"));
        assertNull(LanguagePacks.normalizeTag("zh-SG"));
        // Chinese is bundled in APK resources (values-zh-rCN), not a downloadable pack.
        assertNull(LanguagePacks.packNameForTag("zh-TW"));
        assertNull(LanguagePacks.packNameForTag("zh-Hant-TW"));
    }

    @Test
    public void installedPackRefreshIsDueOnceADay() {
        long day = 24L * 60L * 60L * 1000L;
        assertTrue(LanguagePacks.isRefreshDue(0L, 1000L));
        assertFalse(LanguagePacks.isRefreshDue(1000L, 1000L + day - 1));
        assertTrue(LanguagePacks.isRefreshDue(1000L, 1000L + day));
    }

    @Test
    public void packNamesNormalizeAliases() {
        assertNull(LanguagePacks.normalizePackName("zh-CN"));
        assertNull(LanguagePacks.normalizePackName("zh-rCN"));
        assertNull(LanguagePacks.normalizePackName("zh_CN"));
        assertEquals("in", LanguagePacks.normalizePackName("id"));
        assertEquals("in", LanguagePacks.normalizePackName("in"));
        assertEquals("de", LanguagePacks.normalizePackName("de"));
        assertNull(LanguagePacks.normalizePackName("xx"));
        assertNull(LanguagePacks.normalizePackName(""));
        assertNull(LanguagePacks.normalizePackName(null));
        assertNull(LanguagePacks.tagForPackName("zh-rCN"));
        assertEquals("de", LanguagePacks.tagForPackName("de"));
        assertEquals("id", LanguagePacks.tagForPackName("in"));
        assertNull(LanguagePacks.tagForPackName("xx"));
    }

    @Test
    public void supportedTagsKeepTheirExistingMapping() {
        assertNull(LanguagePacks.normalizeTag("zh-CN"));
        assertNull(LanguagePacks.normalizeTag("zh-Hans-CN"));
        assertEquals("id", LanguagePacks.normalizeTag("in"));
        assertEquals("id", LanguagePacks.normalizeTag("id-ID"));
        assertEquals("ja", LanguagePacks.normalizeTag("ja-JP"));
        assertNull(LanguagePacks.packNameForTag("zh-CN"));
        assertEquals("in", LanguagePacks.packNameForTag("id"));
        assertNull(LanguagePacks.normalizeTag("en"));
        assertNull(LanguagePacks.normalizeTag("en-US"));
        assertNull(LanguagePacks.normalizeTag(null));
        assertNull(LanguagePacks.normalizeTag(""));
        assertNull(LanguagePacks.normalizeTag("xx"));
        assertNull(LanguagePacks.normalizeTag("zhfoo"));
    }
}
