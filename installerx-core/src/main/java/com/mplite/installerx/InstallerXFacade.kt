// SPDX-License-Identifier: GPL-3.0-only
// Ported and adapted from InstallerX-Revived (https://github.com/wxxsfxyzm/InstallerX-Revived)
package com.mplite.installerx

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.mplite.installerx.executor.AppProcessHost
import com.mplite.installerx.executor.BinderPackageInstaller
import com.mplite.installerx.model.AuthorizerMode
import com.mplite.installerx.model.InstallOptions
import com.mplite.installerx.model.InstallProgress
import com.mplite.installerx.model.InstallerXException
import com.mplite.installerx.model.ModuleInfo
import com.mplite.installerx.model.PackageAnalysis
import com.mplite.installerx.model.RootMode
import com.mplite.installerx.module.ModuleFlasher
import com.mplite.installerx.parser.ContainerAnalyzer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import java.io.File

/**
 * Java-friendly facade over `:installerx-core`. All callbacks are dispatched on the Main thread.
 */
object InstallerXFacade {
    private const val TAG = "InstallerX.Facade"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    interface ApproveCallback {
        fun onSuccess()
        fun onError(error: Throwable)
    }

    interface CancellableHandle {
        fun cancel()
        fun isCancelled(): Boolean
    }

    interface AnalysisCallback {
        fun onSuccess(analysis: PackageAnalysis)
        fun onError(error: Throwable)
    }

    interface InstallCallback {
        fun onProgress(progress: InstallProgress)
        fun onSuccess()
        fun onError(error: Throwable)
    }

    interface ModuleFlashCallback {
        fun onOutputLine(line: String)
        fun onSuccess()
        fun onError(error: Throwable)
    }

    private class JobHandle(private val job: Job) : CancellableHandle {
        override fun cancel() {
            job.cancel()
        }

        override fun isCancelled(): Boolean = job.isCancelled
    }

    @JvmStatic
    fun analyze(
        context: Context,
        files: List<File>,
        callback: AnalysisCallback,
    ): CancellableHandle {
        val appContext = context.applicationContext
        val job = scope.launch {
            try {
                val result = ContainerAnalyzer.analyzeFiles(appContext, files)
                postMain { callback.onSuccess(result) }
            } catch (te: TimeoutCancellationException) {
                postMain {
                    callback.onError(
                        InstallerXException(
                            -1,
                            "INSTALL_TIMEOUT",
                            "Installation timed out waiting for PackageInstaller result",
                            te,
                        ),
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                postMain { callback.onError(t) }
            }
        }
        return JobHandle(job)
    }

    @JvmStatic
    fun install(
        context: Context,
        analysis: PackageAnalysis,
        options: InstallOptions,
        callback: InstallCallback,
    ): CancellableHandle {
        val appContext = context.applicationContext
        val job = scope.launch {
            try {
                BinderPackageInstaller.install(appContext, analysis, options) { progress ->
                    postMain { callback.onProgress(progress) }
                }
                postMain { callback.onSuccess() }
            } catch (te: TimeoutCancellationException) {
                postMain {
                    callback.onError(
                        InstallerXException(
                            -1,
                            "INSTALL_TIMEOUT",
                            "Installation timed out waiting for PackageInstaller result",
                            te,
                        ),
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                postMain { callback.onError(t) }
            }
        }
        return JobHandle(job)
    }

    @JvmStatic
    fun flashModule(
        module: ModuleInfo,
        rootMode: RootMode,
        callback: ModuleFlashCallback,
    ): CancellableHandle {
        val job = scope.launch {
            try {
                ModuleFlasher.flashModule(module, rootMode).collect { line ->
                    postMain { callback.onOutputLine(line) }
                }
                postMain { callback.onSuccess() }
            } catch (te: TimeoutCancellationException) {
                postMain {
                    callback.onError(
                        InstallerXException(
                            -1,
                            "INSTALL_TIMEOUT",
                            "Installation timed out waiting for PackageInstaller result",
                            te,
                        ),
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                postMain { callback.onError(t) }
            }
        }
        return JobHandle(job)
    }

    @JvmStatic
    fun isShizukuReady(): Boolean = BinderPackageInstaller.isShizukuReady()

    @JvmStatic
    fun isRootAvailable(): Boolean = AppProcessHost.isRootSuAvailable()

    @JvmStatic
    fun detectRootMode(): RootMode = ModuleFlasher.detectRootMode()

    @JvmStatic
    fun resolveEffectiveAuthorizer(requested: AuthorizerMode): AuthorizerMode =
        BinderPackageInstaller.resolveEffectiveMode(requested)

    @JvmStatic
    fun approveSession(
        context: Context,
        sessionId: Int,
        granted: Boolean,
        requestedMode: AuthorizerMode,
        onDone: Runnable?,
    ): CancellableHandle {
        return approveSession(
            context = context,
            sessionId = sessionId,
            granted = granted,
            requestedMode = requestedMode,
            callback = object : ApproveCallback {
                override fun onSuccess() {
                    onDone?.run()
                }

                override fun onError(error: Throwable) {
                    onDone?.run()
                }
            },
        )
    }

    @JvmStatic
    fun approveSession(
        context: Context,
        sessionId: Int,
        granted: Boolean,
        requestedMode: AuthorizerMode,
        callback: ApproveCallback?,
    ): CancellableHandle {
        val appContext = context.applicationContext
        val job = scope.launch {
            try {
                BinderPackageInstaller.approveSession(appContext, sessionId, granted, requestedMode)
                if (callback != null) {
                    postMain { callback.onSuccess() }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "approveSession(sessionId=$sessionId, granted=$granted, mode=$requestedMode) failed", t)
                if (callback != null) {
                    postMain { callback.onError(t) }
                }
            }
        }
        return JobHandle(job)
    }

    private fun postMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }
}
