// SPDX-License-Identifier: GPL-3.0-only
// Ported and adapted from InstallerX-Revived (https://github.com/wxxsfxyzm/InstallerX-Revived)
package com.mplite.installerx.executor

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.IPackageInstaller
import android.content.pm.IPackageInstallerSession
import android.content.pm.IPackageManager
import android.content.pm.PackageInstaller
import android.content.pm.PackageInstallerHidden
import android.content.pm.PackageManager
import android.content.pm.PackageManagerHidden
import android.content.pm.VersionedPackage
import android.os.Build
import android.os.IBinder
import android.os.IInterface
import android.os.Process
import android.os.ServiceManager
import android.util.Log
import com.mplite.installerx.model.AuthorizerMode
import com.mplite.installerx.model.InstallOptions
import com.mplite.installerx.model.InstallPhase
import com.mplite.installerx.model.InstallProgress
import com.mplite.installerx.model.InstallerXException
import com.mplite.installerx.model.PackageAnalysis
import com.mplite.installerx.model.SplitEntry
import com.mplite.installerx.reflect.HiddenApiHelper
import com.mplite.installerx.reflect.HiddenApiHelper.installFlagsCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.zip.ZipFile
import kotlin.coroutines.coroutineContext

/**
 * Multi-backend Android PackageInstaller engine ported from InstallerX-Revived.
 *
 * Supports:
 * - ROOT: Binder proxy via `:app-process` (`AppProcessHost`)
 * - SHIZUKU: Binder proxy via `ShizukuBinderWrapper`
 * - SYSTEM: Standard `PackageInstaller` session with user confirmation
 */
object BinderPackageInstaller {
    private const val TAG = "InstallerX.Executor"
    private const val DELETE_KEEP_DATA = 0x00000001

    fun isShizukuReady(): Boolean {
        return try {
            Shizuku.pingBinder() &&
                !Shizuku.isPreV11() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
    }

    fun resolveEffectiveMode(requested: AuthorizerMode): AuthorizerMode {
        if (requested != AuthorizerMode.AUTO) return requested
        if (AppProcessHost.isRootSuAvailable()) return AuthorizerMode.ROOT
        if (isShizukuReady()) return AuthorizerMode.SHIZUKU
        return AuthorizerMode.SYSTEM
    }

    suspend fun install(
        context: Context,
        analysis: PackageAnalysis,
        options: InstallOptions,
        onProgress: (InstallProgress) -> Unit = {},
    ) = withContext(Dispatchers.IO) {
        HiddenApiHelper.ensureBypassed()
        val appContext = context.applicationContext
        val allPackages = buildList {
            add(analysis)
            addAll(analysis.extraPackages)
        }
        val mode = resolveEffectiveMode(options.authorizerMode)

        when (mode) {
            AuthorizerMode.ROOT -> {
                AppProcessHost.openRoot(appContext).use { host ->
                    executeBatchWithWrapper(
                        context = appContext,
                        packages = allPackages,
                        options = options,
                        isPrivileged = true,
                        wrapBinder = host::wrapBinder,
                        onProgress = onProgress,
                    )
                }
            }
            AuthorizerMode.SHIZUKU -> {
                if (!isShizukuReady()) {
                    throw InstallerXException(-1, "SHIZUKU_UNAVAILABLE", "Shizuku service is not running or permission not granted")
                }
                executeBatchWithWrapper(
                    context = appContext,
                    packages = allPackages,
                    options = options,
                    isPrivileged = true,
                    wrapBinder = { ShizukuBinderWrapper(it) },
                    onProgress = onProgress,
                )
            }
            AuthorizerMode.SYSTEM, AuthorizerMode.AUTO -> {
                executeBatchSystem(
                    context = appContext,
                    packages = allPackages,
                    options = options,
                    onProgress = onProgress,
                )
            }
        }

        if (options.autoDeleteSource) {
            allPackages.flatMap { it.sourceFiles }.distinct().forEach { f ->
                runCatching { if (f.isFile) f.delete() }
            }
        }

        onProgress(
            InstallProgress(
                phase = InstallPhase.DONE,
                fraction = 1f,
                currentPackageName = analysis.packageName,
                packageIndex = allPackages.size,
                packageCount = allPackages.size,
            ),
        )
    }

    suspend fun uninstall(
        context: Context,
        packageName: String,
        keepData: Boolean,
        requestedMode: AuthorizerMode = AuthorizerMode.AUTO,
    ) = withContext(Dispatchers.IO) {
        HiddenApiHelper.ensureBypassed()
        val appContext = context.applicationContext
        val mode = resolveEffectiveMode(requestedMode)
        val flags = if (keepData) DELETE_KEEP_DATA else 0

        when (mode) {
            AuthorizerMode.ROOT -> {
                AppProcessHost.openRoot(appContext).use { host ->
                    uninstallViaBinder(appContext, packageName, flags, host::wrapBinder)
                }
            }
            AuthorizerMode.SHIZUKU -> {
                if (!isShizukuReady()) {
                    throw InstallerXException(-1, "SHIZUKU_UNAVAILABLE", "Shizuku is not ready")
                }
                uninstallViaBinder(appContext, packageName, flags) { ShizukuBinderWrapper(it) }
            }
            AuthorizerMode.SYSTEM, AuthorizerMode.AUTO -> {
                val receiver = LocalIntentReceiver()
                appContext.packageManager.packageInstaller.uninstall(packageName, receiver.getIntentSender())
                awaitAndVerifyResult(appContext, receiver, isUninstall = true)
            }
        }
    }

    private suspend fun executeBatchWithWrapper(
        context: Context,
        packages: List<PackageAnalysis>,
        options: InstallOptions,
        isPrivileged: Boolean,
        wrapBinder: (IBinder) -> IBinder,
        onProgress: (InstallProgress) -> Unit,
    ) {
        val packageInstaller = createWrappedPackageInstaller(context, options, wrapBinder)
        packages.forEachIndexed { idx, pkg ->
            coroutineContext.ensureActive()
            if (options.uninstallFirst && pkg.installed != null) {
                onProgress(
                    InstallProgress(
                        phase = InstallPhase.PREPARING,
                        currentPackageName = pkg.packageName,
                        packageIndex = idx,
                        packageCount = packages.size,
                    ),
                )
                val flags = if (options.keepDataOnUninstall) DELETE_KEEP_DATA else 0
                uninstallViaBinder(context, pkg.packageName, flags, wrapBinder)
            }

            installSinglePackage(
                context = context,
                packageInstaller = packageInstaller,
                pkg = pkg,
                options = options,
                isPrivileged = isPrivileged,
                wrapSession = { session -> wrapSessionBinder(session, wrapBinder) },
                pkgIndex = idx,
                pkgCount = packages.size,
                onProgress = onProgress,
            )
        }
    }

    private suspend fun executeBatchSystem(
        context: Context,
        packages: List<PackageAnalysis>,
        options: InstallOptions,
        onProgress: (InstallProgress) -> Unit,
    ) {
        val packageInstaller = context.packageManager.packageInstaller
        packages.forEachIndexed { idx, pkg ->
            coroutineContext.ensureActive()
            if (options.uninstallFirst && pkg.installed != null) {
                onProgress(
                    InstallProgress(
                        phase = InstallPhase.PREPARING,
                        currentPackageName = pkg.packageName,
                        packageIndex = idx,
                        packageCount = packages.size,
                    ),
                )
                val receiver = LocalIntentReceiver()
                packageInstaller.uninstall(pkg.packageName, receiver.getIntentSender())
                awaitAndVerifyResult(context, receiver, isUninstall = true)
            }

            installSinglePackage(
                context = context,
                packageInstaller = packageInstaller,
                pkg = pkg,
                options = options,
                isPrivileged = false,
                wrapSession = null,
                pkgIndex = idx,
                pkgCount = packages.size,
                onProgress = onProgress,
            )
        }
    }

    @SuppressLint("RequestInstallPackagesPolicy")
    private suspend fun installSinglePackage(
        context: Context,
        packageInstaller: PackageInstaller,
        pkg: PackageAnalysis,
        options: InstallOptions,
        isPrivileged: Boolean,
        wrapSession: ((PackageInstaller.Session) -> Unit)?,
        pkgIndex: Int,
        pkgCount: Int,
        onProgress: (InstallProgress) -> Unit,
    ) {
        val entries = pkg.selectedEntries
        if (entries.isEmpty()) {
            throw InstallerXException(-1, "NO_APK_SELECTED", "No APK entries selected for ${pkg.packageName}")
        }

        val totalBytes = entries.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(pkg.packageName)
        if (totalBytes > 0L) {
            params.setSize(totalBytes)
        }
        val installerPkg = options.installerPackageName?.takeIf { it.isNotBlank() }
        if (installerPkg != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            params.setInstallerPackageName(installerPkg)
        }
        if (options.requestUpdateOwnership && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            params.setRequestUpdateOwnership(true)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }

        if (isPrivileged) {
            var flags = params.installFlagsCompat or options.buildInstallFlags()
            // Only allow GRANT_ALL_REQUESTED_PERMISSIONS on fresh installs
            if (pkg.installed != null) {
                flags = flags and PackageManagerHidden.INSTALL_GRANT_ALL_REQUESTED_PERMISSIONS.inv()
            }
            params.installFlagsCompat = flags
        }

        var session: PackageInstaller.Session? = null
        try {
            val sessionId = packageInstaller.createSession(params)
            session = packageInstaller.openSession(sessionId)
            wrapSession?.invoke(session)

            onProgress(
                InstallProgress(
                    phase = InstallPhase.WRITING,
                    bytesWritten = 0L,
                    totalBytes = totalBytes,
                    fraction = 0f,
                    currentPackageName = pkg.packageName,
                    currentEntryName = entries.first().fileName,
                    packageIndex = pkgIndex,
                    packageCount = pkgCount,
                ),
            )

            writeEntriesToSession(session, entries, totalBytes, pkg.packageName, pkgIndex, pkgCount, onProgress)

            onProgress(
                InstallProgress(
                    phase = InstallPhase.INSTALLING,
                    bytesWritten = totalBytes,
                    totalBytes = totalBytes,
                    fraction = 0.95f,
                    currentPackageName = pkg.packageName,
                    packageIndex = pkgIndex,
                    packageCount = pkgCount,
                ),
            )

            val receiver = LocalIntentReceiver()
            session.commit(receiver.getIntentSender())
            awaitAndVerifyResult(context, receiver, isUninstall = false)
        } catch (e: Exception) {
            runCatching { session?.abandon() }
            throw e
        } finally {
            runCatching { session?.close() }
        }
    }

    private suspend fun writeEntriesToSession(
        session: PackageInstaller.Session,
        entries: List<SplitEntry>,
        totalBytes: Long,
        packageName: String,
        pkgIndex: Int,
        pkgCount: Int,
        onProgress: (InstallProgress) -> Unit,
    ) {
        val openZips = HashMap<File, ZipFile>()
        var writtenTotal = 0L
        var lastEmitTime = 0L
        try {
            for (entry in entries) {
                coroutineContext.ensureActive()
                val input: InputStream
                val sizeBytes: Long
                if (entry.zipEntryName != null) {
                    val zip = openZips.getOrPut(entry.sourceFile) { ZipFile(entry.sourceFile) }
                    val ze = zip.getEntry(entry.zipEntryName)
                        ?: throw InstallerXException(-1, "ZIP_ENTRY_MISSING", "Missing ZIP entry: ${entry.zipEntryName}")
                    input = zip.getInputStream(ze)
                    sizeBytes = ze.size
                } else {
                    input = FileInputStream(entry.sourceFile)
                    sizeBytes = entry.sourceFile.length()
                }

                input.use { stream ->
                    val writeName = entry.entryName.ifBlank { entry.fileName }
                    session.openWrite(writeName, 0, sizeBytes).use { out ->
                        val buf = ByteArray(65536)
                        var n: Int
                        while (stream.read(buf).also { n = it } != -1) {
                            coroutineContext.ensureActive()
                            out.write(buf, 0, n)
                            writtenTotal += n
                            val now = System.currentTimeMillis()
                            if (now - lastEmitTime >= 80L) {
                                lastEmitTime = now
                                val frac = if (totalBytes > 0L) (writtenTotal.toFloat() / totalBytes).coerceIn(0f, 0.94f) else 0f
                                runCatching { session.setStagingProgress(frac) }
                                onProgress(
                                    InstallProgress(
                                        phase = InstallPhase.WRITING,
                                        bytesWritten = writtenTotal,
                                        totalBytes = totalBytes,
                                        fraction = frac,
                                        currentPackageName = packageName,
                                        currentEntryName = entry.fileName,
                                        packageIndex = pkgIndex,
                                        packageCount = pkgCount,
                                    ),
                                )
                            }
                        }
                        session.fsync(out)
                    }
                }
            }
        } finally {
            openZips.values.forEach { runCatching { it.close() } }
        }
    }

    private fun createWrappedPackageInstaller(
        context: Context,
        options: InstallOptions,
        wrapBinder: (IBinder) -> IBinder,
    ): PackageInstaller {
        val iPackageInstaller = resolveIPackageInstaller(wrapBinder)
        val userId = Process.myUid() / 100000
        val callerPkg = options.installerPackageName?.takeIf { it.isNotBlank() } ?: context.packageName

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val ctor = HiddenApiHelper.getDeclaredConstructor(
                PackageInstaller::class.java,
                IPackageInstaller::class.java,
                String::class.java,
                String::class.java,
                Int::class.javaPrimitiveType!!,
            ) ?: throw IllegalStateException("PackageInstaller(S+) constructor not found")
            ctor.newInstance(iPackageInstaller, callerPkg, null, userId) as PackageInstaller
        } else {
            val ctor = HiddenApiHelper.getDeclaredConstructor(
                PackageInstaller::class.java,
                IPackageInstaller::class.java,
                String::class.java,
                Int::class.javaPrimitiveType!!,
            ) ?: throw IllegalStateException("PackageInstaller constructor not found")
            ctor.newInstance(iPackageInstaller, callerPkg, userId) as PackageInstaller
        }
    }

    private fun resolveIPackageInstaller(wrapBinder: (IBinder) -> IBinder): IPackageInstaller {
        val pmBinder = ServiceManager.getService("package")
            ?: throw IllegalStateException("ServiceManager.getService(\"package\") returned null")
        val iPm = IPackageManager.Stub.asInterface(wrapBinder(pmBinder))
        val installerBinder = iPm.packageInstaller.asBinder()
        return IPackageInstaller.Stub.asInterface(wrapBinder(installerBinder))
    }

    private fun wrapSessionBinder(session: PackageInstaller.Session, wrapBinder: (IBinder) -> IBinder) {
        val current = HiddenApiHelper.getFieldValue<IInterface>(session, "mSession", session.javaClass) ?: return
        val wrapped = IPackageInstallerSession.Stub.asInterface(wrapBinder(current.asBinder()))
        HiddenApiHelper.setFieldValue(session, "mSession", wrapped, session.javaClass)
    }

    private suspend fun uninstallViaBinder(
        context: Context,
        packageName: String,
        flags: Int,
        wrapBinder: (IBinder) -> IBinder,
    ) {
        val iPackageInstaller = resolveIPackageInstaller(wrapBinder)
        val receiver = LocalIntentReceiver()
        val userId = Process.myUid() / 100000
        val versioned = VersionedPackage(packageName, PackageManager.VERSION_CODE_HIGHEST)
        iPackageInstaller.uninstall(versioned, context.packageName, flags, receiver.getIntentSender(), userId)
        awaitAndVerifyResult(context, receiver, isUninstall = true)
    }

    private suspend fun awaitAndVerifyResult(
        context: Context,
        receiver: LocalIntentReceiver,
        isUninstall: Boolean,
    ) {
        while (true) {
            val intent = receiver.getResult()
            val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                val action = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                } ?: throw InstallerXException(status, "PENDING_ACTION_MISSING", "Missing confirmation intent")
                context.startActivity(action.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                continue
            }
            if (status == PackageInstaller.STATUS_SUCCESS) {
                return
            }
            val legacyStatus = intent.getIntExtra(PackageInstallerHidden.EXTRA_LEGACY_STATUS, status)
            val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
            val code = if (isUninstall) "UNINSTALL_FAILED_$legacyStatus" else InstallerXException.classifyLegacyStatus(legacyStatus)
            val detail = if (msg.isNotBlank()) "$code: $msg" else "$code (status=$status, legacy=$legacyStatus)"
            Log.w(TAG, detail)
            throw InstallerXException(legacyStatus, code, detail)
        }
    }
}
