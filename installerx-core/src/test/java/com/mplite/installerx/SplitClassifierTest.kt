package com.mplite.installerx

import com.mplite.installerx.model.SplitEntry
import com.mplite.installerx.model.SplitType
import com.mplite.installerx.parser.SplitClassifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SplitClassifierTest {

    @Test
    fun classifiesAbiDensityLanguageAndFeatureSplits() {
        val abi = SplitClassifier.classify("split_config.arm64_v8a.apk")
        assertEquals(SplitType.ARCHITECTURE, abi.type)
        assertEquals("arm64-v8a", abi.configValue)

        val dpi = SplitClassifier.classify("split_config.xxhdpi.apk")
        assertEquals(SplitType.DENSITY, dpi.type)
        assertEquals("xxhdpi", dpi.configValue)

        val lang = SplitClassifier.classify("split_config.zh.apk")
        assertEquals(SplitType.LANGUAGE, lang.type)
        assertEquals("zh", lang.configValue)

        val feature = SplitClassifier.classify("split_dynamic_camera.apk")
        assertEquals(SplitType.FEATURE, feature.type)
    }

    @Test
    fun selectsOptimalSplitsForArm64XxhdpiZhDevice() {
        val dummy = File("bundle.apks")
        val raw = listOf(
            "split_config.arm64_v8a.apk",
            "split_config.armeabi_v7a.apk",
            "split_config.x86_64.apk",
            "split_config.hdpi.apk",
            "split_config.xxhdpi.apk",
            "split_config.xxxhdpi.apk",
            "split_config.zh.apk",
            "split_config.fr.apk",
            "split_feature_extra.apk",
        ).map { name ->
            val cls = SplitClassifier.classify(name)
            SplitEntry(
                entryName = name,
                fileName = name,
                sizeBytes = 1024L,
                splitType = cls.type,
                configValue = cls.configValue,
                displayLabel = cls.displayLabel,
                recommended = false,
                selected = false,
                sourceFile = dummy,
                zipEntryName = name,
            )
        }

        val selected = SplitClassifier.applyOptimalSelectionForDevice(
            splits = raw,
            supportedAbis = listOf("arm64-v8a", "armeabi-v7a"),
            deviceDpi = 440,
            deviceLanguages = setOf("zh", "zh-cn"),
        ).associateBy { it.fileName }

        assertTrue(selected.getValue("split_config.arm64_v8a.apk").selected)
        assertFalse(selected.getValue("split_config.armeabi_v7a.apk").selected)
        assertFalse(selected.getValue("split_config.x86_64.apk").selected)

        assertTrue(selected.getValue("split_config.xxhdpi.apk").selected)
        assertFalse(selected.getValue("split_config.hdpi.apk").selected)
        assertFalse(selected.getValue("split_config.xxxhdpi.apk").selected)

        assertTrue(selected.getValue("split_config.zh.apk").selected)
        assertFalse(selected.getValue("split_config.fr.apk").selected)

        assertTrue(selected.getValue("split_feature_extra.apk").selected)
    }
}
