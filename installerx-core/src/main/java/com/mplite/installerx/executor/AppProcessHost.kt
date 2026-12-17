// SPDX-License-Identifier: GPL-3.0-only
// Ported and adapted from InstallerX-Revived (https://github.com/wxxsfxyzm/InstallerX-Revived)
package com.mplite.installerx.executor

import android.content.Context
import android.os.IBinder
import com.rosan.app_process.AppProcess
import java.io.Closeable

/**
 * Manages a root-backed `app_process` binder proxy via `:app-process`.
 */
class AppProcessHost private constructor(
    private val appProcess: AppProcess,
) : Closeable {

    fun wrapBinder(binder: IBinder): IBinder = appProcess.binderWrapper(binder)

    override fun close() {
        runCatching { appProcess.close() }
    }

    companion object {
        fun openRoot(context: Context): AppProcessHost {
            val appProcess = AppProcess.Root()
            if (!appProcess.init(context.applicationContext)) {
                runCatching { appProcess.close() }
                throw IllegalStateException("Failed to initialize root app_process bridge")
            }
            return AppProcessHost(appProcess)
        }

        fun isRootSuAvailable(): Boolean {
            return try {
                val proc = ProcessBuilder("su", "-c", "id")
                    .redirectErrorStream(true)
                    .start()
                val out = proc.inputStream.bufferedReader().use { it.readText() }
                val exit = proc.waitFor()
                exit == 0 && out.contains("uid=0")
            } catch (_: Exception) {
                false
            }
        }
    }
}
