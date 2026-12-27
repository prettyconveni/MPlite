package com.mplite.installerx

import com.mplite.installerx.executor.BinderPackageInstaller
import com.mplite.installerx.parser.ContainerAnalyzer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class InstallerCoreHelpersTest {

    @Test
    fun formatInstallErrorDetailDeduplicatesCodePrefix() {
        val code = "INSTALL_FAILED_MISSING_SPLIT"
        assertEquals(
            "INSTALL_FAILED_MISSING_SPLIT: Missing split for com.example",
            BinderPackageInstaller.formatInstallErrorDetail(
                code,
                "INSTALL_FAILED_MISSING_SPLIT: Missing split for com.example",
                1,
                -28,
            ),
        )
        assertEquals(
            "INSTALL_FAILED_MISSING_SPLIT: Missing split",
            BinderPackageInstaller.formatInstallErrorDetail(
                code,
                "Missing split",
                1,
                -28,
            ),
        )
        assertEquals(
            "INSTALL_FAILED_MISSING_SPLIT (status=1, legacy=-28)",
            BinderPackageInstaller.formatInstallErrorDetail(code, "", 1, -28),
        )
    }

    @Test
    fun parseManifestSplitFlagsDetectsIsSplitRequiredAndSplitName() {
        val baseRequiredAxml = buildMinimalAxml(
            strings = listOf(
                "manifest",
                "application",
                "requiredSplitTypes",
                "isSplitRequired",
                "base__abi",
            ),
            resIds = intArrayOf(0, 0, 0x0101064E, 0x01010591, 0),
            manifestAttrs = listOf(
                TestAttr(nameIdx = 2, rawValIdx = 4, dataType = 0x03, data = 4),
            ),
            appAttrs = listOf(
                TestAttr(nameIdx = 3, rawValIdx = -1, dataType = 0x12, data = -1),
            ),
        )
        val baseFlags = ContainerAnalyzer.parseManifestSplitFlags(baseRequiredAxml)
        assertTrue(baseFlags.isSplitRequired)
        assertNull(baseFlags.splitName)

        val splitAxml = buildMinimalAxml(
            strings = listOf(
                "manifest",
                "application",
                "split",
                "config.arm64_v8a",
            ),
            resIds = intArrayOf(0, 0, 0, 0),
            manifestAttrs = listOf(
                TestAttr(nameIdx = 2, rawValIdx = 3, dataType = 0x03, data = 3),
            ),
            appAttrs = emptyList(),
        )
        val splitFlags = ContainerAnalyzer.parseManifestSplitFlags(splitAxml)
        assertFalse(splitFlags.isSplitRequired)
        assertEquals("config.arm64_v8a", splitFlags.splitName)
    }

    @Test
    fun parseManifestSplitFlagsHandlesMalformedInputSafely() {
        val empty = ContainerAnalyzer.parseManifestSplitFlags(ByteArray(0))
        assertFalse(empty.isSplitRequired)
        assertNull(empty.splitName)

        val garbage = ContainerAnalyzer.parseManifestSplitFlags(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9))
        assertFalse(garbage.isSplitRequired)
        assertNull(garbage.splitName)
    }

    private data class TestAttr(
        val nameIdx: Int,
        val rawValIdx: Int,
        val dataType: Int,
        val data: Int,
    )

    private fun buildMinimalAxml(
        strings: List<String>,
        resIds: IntArray,
        manifestAttrs: List<TestAttr>,
        appAttrs: List<TestAttr>,
    ): ByteArray {
        val stringPool = buildUtf16StringPool(strings)
        val resMap = buildResourceMap(resIds)
        val manifestElem = buildStartElement(nameIdx = 0, attrs = manifestAttrs)
        val appElem = buildStartElement(nameIdx = 1, attrs = appAttrs)

        val bodySize = stringPool.size + resMap.size + manifestElem.size + appElem.size
        val buf = ByteBuffer.allocate(8 + bodySize).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(0x0003) // RES_XML_TYPE
        buf.putShort(8)
        buf.putInt(8 + bodySize)
        buf.put(stringPool)
        buf.put(resMap)
        buf.put(manifestElem)
        buf.put(appElem)
        return buf.array()
    }

    private fun buildUtf16StringPool(strings: List<String>): ByteArray {
        val strData = ByteArrayOutputStream()
        val offsets = IntArray(strings.size)
        for (i in strings.indices) {
            offsets[i] = strData.size()
            val s = strings[i]
            val chars = s.toByteArray(Charsets.UTF_16LE)
            val lenBuf = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(s.length.toShort())
            strData.write(lenBuf.array())
            strData.write(chars)
            strData.write(0)
            strData.write(0)
        }
        val rawBytes = strData.toByteArray()
        val stringsStart = 28 + strings.size * 4
        val chunkSize = stringsStart + rawBytes.size
        val buf = ByteBuffer.allocate(chunkSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(0x0001) // RES_STRING_POOL_TYPE
        buf.putShort(28)
        buf.putInt(chunkSize)
        buf.putInt(strings.size)
        buf.putInt(0) // styleCount
        buf.putInt(0) // flags (UTF-16)
        buf.putInt(stringsStart)
        buf.putInt(0) // stylesStart
        offsets.forEach { buf.putInt(it) }
        buf.put(rawBytes)
        return buf.array()
    }

    private fun buildResourceMap(resIds: IntArray): ByteArray {
        val chunkSize = 8 + resIds.size * 4
        val buf = ByteBuffer.allocate(chunkSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(0x0180) // RES_XML_RESOURCE_MAP_TYPE
        buf.putShort(8)
        buf.putInt(chunkSize)
        resIds.forEach { buf.putInt(it) }
        return buf.array()
    }

    private fun buildStartElement(nameIdx: Int, attrs: List<TestAttr>): ByteArray {
        val headerSize = 16
        val extSize = 20
        val attrSize = 20
        val chunkSize = headerSize + extSize + attrs.size * attrSize
        val buf = ByteBuffer.allocate(chunkSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(0x0102) // RES_XML_START_ELEMENT_TYPE
        buf.putShort(headerSize.toShort())
        buf.putInt(chunkSize)
        buf.putInt(1) // lineNumber
        buf.putInt(-1) // comment
        buf.putInt(-1) // ns
        buf.putInt(nameIdx) // name
        buf.putShort(extSize.toShort()) // attributeStart
        buf.putShort(attrSize.toShort()) // attributeSize
        buf.putShort(attrs.size.toShort()) // attributeCount
        buf.putShort(0) // idIndex
        buf.putShort(0) // classIndex
        buf.putShort(0) // styleIndex
        for (a in attrs) {
            buf.putInt(-1) // ns
            buf.putInt(a.nameIdx)
            buf.putInt(a.rawValIdx)
            buf.putShort(8) // TypedValue.size
            buf.put(0) // res0
            buf.put(a.dataType.toByte())
            buf.putInt(a.data)
        }
        return buf.array()
    }
}
