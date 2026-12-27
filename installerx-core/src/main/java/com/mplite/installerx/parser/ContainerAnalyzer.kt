// SPDX-License-Identifier: GPL-3.0-only
// Ported and adapted from InstallerX-Revived (https://github.com/wxxsfxyzm/InstallerX-Revived)
package com.mplite.installerx.parser

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Build
import com.mplite.installerx.model.ContainerType
import com.mplite.installerx.model.InstalledAppSnapshot
import com.mplite.installerx.model.ModuleInfo
import com.mplite.installerx.model.PackageAnalysis
import com.mplite.installerx.model.SignatureStatus
import com.mplite.installerx.model.SplitEntry
import com.mplite.installerx.model.SplitType
import com.mplite.installerx.model.VersionStatus
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.Properties
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * Analyzes single APKs, split APK lists, APKS/XAPK/APKM/multi-APK ZIP containers,
 * and Magisk/KernelSU/APatch module ZIPs.
 */
object ContainerAnalyzer {

    fun interface SiblingApkProvider {
        fun discoverReadableSiblings(
            context: Context,
            primaryFile: File,
            targetPackageName: String,
            targetVersionCode: Long,
        ): List<File>
    }

    @Volatile
    var siblingApkProvider: SiblingApkProvider? = null

    data class ManifestSplitFlags(
        val isSplitRequired: Boolean = false,
        val splitName: String? = null,
    )

    private const val RES_XML_TYPE = 0x0003
    private const val RES_STRING_POOL_TYPE = 0x0001
    private const val RES_XML_RESOURCE_MAP_TYPE = 0x0180
    private const val RES_XML_START_ELEMENT_TYPE = 0x0102
    private const val ATTR_IS_SPLIT_REQUIRED = 0x01010591
    private const val ATTR_REQUIRED_SPLIT_TYPES = 0x0101064E
    private const val TYPE_STRING = 0x03
    private const val TYPE_INT_BOOLEAN = 0x12
    private const val MAX_SIBLING_SCAN_FILES = 64

    fun inspectManifestSplitFlags(apkFile: File): ManifestSplitFlags {
        return try {
            ZipFile(apkFile).use { zip ->
                val entry = zip.getEntry("AndroidManifest.xml") ?: return ManifestSplitFlags()
                val bytes = zip.getInputStream(entry).use { it.readBytes() }
                parseManifestSplitFlags(bytes)
            }
        } catch (_: Throwable) {
            ManifestSplitFlags()
        }
    }

    internal fun parseManifestSplitFlags(bytes: ByteArray): ManifestSplitFlags {
        return try {
            if (bytes.size < 8) return ManifestSplitFlags()
            val fileType = readU16Le(bytes, 0)
            if (fileType != RES_XML_TYPE) return ManifestSplitFlags()
            val fileHeaderSize = readU16Le(bytes, 2)
            if (fileHeaderSize < 8 || fileHeaderSize > bytes.size) return ManifestSplitFlags()

            var strings: List<String> = emptyList()
            var resIds: IntArray = IntArray(0)
            var isSplitRequired = false
            var splitName: String? = null
            var seenManifest = false
            var seenApplication = false

            var pos = fileHeaderSize
            while (pos + 8 <= bytes.size) {
                val chunkType = readU16Le(bytes, pos)
                val chunkHeaderSize = readU16Le(bytes, pos + 2)
                val chunkSize = readU32Le(bytes, pos + 4)
                if (chunkSize < 8 || chunkHeaderSize < 8 || pos.toLong() + chunkSize.toLong() > bytes.size) {
                    break
                }
                when (chunkType) {
                    RES_STRING_POOL_TYPE -> {
                        strings = readStringPool(bytes, pos, chunkSize)
                    }
                    RES_XML_RESOURCE_MAP_TYPE -> {
                        val mapStart = pos + chunkHeaderSize
                        val count = (chunkSize - chunkHeaderSize) / 4
                        if (count > 0 && mapStart + count * 4 <= pos + chunkSize) {
                            resIds = IntArray(count) { i -> readI32Le(bytes, mapStart + i * 4) }
                        }
                    }
                    RES_XML_START_ELEMENT_TYPE -> {
                        val extPos = pos + chunkHeaderSize
                        if (extPos + 20 <= pos + chunkSize) {
                            val elemNameIdx = readI32Le(bytes, extPos + 4)
                            val elemName = strings.getOrNull(elemNameIdx)
                            val attrStart = readU16Le(bytes, extPos + 8)
                            val attrSize = readU16Le(bytes, extPos + 10)
                            val attrCount = readU16Le(bytes, extPos + 12)
                            if ((elemName == "manifest" || elemName == "application") && attrSize >= 20) {
                                if (elemName == "manifest") seenManifest = true
                                if (elemName == "application") seenApplication = true
                                val attrsBase = extPos + attrStart
                                for (i in 0 until attrCount) {
                                    val attrPos = attrsBase + i * attrSize
                                    if (attrPos + 20 > pos + chunkSize) break
                                    val attrNameIdx = readI32Le(bytes, attrPos + 4)
                                    val rawValueIdx = readI32Le(bytes, attrPos + 8)
                                    val dataType = bytes[attrPos + 15].toInt() and 0xFF
                                    val data = readI32Le(bytes, attrPos + 16)
                                    val attrResId = if (attrNameIdx in resIds.indices) resIds[attrNameIdx] else 0
                                    val attrName = strings.getOrNull(attrNameIdx)

                                    val strVal: String? = when {
                                        rawValueIdx in strings.indices -> strings[rawValueIdx]
                                        dataType == TYPE_STRING && data in strings.indices -> strings[data]
                                        else -> null
                                    }

                                    if (elemName == "manifest") {
                                        if (attrName == "split" && !strVal.isNullOrBlank()) {
                                            splitName = strVal.trim()
                                        }
                                        if ((attrResId == ATTR_REQUIRED_SPLIT_TYPES || attrName == "requiredSplitTypes") &&
                                            !strVal.isNullOrBlank()
                                        ) {
                                            isSplitRequired = true
                                        }
                                    } else if (elemName == "application") {
                                        if (attrResId == ATTR_IS_SPLIT_REQUIRED || attrName == "isSplitRequired") {
                                            val boolTrue = dataType == TYPE_INT_BOOLEAN && data != 0
                                            val strTrue = strVal?.equals("true", ignoreCase = true) == true
                                            if (boolTrue || strTrue) {
                                                isSplitRequired = true
                                            }
                                        }
                                    }
                                }
                                if (seenManifest && seenApplication) break
                            }
                        }
                    }
                }
                pos += chunkSize
            }
            ManifestSplitFlags(isSplitRequired = isSplitRequired, splitName = splitName)
        } catch (_: Throwable) {
            ManifestSplitFlags()
        }
    }

    private fun readStringPool(bytes: ByteArray, poolPos: Int, poolSize: Int): List<String> {
        if (poolSize < 28) return emptyList()
        val stringCount = readI32Le(bytes, poolPos + 8)
        val flags = readI32Le(bytes, poolPos + 16)
        val stringsStart = readI32Le(bytes, poolPos + 20)
        if (stringCount <= 0 || stringsStart < 28 || poolPos + 28 + stringCount.toLong() * 4L > poolPos + poolSize) {
            return emptyList()
        }
        val isUtf8 = (flags and 0x100) != 0
        val poolEnd = poolPos + poolSize
        val dataBase = poolPos + stringsStart
        val out = ArrayList<String>(stringCount)
        for (i in 0 until stringCount) {
            val offset = readI32Le(bytes, poolPos + 28 + i * 4)
            var p = dataBase + offset
            if (offset < 0 || p >= poolEnd) {
                out.add("")
                continue
            }
            if (isUtf8) {
                // Skip UTF-16 char length (1 or 2 bytes)
                val u16 = bytes[p].toInt() and 0xFF
                p += if ((u16 and 0x80) != 0) 2 else 1
                if (p >= poolEnd) {
                    out.add("")
                    continue
                }
                // Read UTF-8 byte length (1 or 2 bytes)
                val first = bytes[p].toInt() and 0xFF
                val byteLen = if ((first and 0x80) != 0) {
                    if (p + 1 >= poolEnd) {
                        out.add("")
                        continue
                    }
                    val second = bytes[p + 1].toInt() and 0xFF
                    p += 2
                    ((first and 0x7F) shl 8) or second
                } else {
                    p += 1
                    first
                }
                if (byteLen < 0 || p + byteLen > poolEnd) {
                    out.add("")
                } else {
                    out.add(String(bytes, p, byteLen, Charsets.UTF_8))
                }
            } else {
                if (p + 2 > poolEnd) {
                    out.add("")
                    continue
                }
                val first = readU16Le(bytes, p)
                val charLen = if ((first and 0x8000) != 0) {
                    if (p + 4 > poolEnd) {
                        out.add("")
                        continue
                    }
                    val second = readU16Le(bytes, p + 2)
                    p += 4
                    ((first and 0x7FFF) shl 16) or second
                } else {
                    p += 2
                    first
                }
                val byteLen = charLen * 2
                if (byteLen < 0 || p + byteLen > poolEnd) {
                    out.add("")
                } else {
                    out.add(String(bytes, p, byteLen, Charsets.UTF_16LE))
                }
            }
        }
        return out
    }

    private fun readU16Le(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun readI32Le(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    private fun readU32Le(bytes: ByteArray, offset: Int): Int = readI32Le(bytes, offset)

    fun detectContainerType(file: File): ContainerType {
        if (!file.isFile || !file.canRead()) return ContainerType.UNKNOWN
        val lowerName = file.name.lowercase(Locale.ROOT)
        return try {
            ZipFile(file).use { zip ->
                val entries = zip.entries().asSequence().map { it.name }.toList()
                val entrySet = entries.toSet()
                val hasManifestXml = entrySet.contains("AndroidManifest.xml")
                val hasModuleProp = entrySet.contains("module.prop")
                val apkEntries = entries.filter { !it.endsWith("/") && it.lowercase(Locale.ROOT).endsWith(".apk") }

                when {
                    hasModuleProp && hasManifestXml -> ContainerType.MIXED_MODULE_APK
                    hasModuleProp && apkEntries.isNotEmpty() -> ContainerType.MIXED_MODULE_APK
                    hasModuleProp -> ContainerType.MODULE_ZIP
                    hasManifestXml -> ContainerType.APK
                    entrySet.contains("manifest.json") && apkEntries.isNotEmpty() -> ContainerType.XAPK
                    entrySet.contains("info.json") && apkEntries.isNotEmpty() -> ContainerType.APKM
                    apkEntries.isNotEmpty() -> {
                        val hasBase = apkEntries.any {
                            val n = it.substringAfterLast('/').lowercase(Locale.ROOT)
                            n == "base.apk" || n == "base-master.apk"
                        }
                        when {
                            lowerName.endsWith(".apks") || hasBase -> ContainerType.APKS
                            apkEntries.size == 1 -> ContainerType.APKS
                            else -> ContainerType.MULTI_APK_ZIP
                        }
                    }
                    else -> ContainerType.UNKNOWN
                }
            }
        } catch (_: Exception) {
            if (lowerName.endsWith(".apk")) ContainerType.APK else ContainerType.UNKNOWN
        }
    }

    fun analyzeFiles(context: Context, files: List<File>): PackageAnalysis {
        val validFiles = files.filter { it.isFile && it.canRead() }
        require(validFiles.isNotEmpty()) { "No readable package files provided" }

        if (validFiles.size == 1) {
            return analyzeSingleFile(context, validFiles.first())
        }

        // Determine whether all valid files are loose APKs sharing a single package name
        val allApk = validFiles.all { it.name.lowercase(Locale.ROOT).endsWith(".apk") }
        if (allApk) {
            val pm = context.packageManager
            val parsed = validFiles.map { file ->
                val info = readArchivePackageInfo(pm, file)
                Triple(file, info, SplitClassifier.classify(file.name))
            }
            val grouped = parsed.groupBy { it.second?.packageName ?: "" }
            if (grouped.size == 1 && grouped.keys.first().isNotEmpty()) {
                // Single app with base + splits
                val baseTriple = parsed.firstOrNull { isBaseApkInfo(it.first.name, it.second) } ?: parsed.first()
                val baseFlags = inspectManifestSplitFlags(baseTriple.first)
                val metaSplitRequired = baseTriple.second?.applicationInfo?.metaData
                    ?.getBoolean("com.android.vending.splits.required", false) == true
                val splitEntries = parsed.filter { it !== baseTriple }.map { (f, _, cls) ->
                    SplitEntry(
                        entryName = f.name,
                        fileName = f.name,
                        sizeBytes = f.length(),
                        splitType = cls.type,
                        configValue = cls.configValue,
                        displayLabel = cls.displayLabel,
                        recommended = true,
                        selected = true,
                        sourceFile = f,
                        zipEntryName = null,
                    )
                }
                val optimizedSplits = SplitClassifier.applyOptimalSelection(context, splitEntries)
                return buildAnalysisFromBaseApk(
                    context = context,
                    containerType = ContainerType.APKS,
                    sourceFiles = validFiles,
                    baseApkFileForMetadata = baseTriple.first,
                    baseEntry = SplitEntry(
                        entryName = "base.apk",
                        fileName = baseTriple.first.name,
                        sizeBytes = baseTriple.first.length(),
                        splitType = SplitType.BASE,
                        configValue = null,
                        displayLabel = baseTriple.first.name,
                        recommended = true,
                        selected = true,
                        sourceFile = baseTriple.first,
                        zipEntryName = null,
                    ),
                    splits = optimizedSplits,
                    totalSizeBytes = validFiles.sumOf { it.length() },
                ).copy(isSplitRequired = baseFlags.isSplitRequired || metaSplitRequired)
            }
        }

        // Mixed containers or multi-app batch: analyze all valid files
        val analyses = validFiles.map { analyzeSingleFile(context, it) }
        val primary = analyses.first()
        return primary.copy(
            containerType = ContainerType.MULTI_APK_ZIP,
            sourceFiles = validFiles,
            extraPackages = analyses.drop(1),
        )
    }

    fun analyzeSingleFile(context: Context, file: File): PackageAnalysis {
        val type = detectContainerType(file)
        return when (type) {
            ContainerType.APK -> analyzePlainApk(context, file)
            ContainerType.MODULE_ZIP -> analyzeModuleZip(file, type)
            ContainerType.MIXED_MODULE_APK -> {
                val mod = readModuleProp(file)
                val base = runCatching { analyzePlainApk(context, file) }.getOrNull()
                if (base != null && base.packageName.isNotEmpty()) {
                    base.copy(containerType = ContainerType.MIXED_MODULE_APK, moduleInfo = mod)
                } else {
                    val nested = runCatching { analyzeZipContainer(context, file, ContainerType.APKS) }.getOrNull()
                    if (nested != null && nested.packageName.isNotEmpty()) {
                        nested.copy(containerType = ContainerType.MIXED_MODULE_APK, moduleInfo = mod)
                    } else {
                        analyzeModuleZip(file, ContainerType.MODULE_ZIP)
                    }
                }
            }
            ContainerType.APKS,
            ContainerType.XAPK,
            ContainerType.APKM,
            ContainerType.MULTI_APK_ZIP -> analyzeZipContainer(context, file, type)
            ContainerType.UNKNOWN -> throw IOException("Unsupported package format: ${file.name}")
        }
    }

    private fun analyzePlainApk(context: Context, file: File): PackageAnalysis {
        val pm = context.packageManager
        val flags = inspectManifestSplitFlags(file)
        val pkgInfo = readArchivePackageInfo(pm, file)
        val metaSplitRequired = pkgInfo?.applicationInfo?.metaData
            ?.getBoolean("com.android.vending.splits.required", false) == true
        val isSplitRequired = flags.isSplitRequired || metaSplitRequired
        val lowerName = file.name.lowercase(Locale.ROOT)
        val shouldScanSiblings = isSplitRequired || flags.splitName != null ||
            lowerName == "base.apk" || lowerName == "base-master.apk" ||
            lowerName.endsWith("_base.apk") || lowerName.endsWith("_base-master.apk")

        if (shouldScanSiblings && pkgInfo != null && !pkgInfo.packageName.isNullOrBlank()) {
            val targetPkg = pkgInfo.packageName
            val targetVer = getVersionCodeCompat(pkgInfo)
            val parent = file.parentFile
            val selfCanonical = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
            val candidates = parent?.listFiles()
                ?.filter { f ->
                    f.isFile && f.canRead() &&
                        f.name.lowercase(Locale.ROOT).endsWith(".apk") &&
                        runCatching { f.canonicalPath }.getOrElse { f.absolutePath } != selfCanonical
                }
                ?.take(MAX_SIBLING_SCAN_FILES)
                .orEmpty()

            var matchingSiblings = candidates.filter { sibling ->
                val sibInfo = readArchivePackageInfo(pm, sibling) ?: return@filter false
                sibInfo.packageName == targetPkg && getVersionCodeCompat(sibInfo) == targetVer
            }

            if (matchingSiblings.isEmpty()) {
                val provided = runCatching {
                    siblingApkProvider?.discoverReadableSiblings(context, file, targetPkg, targetVer)
                }.getOrNull().orEmpty()
                if (provided.isNotEmpty()) {
                    val seen = HashSet<String>()
                    seen.add(selfCanonical)
                    val verified = ArrayList<File>(provided.size)
                    for (sibling in provided) {
                        if (!sibling.isFile || !sibling.canRead()) continue
                        val canon = runCatching { sibling.canonicalPath }.getOrElse { sibling.absolutePath }
                        if (!seen.add(canon)) continue
                        val sibInfo = readArchivePackageInfo(pm, sibling)
                        if (sibInfo != null &&
                            sibInfo.packageName == targetPkg &&
                            getVersionCodeCompat(sibInfo) == targetVer
                        ) {
                            verified.add(sibling)
                        } else if (canon.contains("installerx_siblings")) {
                            runCatching { sibling.delete() }
                        }
                    }
                    matchingSiblings = verified
                }
            }

            if (matchingSiblings.isNotEmpty()) {
                val combined = listOf(file) + matchingSiblings
                val baseFile = combined.firstOrNull { f ->
                    inspectManifestSplitFlags(f).splitName == null
                } ?: combined.firstOrNull { f ->
                    val n = f.name.lowercase(Locale.ROOT)
                    n == "base.apk" || n == "base-master.apk" ||
                        n.endsWith("_base.apk") || n.endsWith("_base-master.apk")
                } ?: file
                val splitEntries = combined.filter { it !== baseFile }.map { f ->
                    val cls = SplitClassifier.classify(f.name)
                    SplitEntry(
                        entryName = f.name,
                        fileName = f.name,
                        sizeBytes = f.length(),
                        splitType = cls.type,
                        configValue = cls.configValue,
                        displayLabel = cls.displayLabel,
                        recommended = true,
                        selected = true,
                        sourceFile = f,
                        zipEntryName = null,
                    )
                }
                val optimizedSplits = SplitClassifier.applyOptimalSelection(context, splitEntries)
                val baseEntry = SplitEntry(
                    entryName = "base.apk",
                    fileName = baseFile.name,
                    sizeBytes = baseFile.length(),
                    splitType = SplitType.BASE,
                    configValue = null,
                    displayLabel = baseFile.name,
                    recommended = true,
                    selected = true,
                    sourceFile = baseFile,
                    zipEntryName = null,
                )
                return buildAnalysisFromBaseApk(
                    context = context,
                    containerType = ContainerType.APKS,
                    sourceFiles = combined,
                    baseApkFileForMetadata = baseFile,
                    baseEntry = baseEntry,
                    splits = optimizedSplits,
                    totalSizeBytes = combined.sumOf { it.length() },
                ).copy(
                    isSplitRequired = isSplitRequired,
                    autoDiscoveredSplitsCount = optimizedSplits.size,
                )
            }
        }

        if (flags.splitName != null) {
            val cls = SplitClassifier.classify(file.name)
            val splitEntry = SplitEntry(
                entryName = file.name,
                fileName = file.name,
                sizeBytes = file.length(),
                splitType = cls.type,
                configValue = cls.configValue,
                displayLabel = cls.displayLabel,
                recommended = true,
                selected = true,
                sourceFile = file,
                zipEntryName = null,
            )
            return buildAnalysisFromBaseApk(
                context = context,
                containerType = ContainerType.APK,
                sourceFiles = listOf(file),
                baseApkFileForMetadata = file,
                baseEntry = null,
                splits = listOf(splitEntry),
                totalSizeBytes = file.length(),
            ).copy(
                isSplitRequired = isSplitRequired,
                isSplitOnlyApk = true,
            )
        }

        val baseEntry = SplitEntry(
            entryName = "base.apk",
            fileName = file.name,
            sizeBytes = file.length(),
            splitType = SplitType.BASE,
            configValue = null,
            displayLabel = file.name,
            recommended = true,
            selected = true,
            sourceFile = file,
            zipEntryName = null,
        )
        return buildAnalysisFromBaseApk(
            context = context,
            containerType = ContainerType.APK,
            sourceFiles = listOf(file),
            baseApkFileForMetadata = file,
            baseEntry = baseEntry,
            splits = emptyList(),
            totalSizeBytes = file.length(),
        ).copy(isSplitRequired = isSplitRequired)
    }

    private fun analyzeModuleZip(file: File, type: ContainerType): PackageAnalysis {
        val mod = readModuleProp(file)
            ?: throw IOException("Invalid module ZIP (missing module.prop): ${file.name}")
        return PackageAnalysis(
            containerType = type,
            sourceFiles = listOf(file),
            packageName = mod.id,
            appLabel = mod.name.ifBlank { mod.id.ifBlank { file.nameWithoutExtension } },
            icon = null,
            versionName = mod.version,
            versionCode = mod.versionCode.toLongOrNull() ?: 0L,
            minSdk = 0,
            targetSdk = 0,
            sizeBytes = file.length(),
            signatureSha256 = null,
            permissions = emptyList(),
            baseEntry = null,
            splits = emptyList(),
            installed = null,
            versionStatus = VersionStatus.NEW_INSTALL,
            signatureStatus = SignatureStatus.NEW_INSTALL,
            isTestOnly = false,
            moduleInfo = mod,
        )
    }

    private fun analyzeZipContainer(context: Context, archiveFile: File, type: ContainerType): PackageAnalysis {
        ZipFile(archiveFile).use { zip ->
            val apkEntries = zip.entries().asSequence()
                .filter { !it.isDirectory && it.name.lowercase(Locale.ROOT).endsWith(".apk") }
                .toList()
            if (apkEntries.isEmpty()) {
                throw IOException("No APK entries found in ${archiveFile.name}")
            }

            val tempDir = File(context.cacheDir, "installerx_probe").apply { mkdirs() }
            cleanupOldTempFiles(tempDir)

            if (type == ContainerType.MULTI_APK_ZIP && apkEntries.size > 1) {
                val pm = context.packageManager
                val extracted = mutableListOf<Triple<ZipEntry, File, PackageInfo?>>()
                try {
                    for (entry in apkEntries) {
                        val tmp = File(tempDir, "multi_${System.nanoTime()}.apk")
                        extractEntryToFile(zip, entry, tmp)
                        val info = readArchivePackageInfo(pm, tmp)
                        extracted.add(Triple(entry, tmp, info))
                    }
                    val grouped = LinkedHashMap<String, MutableList<Triple<ZipEntry, File, PackageInfo?>>>()
                    var unknownIdx = 0
                    for (item in extracted) {
                        val key = item.third?.packageName?.takeIf { it.isNotBlank() }
                            ?: "__unknown_${unknownIdx++}"
                        grouped.getOrPut(key) { mutableListOf() }.add(item)
                    }
                    if (grouped.size > 1) {
                        val analyses = mutableListOf<PackageAnalysis>()
                        for ((_, groupItems) in grouped) {
                            val baseItem = groupItems.firstOrNull { (entry, _, info) ->
                                isBaseApkInfo(entry.name.substringAfterLast('/'), info)
                            } ?: groupItems.first()
                            val baseZipEntry = baseItem.first
                            val baseTmp = baseItem.second
                            val baseShortName = sanitizeEntryBaseName(baseZipEntry.name)
                            val baseEntry = SplitEntry(
                                entryName = "base.apk",
                                fileName = baseShortName,
                                sizeBytes = baseZipEntry.size.takeIf { it > 0 } ?: baseTmp.length(),
                                splitType = SplitType.BASE,
                                configValue = null,
                                displayLabel = baseShortName,
                                recommended = true,
                                selected = true,
                                sourceFile = archiveFile,
                                zipEntryName = baseZipEntry.name,
                            )
                            val usedNames = hashSetOf("base.apk")
                            val rawSplits = groupItems.filter { it !== baseItem }.map { (entry, tmp, _) ->
                                val safeName = uniqueSanitizedEntryName(entry.name, usedNames)
                                val cls = SplitClassifier.classify(safeName)
                                SplitEntry(
                                    entryName = safeName,
                                    fileName = safeName,
                                    sizeBytes = entry.size.takeIf { it > 0 } ?: tmp.length(),
                                    splitType = cls.type,
                                    configValue = cls.configValue,
                                    displayLabel = cls.displayLabel,
                                    recommended = true,
                                    selected = true,
                                    sourceFile = archiveFile,
                                    zipEntryName = entry.name,
                                )
                            }
                            val optimizedSplits = SplitClassifier.applyOptimalSelection(context, rawSplits)
                            val groupBytes = groupItems.sumOf { (e, f, _) -> e.size.takeIf { it > 0 } ?: f.length() }
                            runCatching {
                                buildAnalysisFromBaseApk(
                                    context = context,
                                    containerType = ContainerType.MULTI_APK_ZIP,
                                    sourceFiles = listOf(archiveFile),
                                    baseApkFileForMetadata = baseTmp,
                                    baseEntry = baseEntry,
                                    splits = optimizedSplits,
                                    totalSizeBytes = groupBytes,
                                )
                            }.getOrNull()?.let { analyses.add(it) }
                        }
                        if (analyses.isNotEmpty()) {
                            val primary = analyses.first()
                            return primary.copy(
                                containerType = ContainerType.MULTI_APK_ZIP,
                                sourceFiles = listOf(archiveFile),
                                sizeBytes = archiveFile.length(),
                                extraPackages = analyses.drop(1),
                            )
                        }
                    }
                } finally {
                    extracted.forEach { (_, tmp, _) -> tmp.delete() }
                }
            }

            // Pick base entry: prefer base.apk / base-master.apk / XAPK manifest base / largest non-config apk
            val xapkBaseHint = if (type == ContainerType.XAPK) readXapkBaseHint(zip) else null
            val baseZipEntry = apkEntries.firstOrNull { entry ->
                val shortName = entry.name.substringAfterLast('/').lowercase(Locale.ROOT)
                shortName == "base.apk" || shortName == "base-master.apk" ||
                    (xapkBaseHint != null && entry.name.equals(xapkBaseHint, ignoreCase = true))
            } ?: apkEntries.firstOrNull { entry ->
                val shortName = entry.name.substringAfterLast('/').lowercase(Locale.ROOT)
                !shortName.startsWith("split_config.") && !shortName.startsWith("config.")
            } ?: apkEntries.first()

            // Stage ONLY the base APK into temp dir to read PackageInfo & signature quickly
            val tempBase = File(tempDir, "base_${System.nanoTime()}.apk")
            try {
                extractEntryToFile(zip, baseZipEntry, tempBase)

                val baseShortName = sanitizeEntryBaseName(baseZipEntry.name)
                val baseEntry = SplitEntry(
                    entryName = "base.apk",
                    fileName = baseShortName,
                    sizeBytes = baseZipEntry.size.takeIf { it > 0 } ?: tempBase.length(),
                    splitType = SplitType.BASE,
                    configValue = null,
                    displayLabel = baseShortName,
                    recommended = true,
                    selected = true,
                    sourceFile = archiveFile,
                    zipEntryName = baseZipEntry.name,
                )

                val usedNames = hashSetOf("base.apk")
                val rawSplits = apkEntries.filter { it.name != baseZipEntry.name }.map { entry ->
                    val safeName = uniqueSanitizedEntryName(entry.name, usedNames)
                    val cls = SplitClassifier.classify(safeName)
                    SplitEntry(
                        entryName = safeName,
                        fileName = safeName,
                        sizeBytes = entry.size.coerceAtLeast(0L),
                        splitType = cls.type,
                        configValue = cls.configValue,
                        displayLabel = cls.displayLabel,
                        recommended = true,
                        selected = true,
                        sourceFile = archiveFile,
                        zipEntryName = entry.name,
                    )
                }
                val optimizedSplits = SplitClassifier.applyOptimalSelection(context, rawSplits)

                return buildAnalysisFromBaseApk(
                    context = context,
                    containerType = type,
                    sourceFiles = listOf(archiveFile),
                    baseApkFileForMetadata = tempBase,
                    baseEntry = baseEntry,
                    splits = optimizedSplits,
                    totalSizeBytes = archiveFile.length(),
                )
            } finally {
                tempBase.delete()
            }
        }
    }

    private fun sanitizeEntryBaseName(rawEntryName: String): String {
        val leaf = rawEntryName.replace('\\', '/').substringAfterLast('/')
        val cleaned = leaf.replace("..", "_").replace('/', '_').trim()
        return if (cleaned.isBlank() || cleaned == ".") "split.apk" else cleaned
    }

    private fun uniqueSanitizedEntryName(rawEntryName: String, usedNames: MutableSet<String>): String {
        val cleaned = sanitizeEntryBaseName(rawEntryName)
        if (usedNames.add(cleaned.lowercase(Locale.ROOT))) {
            return cleaned
        }
        val dot = cleaned.lastIndexOf('.')
        val stem = if (dot > 0) cleaned.substring(0, dot) else cleaned
        val ext = if (dot > 0) cleaned.substring(dot) else ""
        var idx = 2
        while (true) {
            val candidate = "${stem}_${idx}${ext}"
            if (usedNames.add(candidate.lowercase(Locale.ROOT))) {
                return candidate
            }
            idx++
        }
    }

    private fun buildAnalysisFromBaseApk(
        context: Context,
        containerType: ContainerType,
        sourceFiles: List<File>,
        baseApkFileForMetadata: File,
        baseEntry: SplitEntry?,
        splits: List<SplitEntry>,
        totalSizeBytes: Long,
    ): PackageAnalysis {
        val pm = context.packageManager
        val pkgInfo = readArchivePackageInfo(pm, baseApkFileForMetadata)
            ?: throw IOException("Failed to parse APK metadata: ${baseEntry?.fileName ?: baseApkFileForMetadata.name}")
        val appInfo = pkgInfo.applicationInfo?.apply {
            sourceDir = baseApkFileForMetadata.absolutePath
            publicSourceDir = baseApkFileForMetadata.absolutePath
        }
        val pkgName = pkgInfo.packageName ?: throw IOException("APK missing packageName")
        val label = appInfo?.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() } ?: pkgName
        val icon: Drawable? = runCatching { appInfo?.loadIcon(pm) }.getOrNull()
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pkgInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            pkgInfo.versionCode.toLong()
        }
        val minSdk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            appInfo?.minSdkVersion ?: 0
        } else {
            0
        }
        val targetSdk = appInfo?.targetSdkVersion ?: 0
        val isTestOnly = appInfo != null && (appInfo.flags and ApplicationInfo.FLAG_TEST_ONLY) != 0
        val permissions = pkgInfo.requestedPermissions?.toList() ?: emptyList()

        val apkSig = SignatureComparator.getApkSignatureSha256(context, baseApkFileForMetadata)
        val installed = readInstalledSnapshot(context, pkgName)

        val versionStatus = when {
            installed == null -> VersionStatus.NEW_INSTALL
            versionCode > installed.versionCode -> VersionStatus.UPGRADE
            versionCode < installed.versionCode -> VersionStatus.DOWNGRADE
            else -> VersionStatus.SAME
        }
        val sigStatus = SignatureComparator.compare(installed?.signatureSha256, apkSig, installed != null)

        return PackageAnalysis(
            containerType = containerType,
            sourceFiles = sourceFiles,
            packageName = pkgName,
            appLabel = label,
            icon = icon,
            versionName = pkgInfo.versionName,
            versionCode = versionCode,
            minSdk = minSdk,
            targetSdk = targetSdk,
            sizeBytes = totalSizeBytes,
            signatureSha256 = apkSig,
            permissions = permissions,
            baseEntry = baseEntry,
            splits = splits,
            installed = installed,
            versionStatus = versionStatus,
            signatureStatus = sigStatus,
            isTestOnly = isTestOnly,
        )
    }

    private fun readInstalledSnapshot(context: Context, packageName: String): InstalledAppSnapshot? {
        val pm = context.packageManager
        val info = try {
            pm.getPackageInfo(packageName, 0)
        } catch (_: Exception) {
            return null
        }
        val appInfo = info.applicationInfo
        val verCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
        val minSdk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            appInfo?.minSdkVersion ?: 0
        } else {
            0
        }
        val isSystem = appInfo != null && (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
        return InstalledAppSnapshot(
            packageName = packageName,
            versionName = info.versionName,
            versionCode = verCode,
            minSdk = minSdk,
            targetSdk = appInfo?.targetSdkVersion ?: 0,
            signatureSha256 = SignatureComparator.getInstalledSignatureSha256(context, packageName),
            isSystemApp = isSystem,
        )
    }

    private fun getVersionCodeCompat(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }

    private fun readArchivePackageInfo(pm: PackageManager, apkFile: File): PackageInfo? {
        val flags = PackageManager.GET_PERMISSIONS or PackageManager.GET_META_DATA
        return try {
            pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
        } catch (_: Exception) {
            null
        }
    }

    private fun isBaseApkInfo(fileName: String, info: PackageInfo?): Boolean {
        val lower = fileName.lowercase(Locale.ROOT)
        if (lower == "base.apk" || lower == "base-master.apk") return true
        return info?.splitNames == null || info.splitNames.isEmpty()
    }

    private fun readModuleProp(file: File): ModuleInfo? {
        return try {
            ZipFile(file).use { zip ->
                val entry = zip.getEntry("module.prop") ?: return null
                val props = Properties()
                zip.getInputStream(entry).use { props.load(it.reader(Charsets.UTF_8)) }
                ModuleInfo(
                    id = props.getProperty("id", "").trim(),
                    name = props.getProperty("name", "").trim(),
                    version = props.getProperty("version", "").trim(),
                    versionCode = props.getProperty("versionCode", "").trim(),
                    author = props.getProperty("author", "").trim(),
                    description = props.getProperty("description", "").trim(),
                    sourceFile = file,
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun readXapkBaseHint(zip: ZipFile): String? {
        return try {
            val entry = zip.getEntry("manifest.json") ?: return null
            val text = zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(text)
            val splitApks = json.optJSONArray("split_apks") ?: return null
            for (i in 0 until splitApks.length()) {
                val obj = splitApks.optJSONObject(i) ?: continue
                if (obj.optString("id") == "base") {
                    return obj.optString("file").takeIf { it.isNotBlank() }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun extractEntryToFile(zip: ZipFile, entry: ZipEntry, target: File) {
        zip.getInputStream(entry).use { input ->
            FileOutputStream(target).use { output ->
                val buf = ByteArray(32768)
                var n: Int
                while (input.read(buf).also { n = it } != -1) {
                    output.write(buf, 0, n)
                }
            }
        }
    }

    private fun cleanupOldTempFiles(dir: File) {
        val cutoff = System.currentTimeMillis() - 30 * 60 * 1000L
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.lastModified() < cutoff) {
                f.delete()
            }
        }
    }
}
