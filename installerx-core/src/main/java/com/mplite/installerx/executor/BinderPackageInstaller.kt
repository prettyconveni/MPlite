// SPDX-License-Identifier: GPL-3.0-only
// Ported and adapted from InstallerX-Revived (https://github.com/wxxsfxyzm/InstallerX-Revived)
package com.mplite.installerx.executor

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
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
 * - SYSTEM: Standard `PackageInstaller` session with self-loop protection
 */
object BinderPackageInstaller {
    private const val TAG = "InstallerX.Executor"
    private const val DELETE_KEEP_DATA = 0x00000001
    private const val CONFIRM_CHANNEL_ID = "installerx_confirm"
    private const val CONFIRM_NOTIF_BASE_ID = 0x51A0
    const val ERROR_SYSTEM_CONFIRM_HIJACKED = "SYSTEM_CONFIRM_HIJACKED"

    internal fun formatInstallErrorDetail(code: String, msg: String, status: Int, legacyStatus: Int): String =
        if (msg.isNotBlank()) {
            if (msg.startsWith(code)) msg else "$code: $msg"
        } else {
            "$code (status=$status, legacy=$legacyStatus)"
        }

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

    suspend fun approveSession(
        context: Context,
        sessionId: Int,
        granted: Boolean,
        requestedMode: AuthorizerMode = AuthorizerMode.AUTO,
    ) = withContext(Dispatchers.IO) {
        HiddenApiHelper.ensureBypassed()
        val appContext = context.applicationContext
        val mode = resolveEffectiveMode(requestedMode)
        when (mode) {
            AuthorizerMode.ROOT -> {
                AppProcessHost.openRoot(appContext).use { host ->
                    val iPi = resolveIPackageInstaller(host::wrapBinder)
                    iPi.setPermissionsResult(sessionId, granted)
                }
            }
            AuthorizerMode.SHIZUKU -> {
                if (!isShizukuReady()) {
                    throw InstallerXException(-1, "SHIZUKU_UNAVAILABLE", "Shizuku is not ready")
                }
                val iPi = resolveIPackageInstaller { ShizukuBinderWrapper(it) }
                iPi.setPermissionsResult(sessionId, granted)
            }
            else -> throw InstallerXException(
                -1,
                ERROR_SYSTEM_CONFIRM_HIJACKED,
                "Approving a session directly requires Root or Shizuku",
            )
        }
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
                try {
                    AppProcessHost.openRoot(appContext).use { host ->
                        executeBatchWithWrapper(
                            context = appContext,
                            mode = AuthorizerMode.ROOT,
                            packages = allPackages,
                            options = options,
                            wrapBinder = host::wrapBinder,
                            onProgress = onProgress,
                        )
                    }
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    if (t is InstallerXException && (
                            t.errorCode.startsWith("INSTALL_FAILED_") ||
                                t.errorCode.startsWith("INSTALL_PARSE_FAILED_") ||
                                t.errorCode.startsWith("UNINSTALL_FAILED_") ||
                                t.errorCode == "NO_APK_SELECTED"
                            )
                    ) {
                        throw t
                    }
                    Log.w(TAG, "Root app_process install failed, falling back to pm shell", t)
                    executeBatchRootShell(
                        context = appContext,
                        packages = allPackages,
                        options = options,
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
                    mode = AuthorizerMode.SHIZUKU,
                    packages = allPackages,
                    options = options,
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
            val allVerified = allPackages.all { pkg ->
                verifyPackageInstalled(appContext, pkg, options.allowDowngrade)
            }
            if (allVerified) {
                allPackages.flatMap { it.sourceFiles }.distinct().forEach { f ->
                    runCatching { if (f.isFile) f.delete() }
                }
            } else {
                Log.w(TAG, "Skipping autoDeleteSource: installed package version check failed")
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
                try {
                    AppProcessHost.openRoot(appContext).use { host ->
                        uninstallViaBinder(appContext, AuthorizerMode.ROOT, packageName, flags, host::wrapBinder)
                    }
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    if (t is InstallerXException && t.errorCode.startsWith("UNINSTALL_FAILED_")) {
                        throw t
                    }
                    Log.w(TAG, "Root app_process uninstall failed, falling back to pm shell", t)
                    uninstallViaRootShell(packageName, keepData, ignoreNotInstalled = false)
                }
            }
            AuthorizerMode.SHIZUKU -> {
                if (!isShizukuReady()) {
                    throw InstallerXException(-1, "SHIZUKU_UNAVAILABLE", "Shizuku is not ready")
                }
                uninstallViaBinder(appContext, AuthorizerMode.SHIZUKU, packageName, flags) { ShizukuBinderWrapper(it) }
            }
            AuthorizerMode.SYSTEM, AuthorizerMode.AUTO -> {
                val receiver = LocalIntentReceiver()
                appContext.packageManager.packageInstaller.uninstall(packageName, receiver.getIntentSender())
                awaitAndVerifyResult(
                    context = appContext,
                    mode = AuthorizerMode.SYSTEM,
                    sessionId = -1,
                    iPackageInstaller = null,
                    receiver = receiver,
                    isUninstall = true,
                )
            }
        }
    }

    private suspend fun executeBatchWithWrapper(
        context: Context,
        mode: AuthorizerMode,
        packages: List<PackageAnalysis>,
        options: InstallOptions,
        wrapBinder: (IBinder) -> IBinder,
        onProgress: (InstallProgress) -> Unit,
    ) {
        val iPackageInstaller = resolveIPackageInstaller(wrapBinder)
        val packageInstaller = createWrappedPackageInstaller(context, mode, options, iPackageInstaller)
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
                uninstallViaBinder(context, mode, pkg.packageName, flags, wrapBinder)
            }

            installSinglePackage(
                context = context,
                mode = mode,
                packageInstaller = packageInstaller,
                iPackageInstaller = iPackageInstaller,
                pkg = pkg,
                options = options,
                isPrivileged = true,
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
                awaitAndVerifyResult(
                    context = context,
                    mode = AuthorizerMode.SYSTEM,
                    sessionId = -1,
                    iPackageInstaller = null,
                    receiver = receiver,
                    isUninstall = true,
                )
            }

            installSinglePackage(
                context = context,
                mode = AuthorizerMode.SYSTEM,
                packageInstaller = packageInstaller,
                iPackageInstaller = null,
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
        mode: AuthorizerMode,
        packageInstaller: PackageInstaller,
        iPackageInstaller: IPackageInstaller?,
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
        val useInheritExisting = pkg.isSplitOnlyApk &&
            pkg.baseEntry == null &&
            pkg.installed != null &&
            pkg.installed.versionCode == pkg.versionCode
        val sessionMode = if (useInheritExisting) {
            PackageInstaller.SessionParams.MODE_INHERIT_EXISTING
        } else {
            PackageInstaller.SessionParams.MODE_FULL_INSTALL
        }
        val params = PackageInstaller.SessionParams(sessionMode)
        params.setAppPackageName(pkg.packageName)
        if (totalBytes > 0L) {
            params.setSize(totalBytes)
        }
        val installerPkg = options.installerPackageName?.takeIf { it.isNotBlank() }
        if (isPrivileged && installerPkg != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching { params.setInstallerPackageName(installerPkg) }
        }
        if (options.requestUpdateOwnership && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching { params.setRequestUpdateOwnership(true) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }

        if (isPrivileged) {
            var flags = params.installFlagsCompat or options.buildInstallFlags()
            val effectivelyInstalled = pkg.installed != null && !options.uninstallFirst
            if (effectivelyInstalled) {
                flags = flags and PackageManagerHidden.INSTALL_GRANT_ALL_REQUESTED_PERMISSIONS.inv()
            }
            params.installFlagsCompat = flags
        }

        var sessionId = -1
        var session: PackageInstaller.Session? = null
        try {
            sessionId = packageInstaller.createSession(params)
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
            awaitAndVerifyResult(
                context = context,
                mode = mode,
                sessionId = sessionId,
                iPackageInstaller = iPackageInstaller,
                receiver = receiver,
                isUninstall = false,
            )
        } catch (e: Throwable) {
            runCatching { session?.abandon() }
            if (session == null && sessionId >= 0) {
                runCatching {
                    iPackageInstaller?.abandonSession(sessionId) ?: packageInstaller.abandonSession(sessionId)
                }
            }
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

    /**
     * Strictly separates PackageInstaller callingPackage per privilege UID so AppOps never
     * rejects Shizuku (uid 2000) with SecurityException when spoofing Play Store attribution.
     */
    private fun resolveCallerPackage(context: Context, mode: AuthorizerMode, options: InstallOptions): String = when (mode) {
        AuthorizerMode.SHIZUKU -> "com.android.shell"
        AuthorizerMode.ROOT -> options.installerPackageName?.takeIf { it.isNotBlank() } ?: "com.android.shell"
        else -> context.packageName
    }

    private fun createWrappedPackageInstaller(
        context: Context,
        mode: AuthorizerMode,
        options: InstallOptions,
        iPackageInstaller: IPackageInstaller,
    ): PackageInstaller {
        val userId = Process.myUid() / 100000
        val callerPkg = resolveCallerPackage(context, mode, options)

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
        mode: AuthorizerMode,
        packageName: String,
        flags: Int,
        wrapBinder: (IBinder) -> IBinder,
    ) {
        val iPackageInstaller = resolveIPackageInstaller(wrapBinder)
        val receiver = LocalIntentReceiver()
        val userId = Process.myUid() / 100000
        val versioned = VersionedPackage(packageName, PackageManager.VERSION_CODE_HIGHEST)
        iPackageInstaller.uninstall(versioned, "com.android.shell", flags, receiver.getIntentSender(), userId)
        awaitAndVerifyResult(
            context = context,
            mode = mode,
            sessionId = -1,
            iPackageInstaller = iPackageInstaller,
            receiver = receiver,
            isUninstall = true,
        )
    }

    private sealed class WaitOutcome {
        data class Broadcast(val intent: Intent) : WaitOutcome()
        data object SelfLoopDetected : WaitOutcome()
    }

    private suspend fun awaitAndVerifyResult(
        context: Context,
        mode: AuthorizerMode,
        sessionId: Int,
        iPackageInstaller: IPackageInstaller?,
        receiver: LocalIntentReceiver,
        isUninstall: Boolean,
    ) {
        val loopSignal: CompletableDeferred<Unit>? = if (sessionId >= 0) {
            ActiveSessionRegistry.register(sessionId)
        } else {
            null
        }
        var pendingActionHandled = false

        try {
            while (true) {
                val outcome: WaitOutcome = if (loopSignal != null) {
                    try {
                        withTimeout(180_000L) {
                            select {
                                receiver.channel.onReceive { WaitOutcome.Broadcast(it) }
                                loopSignal.onAwait { WaitOutcome.SelfLoopDetected }
                            }
                        }
                    } catch (e: TimeoutCancellationException) {
                        throw InstallerXException(
                            -1,
                            "INSTALL_TIMEOUT",
                            "Installation timed out waiting for PackageInstaller result",
                            e,
                        )
                    }
                } else {
                    WaitOutcome.Broadcast(receiver.getResult())
                }

                if (outcome is WaitOutcome.SelfLoopDetected) {
                    throw InstallerXException(
                        PackageInstaller.STATUS_FAILURE_ABORTED,
                        ERROR_SYSTEM_CONFIRM_HIJACKED,
                        "System install confirmation was redirected back to MPlite. Switch installer backend to Root or Shizuku.",
                    )
                }

                val intent = (outcome as WaitOutcome.Broadcast).intent
                val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    if (pendingActionHandled) {
                        throw InstallerXException(
                            status,
                            ERROR_SYSTEM_CONFIRM_HIJACKED,
                            "Repeated confirmation loop detected. Switch installer backend to Root or Shizuku.",
                        )
                    }
                    pendingActionHandled = true

                    if ((mode == AuthorizerMode.ROOT || mode == AuthorizerMode.SHIZUKU) &&
                        iPackageInstaller != null && sessionId >= 0
                    ) {
                        val approved = runCatching {
                            iPackageInstaller.setPermissionsResult(sessionId, true)
                        }.isSuccess
                        if (approved) continue
                    }

                    val rawAction = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(Intent.EXTRA_INTENT)
                    } ?: throw InstallerXException(status, "PENDING_ACTION_MISSING", "Missing confirmation intent")

                    val safeAction = resolveSafeSystemConfirmIntent(context, rawAction)
                        ?: throw InstallerXException(
                            status,
                            ERROR_SYSTEM_CONFIRM_HIJACKED,
                            "System install confirmation resolves to MPlite itself. Switch installer backend to Root or Shizuku.",
                        )

                    val launchIntent = safeAction.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (isAppInForeground(context)) {
                        context.startActivity(launchIntent)
                    } else {
                        postConfirmationNotification(context, sessionId, launchIntent, isUninstall)
                    }
                    continue
                }

                if (status == PackageInstaller.STATUS_SUCCESS) {
                    return
                }

                val legacyStatus = intent.getIntExtra(PackageInstallerHidden.EXTRA_LEGACY_STATUS, status)
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
                val code = if (isUninstall) "UNINSTALL_FAILED_$legacyStatus" else InstallerXException.classifyLegacyStatus(legacyStatus)
                val detail = formatInstallErrorDetail(code, msg, status, legacyStatus)
                Log.w(TAG, detail)
                throw InstallerXException(legacyStatus, code, detail)
            }
        } finally {
            cancelConfirmationNotification(context, sessionId)
            if (sessionId >= 0) {
                ActiveSessionRegistry.unregister(sessionId)
            }
        }
    }

    private fun isAppInForeground(context: Context): Boolean {
        return try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return false
            val myPid = Process.myPid()
            am.runningAppProcesses?.any { proc ->
                proc.pid == myPid &&
                    proc.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
            } == true
        } catch (_: Throwable) {
            false
        }
    }

    private fun postConfirmationNotification(
        context: Context,
        sessionId: Int,
        confirmIntent: Intent,
        isUninstall: Boolean,
    ) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: run {
                context.startActivity(confirmIntent)
                return
            }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val existing = nm.getNotificationChannel(CONFIRM_CHANNEL_ID)
            if (existing == null) {
                val ch = NotificationChannel(
                    CONFIRM_CHANNEL_ID,
                    "Install confirmation",
                    NotificationManager.IMPORTANCE_HIGH,
                )
                nm.createNotificationChannel(ch)
            }
        }
        val notifId = CONFIRM_NOTIF_BASE_ID + (if (sessionId >= 0) sessionId and 0x0FFF else 0)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pi = PendingIntent.getActivity(context, notifId, confirmIntent, flags)
        val smallIcon = android.R.drawable.stat_sys_download_done
        val title = if (isUninstall) "Uninstall confirmation required" else "Install confirmation required"
        val text = "Tap to confirm in system installer"
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, CONFIRM_CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context).setPriority(Notification.PRIORITY_HIGH)
        }
        val notification = builder
            .setSmallIcon(smallIcon)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_STATUS)
            .build()
        try {
            nm.notify(notifId, notification)
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to post confirmation notification, falling back to startActivity", t)
            context.startActivity(confirmIntent)
        }
    }

    private fun cancelConfirmationNotification(context: Context, sessionId: Int) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val notifId = CONFIRM_NOTIF_BASE_ID + (if (sessionId >= 0) sessionId and 0x0FFF else 0)
            nm.cancel(notifId)
        } catch (_: Throwable) {
        }
    }

    /**
     * Prevents SYSTEM-mode confirmation intents from resolving back to MPlite itself
     * when MPlite is registered as the default package installer.
     */
    private fun resolveSafeSystemConfirmIntent(context: Context, raw: Intent): Intent? {
        val pm = context.packageManager
        val explicitPkg = raw.component?.packageName ?: raw.`package`
        if (explicitPkg != null && explicitPkg != context.packageName) {
            return raw
        }

        val resolved = pm.resolveActivity(raw, PackageManager.MATCH_DEFAULT_ONLY)
        if (resolved?.activityInfo?.packageName != context.packageName) {
            return raw
        }

        val candidates = pm.queryIntentActivities(raw, PackageManager.MATCH_ALL)
        val systemInstaller = candidates.firstOrNull { info ->
            val pkg = info.activityInfo.packageName
            val isSys = (info.activityInfo.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            pkg != context.packageName && isSys
        } ?: return null

        return Intent(raw).setComponent(
            ComponentName(systemInstaller.activityInfo.packageName, systemInstaller.activityInfo.name),
        )
    }

    private suspend fun executeBatchRootShell(
        context: Context,
        packages: List<PackageAnalysis>,
        options: InstallOptions,
        onProgress: (InstallProgress) -> Unit,
    ) {
        val sessionRegex = Regex("""\[(\d+)]""")
        val failureRegex = Regex("""Failure \[([A-Z0-9_]+)(?::\s*(.*))?]""")

        packages.forEachIndexed { idx, pkg ->
            coroutineContext.ensureActive()
            val entries = pkg.selectedEntries
            if (entries.isEmpty()) {
                throw InstallerXException(-1, "NO_APK_SELECTED", "No APK entries selected for ${pkg.packageName}")
            }

            if (options.uninstallFirst && pkg.installed != null) {
                onProgress(
                    InstallProgress(
                        phase = InstallPhase.PREPARING,
                        currentPackageName = pkg.packageName,
                        packageIndex = idx,
                        packageCount = packages.size,
                    ),
                )
                uninstallViaRootShell(pkg.packageName, options.keepDataOnUninstall, ignoreNotInstalled = true)
            }

            val allSizesKnown = entries.all { it.sizeBytes >= 0L }
            val totalBytes = entries.sumOf { it.sizeBytes.coerceAtLeast(0L) }
            val effectivelyInstalled = pkg.installed != null && !options.uninstallFirst
            val useInheritExisting = pkg.isSplitOnlyApk &&
                pkg.baseEntry == null &&
                pkg.installed != null &&
                pkg.installed.versionCode == pkg.versionCode
            val cmd = if (useInheritExisting) {
                StringBuilder("pm install-create -p ").append(shellQuote(pkg.packageName))
            } else {
                StringBuilder("pm install-create -r")
            }
            val installerPkg = options.installerPackageName?.takeIf { it.isNotBlank() }
            if (installerPkg != null) cmd.append(" -i ").append(shellQuote(installerPkg))
            cmd.append(" --user ").append(Process.myUid() / 100000)
            if (options.requestUpdateOwnership && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                cmd.append(" --request-update-ownership")
            }
            if (options.allowDowngrade) cmd.append(" -d")
            if (options.allowTestOnly) cmd.append(" -t")
            if (options.grantAllRequestedPermissions && !effectivelyInstalled) cmd.append(" -g")
            if (options.bypassLowTargetSdk && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                cmd.append(" --bypass-low-target-sdk-block")
            }
            if (options.dontKillApp) cmd.append(" --dont-kill")
            if (allSizesKnown && totalBytes > 0L) cmd.append(" -S ").append(totalBytes)

            val (createExit, createOut) = runSuCommand(cmd.toString())
            val sessionId = sessionRegex.find(createOut)?.groupValues?.get(1)?.toIntOrNull()
            if (createExit != 0 || sessionId == null) {
                throw InstallerXException(
                    -1,
                    "ROOT_SHELL_CREATE_FAILED",
                    "pm install-create failed (exit=$createExit): ${createOut.trim()}",
                )
            }

            val openZips = HashMap<File, ZipFile>()
            var writtenTotal = 0L
            var lastEmitTime = 0L
            try {
                onProgress(
                    InstallProgress(
                        phase = InstallPhase.WRITING,
                        bytesWritten = 0L,
                        totalBytes = totalBytes,
                        fraction = 0f,
                        currentPackageName = pkg.packageName,
                        currentEntryName = entries.first().fileName,
                        packageIndex = idx,
                        packageCount = packages.size,
                    ),
                )

                for (entry in entries) {
                    coroutineContext.ensureActive()
                    var tempFile: File? = null
                    val input: InputStream
                    val sizeBytes: Long
                    if (entry.zipEntryName != null) {
                        val zip = openZips.getOrPut(entry.sourceFile) { ZipFile(entry.sourceFile) }
                        val ze = zip.getEntry(entry.zipEntryName)
                            ?: throw InstallerXException(-1, "ZIP_ENTRY_MISSING", "Missing ZIP entry: ${entry.zipEntryName}")
                        val rawStream = zip.getInputStream(ze)
                        if (ze.size >= 0L) {
                            input = rawStream
                            sizeBytes = ze.size
                        } else {
                            val tmp = File.createTempFile("ix_write_", ".apk", context.cacheDir)
                            tempFile = tmp
                            try {
                                rawStream.use { src ->
                                    tmp.outputStream().use { dst ->
                                        src.copyTo(dst, 65536)
                                    }
                                }
                            } catch (t: Throwable) {
                                runCatching { tmp.delete() }
                                throw t
                            }
                            input = FileInputStream(tmp)
                            sizeBytes = tmp.length()
                        }
                    } else {
                        input = FileInputStream(entry.sourceFile)
                        sizeBytes = entry.sourceFile.length()
                    }

                    val rawName = entry.entryName.ifBlank { entry.fileName }
                    val safeName = rawName.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "base.apk" }
                    val writeCmd = "pm install-write -S $sizeBytes $sessionId ${shellQuote(safeName)} -"

                    val proc = ProcessBuilder("su", "-c", writeCmd)
                        .redirectErrorStream(true)
                        .start()
                    try {
                        val writeOut = coroutineScope {
                            val readerJob = async(Dispatchers.IO) {
                                proc.inputStream.bufferedReader().use { it.readText() }
                            }
                            input.use { stream ->
                                proc.outputStream.use { out ->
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
                                            onProgress(
                                                InstallProgress(
                                                    phase = InstallPhase.WRITING,
                                                    bytesWritten = writtenTotal,
                                                    totalBytes = totalBytes,
                                                    fraction = frac,
                                                    currentPackageName = pkg.packageName,
                                                    currentEntryName = entry.fileName,
                                                    packageIndex = idx,
                                                    packageCount = packages.size,
                                                ),
                                            )
                                        }
                                    }
                                    out.flush()
                                }
                            }
                            readerJob.await()
                        }
                        val writeExit = proc.waitFor()
                        if (writeExit != 0 || !writeOut.contains("Success", ignoreCase = true)) {
                            throw InstallerXException(
                                -1,
                                "ROOT_SHELL_WRITE_FAILED",
                                "pm install-write failed (exit=$writeExit): ${writeOut.trim()}",
                            )
                        }
                    } finally {
                        proc.destroy()
                        runCatching { tempFile?.delete() }
                    }
                }

                onProgress(
                    InstallProgress(
                        phase = InstallPhase.INSTALLING,
                        bytesWritten = totalBytes,
                        totalBytes = totalBytes,
                        fraction = 0.95f,
                        currentPackageName = pkg.packageName,
                        packageIndex = idx,
                        packageCount = packages.size,
                    ),
                )

                val (commitExit, commitOut) = runSuCommand("pm install-commit $sessionId")
                if (commitExit != 0 || !commitOut.contains("Success", ignoreCase = true)) {
                    val match = failureRegex.find(commitOut)
                    val code = match?.groupValues?.get(1)?.takeIf { it.isNotBlank() } ?: "INSTALL_FAILED_SHELL"
                    val msg = match?.groupValues?.get(2)?.trim()?.takeIf { it.isNotBlank() } ?: commitOut.trim()
                    throw InstallerXException(-1, code, "$code: $msg")
                }
            } catch (e: Throwable) {
                runCatching { runSuCommand("pm install-abandon $sessionId") }
                throw e
            } finally {
                openZips.values.forEach { runCatching { it.close() } }
            }
        }
    }

    private fun uninstallViaRootShell(
        packageName: String,
        keepData: Boolean,
        ignoreNotInstalled: Boolean,
    ) {
        val keepFlag = if (keepData) "-k " else ""
        val (exit, out) = runSuCommand("pm uninstall $keepFlag${shellQuote(packageName)}")
        if (exit == 0 && out.contains("Success", ignoreCase = true)) {
            return
        }
        val trimmed = out.trim()
        if (ignoreNotInstalled && (
                trimmed.contains("DELETE_FAILED_INTERNAL_ERROR", ignoreCase = true) ||
                    trimmed.contains("Unknown package", ignoreCase = true) ||
                    trimmed.contains("not installed", ignoreCase = true)
                )
        ) {
            return
        }
        val failureRegex = Regex("""Failure \[([A-Z0-9_]+)(?::\s*(.*))?]""")
        val match = failureRegex.find(trimmed)
        val code = match?.groupValues?.get(1)?.takeIf { it.isNotBlank() } ?: "UNINSTALL_FAILED_SHELL"
        val msg = match?.groupValues?.get(2)?.trim()?.takeIf { it.isNotBlank() } ?: trimmed
        throw InstallerXException(exit, code, "pm uninstall failed (exit=$exit): $msg")
    }

    private fun verifyPackageInstalled(
        context: Context,
        pkg: PackageAnalysis,
        allowDowngrade: Boolean,
    ): Boolean {
        val info = try {
            context.packageManager.getPackageInfo(pkg.packageName, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            return false
        } catch (_: Throwable) {
            return false
        }
        val expected = pkg.versionCode
        if (expected <= 0L) return true
        val actual = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
        return if (allowDowngrade) actual == expected else actual >= expected
    }

    private fun runSuCommand(command: String): Pair<Int, String> {
        val proc = ProcessBuilder("su", "-c", command)
            .redirectErrorStream(true)
            .start()
        return try {
            val output = proc.inputStream.bufferedReader().use { it.readText() }
            val exit = proc.waitFor()
            exit to output
        } finally {
            proc.destroy()
        }
    }

    private fun shellQuote(value: String): String =
        "'" + value.replace("'", "'\"'\"'") + "'"
}
