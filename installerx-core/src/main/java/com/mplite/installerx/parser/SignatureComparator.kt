// SPDX-License-Identifier: GPL-3.0-only
// Ported and adapted from InstallerX-Revived (https://github.com/wxxsfxyzm/InstallerX-Revived)
package com.mplite.installerx.parser

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import com.mplite.installerx.model.SignatureStatus
import java.io.File
import java.security.MessageDigest
import java.util.jar.JarFile

object SignatureComparator {

    fun getInstalledSignatureSha256(context: Context, packageName: String): String? {
        val pm = context.packageManager
        return try {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
            }
            extractPrimarySha256(info)
        } catch (_: Exception) {
            null
        }
    }

    fun getApkSignatureSha256(context: Context, apkFile: File): String? {
        val pm = context.packageManager
        val info = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNATURES)
            }
        } catch (_: Exception) {
            null
        }
        extractPrimarySha256(info)?.let { return it }

        // Fallback: read V1 certificate from JAR entries if platform archive parser returned null
        return try {
            JarFile(apkFile, true).use { jar ->
                val manifestEntry = jar.getJarEntry("AndroidManifest.xml") ?: return null
                jar.getInputStream(manifestEntry).use { input ->
                    val buf = ByteArray(8192)
                    while (input.read(buf) != -1) {
                        // Drain stream so JarFile populates certificates
                    }
                }
                val cert = manifestEntry.certificates?.firstOrNull() ?: return null
                sha256Hex(cert.encoded)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun compare(installedSha256: String?, apkSha256: String?, isInstalled: Boolean): SignatureStatus {
        if (!isInstalled) return SignatureStatus.NEW_INSTALL
        if (installedSha256.isNullOrBlank() || apkSha256.isNullOrBlank()) return SignatureStatus.UNKNOWN
        return if (installedSha256.equals(apkSha256, ignoreCase = true)) {
            SignatureStatus.MATCH
        } else {
            SignatureStatus.MISMATCH
        }
    }

    private fun extractPrimarySha256(info: PackageInfo?): String? {
        if (info == null) return null
        val sigs: Array<Signature>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo
            if (signingInfo != null) {
                if (signingInfo.hasMultipleSigners()) {
                    signingInfo.apkContentsSigners
                } else {
                    signingInfo.signingCertificateHistory
                }
            } else {
                null
            }
        } else {
            @Suppress("DEPRECATION")
            info.signatures
        }
        val first = sigs?.firstOrNull() ?: return null
        return sha256Hex(first.toByteArray())
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(String.format("%02X", b.toInt() and 0xFF))
        }
        return sb.toString()
    }
}
