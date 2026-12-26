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

        // Multiple loose APK files (e.g. split APKs selected in file manager or multi-APK batch)
        val apkFiles = validFiles.filter { it.name.lowercase(Locale.ROOT).endsWith(".apk") }
        if (apkFiles.isEmpty()) {
            return analyzeSingleFile(context, validFiles.first())
        }

        // Group by packageName to distinguish split set of 1 app vs multi-app batch
        val pm = context.packageManager
        val parsed = apkFiles.map { file ->
            val info = readArchivePackageInfo(pm, file)
            Triple(file, info, SplitClassifier.classify(file.name))
        }
        val grouped = parsed.groupBy { it.second?.packageName ?: "" }
        if (grouped.size == 1 && grouped.keys.first().isNotEmpty()) {
            // Single app with base + splits
            val baseTriple = parsed.firstOrNull { isBaseApkInfo(it.first.name, it.second) } ?: parsed.first()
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
                sourceFiles = apkFiles,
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
                totalSizeBytes = apkFiles.sumOf { it.length() },
            )
        }

        // Multi-APK batch
        val analyses = apkFiles.map { analyzeSingleFile(context, it) }
        val primary = analyses.first()
        return primary.copy(
            containerType = ContainerType.MULTI_APK_ZIP,
            sourceFiles = apkFiles,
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
                    analyzeModuleZip(file, ContainerType.MODULE_ZIP)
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
        )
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
        baseEntry: SplitEntry,
        splits: List<SplitEntry>,
        totalSizeBytes: Long,
    ): PackageAnalysis {
        val pm = context.packageManager
        val pkgInfo = readArchivePackageInfo(pm, baseApkFileForMetadata)
            ?: throw IOException("Failed to parse APK metadata: ${baseEntry.fileName}")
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

    private fun readArchivePackageInfo(pm: PackageManager, apkFile: File): PackageInfo? {
        val flags = PackageManager.GET_PERMISSIONS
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
