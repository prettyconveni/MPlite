// SPDX-License-Identifier: GPL-3.0-only
// Ported and adapted from InstallerX-Revived (https://github.com/wxxsfxyzm/InstallerX-Revived)
package com.mplite.installerx.model

import android.content.pm.PackageManagerHidden
import android.graphics.drawable.Drawable
import java.io.File

enum class AuthorizerMode {
    AUTO,
    ROOT,
    SHIZUKU,
    SYSTEM,
}

enum class ContainerType {
    APK,
    APKS,
    XAPK,
    APKM,
    MULTI_APK_ZIP,
    MODULE_ZIP,
    MIXED_MODULE_APK,
    UNKNOWN,
}

enum class SplitType {
    BASE,
    ARCHITECTURE,
    DENSITY,
    LANGUAGE,
    FEATURE,
}

enum class SignatureStatus {
    NEW_INSTALL,
    MATCH,
    MISMATCH,
    UNKNOWN,
}

enum class VersionStatus {
    NEW_INSTALL,
    UPGRADE,
    SAME,
    DOWNGRADE,
}

enum class InstallPhase {
    ANALYZING,
    PREPARING,
    WRITING,
    INSTALLING,
    DONE,
    FAILED,
}

enum class RootMode {
    AUTO,
    MAGISK,
    KERNELSU,
    APATCH,
}

data class SplitEntry(
    val entryName: String,
    val fileName: String,
    val sizeBytes: Long,
    val splitType: SplitType,
    val configValue: String?,
    val displayLabel: String,
    val recommended: Boolean,
    var selected: Boolean,
    val sourceFile: File,
    val zipEntryName: String? = null,
)

data class ModuleInfo(
    val id: String,
    val name: String,
    val version: String,
    val versionCode: String,
    val author: String,
    val description: String,
    val sourceFile: File,
)

data class InstalledAppSnapshot(
    val packageName: String,
    val versionName: String?,
    val versionCode: Long,
    val minSdk: Int,
    val targetSdk: Int,
    val signatureSha256: String?,
    val isSystemApp: Boolean,
)

data class PackageAnalysis(
    val containerType: ContainerType,
    val sourceFiles: List<File>,
    val packageName: String,
    val appLabel: String,
    val icon: Drawable?,
    val versionName: String?,
    val versionCode: Long,
    val minSdk: Int,
    val targetSdk: Int,
    val sizeBytes: Long,
    val signatureSha256: String?,
    val permissions: List<String>,
    val baseEntry: SplitEntry?,
    val splits: List<SplitEntry>,
    val installed: InstalledAppSnapshot?,
    val versionStatus: VersionStatus,
    val signatureStatus: SignatureStatus,
    val isTestOnly: Boolean,
    val moduleInfo: ModuleInfo? = null,
    val extraPackages: List<PackageAnalysis> = emptyList(),
    val isSplitRequired: Boolean = false,
    val isSplitOnlyApk: Boolean = false,
    val autoDiscoveredSplitsCount: Int = 0,
) {
    val allEntries: List<SplitEntry>
        get() = buildList {
            if (baseEntry != null) add(baseEntry)
            addAll(splits)
        }

    val selectedEntries: List<SplitEntry>
        get() = buildList {
            if (baseEntry != null) add(baseEntry)
            addAll(splits.filter { it.selected })
        }

    val selectedSizeBytes: Long
        get() = selectedEntries.sumOf { it.sizeBytes.coerceAtLeast(0L) }
}

data class InstallOptions(
    val authorizerMode: AuthorizerMode = AuthorizerMode.AUTO,
    val allowDowngrade: Boolean = false,
    val allowTestOnly: Boolean = false,
    val bypassLowTargetSdk: Boolean = false,
    val grantAllRequestedPermissions: Boolean = false,
    val dontKillApp: Boolean = false,
    val requestUpdateOwnership: Boolean = false,
    val installerPackageName: String? = null,
    val autoDeleteSource: Boolean = false,
    val uninstallFirst: Boolean = false,
    val keepDataOnUninstall: Boolean = false,
    val rootMode: RootMode = RootMode.AUTO,
) {
    fun buildInstallFlags(): Int {
        var flags = PackageManagerHidden.INSTALL_REPLACE_EXISTING
        if (allowDowngrade) {
            flags = flags or PackageManagerHidden.INSTALL_REQUEST_DOWNGRADE or PackageManagerHidden.INSTALL_ALLOW_DOWNGRADE
        }
        if (allowTestOnly) {
            flags = flags or PackageManagerHidden.INSTALL_ALLOW_TEST
        }
        if (bypassLowTargetSdk) {
            flags = flags or PackageManagerHidden.INSTALL_BYPASS_LOW_TARGET_SDK_BLOCK
        }
        if (grantAllRequestedPermissions) {
            flags = flags or PackageManagerHidden.INSTALL_GRANT_ALL_REQUESTED_PERMISSIONS
        }
        if (dontKillApp) {
            flags = flags or PackageManagerHidden.INSTALL_DONT_KILL_APP
        }
        return flags
    }
}

data class InstallProgress(
    val phase: InstallPhase,
    val bytesWritten: Long = 0L,
    val totalBytes: Long = 0L,
    val fraction: Float = 0f,
    val currentPackageName: String? = null,
    val currentEntryName: String? = null,
    val packageIndex: Int = 0,
    val packageCount: Int = 1,
)

class InstallerXException(
    val legacyStatus: Int,
    val errorCode: String,
    override val message: String,
    override val cause: Throwable? = null,
) : Exception(message, cause) {
    companion object {
        fun classifyLegacyStatus(legacyStatus: Int): String = when (legacyStatus) {
            PackageManagerHidden.INSTALL_FAILED_ALREADY_EXISTS -> "INSTALL_FAILED_ALREADY_EXISTS"
            PackageManagerHidden.INSTALL_FAILED_INVALID_APK -> "INSTALL_FAILED_INVALID_APK"
            PackageManagerHidden.INSTALL_FAILED_INVALID_URI -> "INSTALL_FAILED_INVALID_URI"
            PackageManagerHidden.INSTALL_FAILED_INSUFFICIENT_STORAGE -> "INSTALL_FAILED_INSUFFICIENT_STORAGE"
            PackageManagerHidden.INSTALL_FAILED_DUPLICATE_PACKAGE -> "INSTALL_FAILED_DUPLICATE_PACKAGE"
            PackageManagerHidden.INSTALL_FAILED_UPDATE_INCOMPATIBLE -> "INSTALL_FAILED_UPDATE_INCOMPATIBLE"
            PackageManagerHidden.INSTALL_FAILED_SHARED_USER_INCOMPATIBLE -> "INSTALL_FAILED_SHARED_USER_INCOMPATIBLE"
            PackageManagerHidden.INSTALL_FAILED_MISSING_SHARED_LIBRARY -> "INSTALL_FAILED_MISSING_SHARED_LIBRARY"
            PackageManagerHidden.INSTALL_FAILED_DEXOPT -> "INSTALL_FAILED_DEXOPT"
            PackageManagerHidden.INSTALL_FAILED_OLDER_SDK -> "INSTALL_FAILED_OLDER_SDK"
            PackageManagerHidden.INSTALL_FAILED_CONFLICTING_PROVIDER -> "INSTALL_FAILED_CONFLICTING_PROVIDER"
            PackageManagerHidden.INSTALL_FAILED_NEWER_SDK -> "INSTALL_FAILED_NEWER_SDK"
            PackageManagerHidden.INSTALL_FAILED_TEST_ONLY -> "INSTALL_FAILED_TEST_ONLY"
            PackageManagerHidden.INSTALL_FAILED_CPU_ABI_INCOMPATIBLE -> "INSTALL_FAILED_CPU_ABI_INCOMPATIBLE"
            PackageManagerHidden.INSTALL_FAILED_NO_MATCHING_ABIS -> "INSTALL_FAILED_NO_MATCHING_ABIS"
            PackageManagerHidden.INSTALL_FAILED_VERSION_DOWNGRADE -> "INSTALL_FAILED_VERSION_DOWNGRADE"
            PackageManagerHidden.INSTALL_FAILED_MISSING_SPLIT -> "INSTALL_FAILED_MISSING_SPLIT"
            PackageManagerHidden.INSTALL_FAILED_DEPRECATED_SDK_VERSION -> "INSTALL_FAILED_DEPRECATED_SDK_VERSION"
            PackageManagerHidden.INSTALL_FAILED_USER_RESTRICTED -> "INSTALL_FAILED_USER_RESTRICTED"
            PackageManagerHidden.INSTALL_FAILED_ABORTED -> "INSTALL_FAILED_ABORTED"
            PackageManagerHidden.INSTALL_PARSE_FAILED_NO_CERTIFICATES -> "INSTALL_PARSE_FAILED_NO_CERTIFICATES"
            else -> "INSTALL_FAILED_$legacyStatus"
        }
    }
}
