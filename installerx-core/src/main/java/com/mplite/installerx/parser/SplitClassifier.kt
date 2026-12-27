// SPDX-License-Identifier: GPL-3.0-only
// Ported and adapted from InstallerX-Revived (https://github.com/wxxsfxyzm/InstallerX-Revived)
package com.mplite.installerx.parser

import android.content.Context
import android.os.Build
import android.os.LocaleList
import com.mplite.installerx.model.SplitEntry
import com.mplite.installerx.model.SplitType
import java.util.Locale

/**
 * Classifies split APK names into ABI / Density / Language / Feature splits and selects
 * the optimal set for the current device (matching InstallerX-Revived's split selection logic).
 */
object SplitClassifier {
    private const val BASE_PREFIX = "base-"
    private const val SPLIT_PREFIX = "split-"
    private const val SPLIT_CONFIG_PREFIX = "split_config."
    private const val CONFIG_PREFIX = "config."
    private const val CONFIG_INFIX = ".config."

    private val KNOWN_ABIS = mapOf(
        "arm64_v8a" to "arm64-v8a",
        "arm64-v8a" to "arm64-v8a",
        "armeabi_v7a" to "armeabi-v7a",
        "armeabi-v7a" to "armeabi-v7a",
        "armeabi" to "armeabi",
        "x86_64" to "x86_64",
        "x86-64" to "x86_64",
        "x86" to "x86",
        "mips64" to "mips64",
        "mips" to "mips",
    )

    private val DENSITY_BUCKETS = mapOf(
        "ldpi" to 120,
        "mdpi" to 160,
        "tvdpi" to 213,
        "hdpi" to 240,
        "xhdpi" to 320,
        "xxhdpi" to 480,
        "xxxhdpi" to 640,
    )

    data class SplitClassification(
        val type: SplitType,
        val configValue: String?,
        val displayLabel: String,
    )

    fun classify(fileName: String): SplitClassification {
        val cleanName = fileName.substringAfterLast('/')
        val lower = cleanName.lowercase(Locale.ROOT)
        if (lower == "base.apk" || lower == "base-master.apk") {
            return SplitClassification(SplitType.BASE, null, cleanName)
        }
        val rawName = cleanName.removeSuffix(".apk").removeSuffix(".APK")
        val (qualifier, isLikelyFeature) = when {
            rawName.startsWith(SPLIT_CONFIG_PREFIX) -> rawName.removePrefix(SPLIT_CONFIG_PREFIX) to false
            rawName.startsWith(CONFIG_PREFIX) -> rawName.removePrefix(CONFIG_PREFIX) to false
            else -> rawName.removePrefix(BASE_PREFIX).removePrefix(SPLIT_PREFIX) to true
        }
        val hasEmbeddedConfig = qualifier.contains(CONFIG_INFIX)
        val potentialConfig = if (hasEmbeddedConfig) {
            qualifier.substringAfterLast(CONFIG_INFIX)
        } else {
            qualifier
        }
        val configLower = potentialConfig.lowercase(Locale.ROOT)

        // 1. Architecture
        val canonicalAbi = KNOWN_ABIS[configLower]
        if (canonicalAbi != null) {
            val type = if (isLikelyFeature && hasEmbeddedConfig) SplitType.FEATURE else SplitType.ARCHITECTURE
            return SplitClassification(type, canonicalAbi, "ABI: $canonicalAbi")
        }

        // 2. Density
        if (DENSITY_BUCKETS.containsKey(configLower) ||
            (configLower.endsWith("dpi") && configLower.removeSuffix("dpi").all { it.isDigit() })
        ) {
            val type = if (isLikelyFeature && hasEmbeddedConfig) SplitType.FEATURE else SplitType.DENSITY
            return SplitClassification(type, configLower, "DPI: $configLower")
        }

        // 3. Language
        val langName = resolveLanguageDisplayName(potentialConfig)
        if (langName != null) {
            val type = if (isLikelyFeature && hasEmbeddedConfig) SplitType.FEATURE else SplitType.LANGUAGE
            return SplitClassification(
                type,
                normalizeLanguageTag(potentialConfig).lowercase(Locale.ROOT),
                "$langName ($potentialConfig)",
            )
        }

        return SplitClassification(SplitType.FEATURE, null, cleanName)
    }

    /**
     * Marks `recommended` and initial `selected` flags on a list of split entries for the device.
     */
    fun applyOptimalSelection(
        context: Context,
        splits: List<SplitEntry>,
    ): List<SplitEntry> {
        val supportedAbis = Build.SUPPORTED_ABIS.toList()
        val deviceDpi = context.resources.displayMetrics.densityDpi
        val deviceLanguages = resolveDeviceLanguages(context)
        return applyOptimalSelectionForDevice(splits, supportedAbis, deviceDpi, deviceLanguages)
    }

    /**
     * Pure JVM-testable split selection algorithm.
     */
    fun applyOptimalSelectionForDevice(
        splits: List<SplitEntry>,
        supportedAbis: List<String>,
        deviceDpi: Int,
        deviceLanguages: Set<String>,
    ): List<SplitEntry> {
        if (splits.isEmpty()) return splits

        // Best ABI: lowest index in supportedAbis
        val abiSplits = splits.filter { it.splitType == SplitType.ARCHITECTURE && it.configValue != null }
        val bestAbi = abiSplits
            .mapNotNull { entry ->
                val idx = supportedAbis.indexOf(entry.configValue)
                if (idx >= 0) entry to idx else null
            }
            .minByOrNull { it.second }
            ?.first

        // Best DPI: closest density >= deviceDpi, or highest available
        val dpiSplits = splits.filter { it.splitType == SplitType.DENSITY && it.configValue != null }
        val bestDpi = dpiSplits
            .mapNotNull { entry ->
                val dpi = parseDpiValue(entry.configValue!!) ?: return@mapNotNull null
                entry to dpi
            }
            .let { pairs ->
                pairs.filter { it.second >= deviceDpi }.minByOrNull { it.second }
                    ?: pairs.maxByOrNull { it.second }
            }
            ?.first

        // Matching languages (always include device languages + English fallback if present)
        val langSplits = splits.filter { it.splitType == SplitType.LANGUAGE && it.configValue != null }
        val matchedLangs = langSplits.filter { entry ->
            val tag = normalizeLanguageTag(entry.configValue!!).lowercase(Locale.ROOT)
            val primary = tag.substringBefore('-')
            deviceLanguages.contains(tag) || deviceLanguages.contains(primary)
        }.toSet()

        // Precompute fallback per-feature selections for embedded ABI / DPI / language splits
        val featureEntries = splits.filter { it.splitType == SplitType.FEATURE && it.configValue != null }
        val bestFeatureAbiByPrefix = featureEntries
            .filter { KNOWN_ABIS.containsKey(it.configValue!!.lowercase(Locale.ROOT)) }
            .groupBy { it.fileName.substringBefore(CONFIG_INFIX) }
            .mapValues { (_, group) ->
                group.mapNotNull { entry ->
                    val canonical = KNOWN_ABIS[entry.configValue!!.lowercase(Locale.ROOT)] ?: return@mapNotNull null
                    val idx = supportedAbis.indexOf(canonical)
                    if (idx >= 0) entry to idx else null
                }.minByOrNull { it.second }?.first
            }

        val bestFeatureDpiByPrefix = featureEntries
            .filter { parseDpiValue(it.configValue!!) != null }
            .groupBy { it.fileName.substringBefore(CONFIG_INFIX) }
            .mapValues { (_, group) ->
                group.mapNotNull { entry ->
                    val dpi = parseDpiValue(entry.configValue!!) ?: return@mapNotNull null
                    entry to dpi
                }.let { pairs ->
                    pairs.filter { it.second >= deviceDpi }.minByOrNull { it.second }
                        ?: pairs.maxByOrNull { it.second }
                }?.first
            }

        val matchedFeatureLangsByPrefix = featureEntries
            .filter {
                val lower = it.configValue!!.lowercase(Locale.ROOT)
                !KNOWN_ABIS.containsKey(lower) && parseDpiValue(it.configValue!!) == null
            }
            .groupBy { it.fileName.substringBefore(CONFIG_INFIX) }
            .mapValues { (_, group) ->
                group.filter { entry ->
                    val tag = normalizeLanguageTag(entry.configValue!!).lowercase(Locale.ROOT)
                    val primary = tag.substringBefore('-')
                    deviceLanguages.contains(tag) || deviceLanguages.contains(primary)
                }.toSet()
            }

        return splits.map { entry ->
            val rec = when (entry.splitType) {
                SplitType.BASE -> true
                SplitType.ARCHITECTURE -> entry == bestAbi
                SplitType.DENSITY -> entry == bestDpi
                SplitType.LANGUAGE -> {
                    if (matchedLangs.isNotEmpty()) {
                        entry in matchedLangs
                    } else {
                        normalizeLanguageTag(entry.configValue.orEmpty()).lowercase(Locale.ROOT).startsWith("en")
                    }
                }
                SplitType.FEATURE -> {
                    // Feature config splits that embed an ABI/DPI/language should match device
                    val embedded = entry.configValue
                    when {
                        embedded == null -> true
                        KNOWN_ABIS.containsKey(embedded.lowercase(Locale.ROOT)) -> {
                            val canonical = KNOWN_ABIS[embedded.lowercase(Locale.ROOT)]!!
                            if (bestAbi != null) {
                                canonical == bestAbi.configValue
                            } else {
                                val prefix = entry.fileName.substringBefore(CONFIG_INFIX)
                                val bestForPrefix = bestFeatureAbiByPrefix[prefix]
                                bestForPrefix != null && entry == bestForPrefix && supportedAbis.contains(canonical)
                            }
                        }
                        parseDpiValue(embedded) != null -> {
                            if (bestDpi != null) {
                                embedded.equals(bestDpi.configValue, ignoreCase = true)
                            } else {
                                val prefix = entry.fileName.substringBefore(CONFIG_INFIX)
                                entry == bestFeatureDpiByPrefix[prefix]
                            }
                        }
                        else -> {
                            val prefix = entry.fileName.substringBefore(CONFIG_INFIX)
                            val matched = matchedFeatureLangsByPrefix[prefix].orEmpty()
                            if (matched.isNotEmpty()) {
                                entry in matched
                            } else {
                                normalizeLanguageTag(embedded).lowercase(Locale.ROOT).startsWith("en")
                            }
                        }
                    }
                }
            }
            entry.copy(recommended = rec, selected = rec)
        }
    }

    private fun parseDpiValue(config: String): Int? {
        val lower = config.lowercase(Locale.ROOT)
        DENSITY_BUCKETS[lower]?.let { return it }
        if (lower.endsWith("dpi")) {
            return lower.removeSuffix("dpi").toIntOrNull()
        }
        return null
    }

    private fun resolveDeviceLanguages(context: Context): Set<String> {
        val result = LinkedHashSet<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val locales: LocaleList = context.resources.configuration.locales
            for (i in 0 until locales.size()) {
                val loc = locales.get(i)
                val lang = loc.language.lowercase(Locale.ROOT)
                if (lang.isNotEmpty()) {
                    result.add(lang)
                    if (loc.country.isNotEmpty()) {
                        result.add("$lang-${loc.country.lowercase(Locale.ROOT)}")
                    }
                }
            }
        } else {
            val loc = Locale.getDefault()
            val lang = loc.language.lowercase(Locale.ROOT)
            if (lang.isNotEmpty()) result.add(lang)
        }
        return result
    }

    private fun normalizeLanguageTag(code: String): String {
        return code.replace(Regex("(?i)[_-]r([a-z]{2})$"), "-$1").replace('_', '-')
    }

    private fun resolveLanguageDisplayName(code: String): String? {
        if (code.length < 2 || code.length > 12 || code.contains('.')) return null
        if (!code[0].isLetter() || !code[1].isLetter()) return null
        val normalized = normalizeLanguageTag(code)
        return try {
            val locale = Locale.forLanguageTag(normalized)
            if (locale.language.isNotEmpty() &&
                !locale.displayLanguage.equals(normalized, ignoreCase = true) &&
                !locale.displayLanguage.equals(code, ignoreCase = true)
            ) {
                locale.getDisplayName(Locale.getDefault())
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }
}
