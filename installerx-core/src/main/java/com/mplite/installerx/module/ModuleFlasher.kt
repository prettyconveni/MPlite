// SPDX-License-Identifier: GPL-3.0-only
// Ported and adapted from InstallerX-Revived (https://github.com/wxxsfxyzm/InstallerX-Revived)
package com.mplite.installerx.module

import com.mplite.installerx.model.InstallerXException
import com.mplite.installerx.model.ModuleInfo
import com.mplite.installerx.model.RootMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import java.io.File

/**
 * Flashes Magisk / KernelSU / APatch module ZIPs via `su -c` with live line-by-line output.
 */
object ModuleFlasher {

    fun detectRootMode(): RootMode {
        return try {
            val proc = ProcessBuilder(
                "su",
                "-c",
                "if command -v ksud >/dev/null 2>&1; then echo KSU; " +
                    "elif command -v apd >/dev/null 2>&1; then echo APATCH; " +
                    "elif command -v magisk >/dev/null 2>&1; then echo MAGISK; " +
                    "else echo NONE; fi",
            ).redirectErrorStream(true).start()
            val out = proc.inputStream.bufferedReader().use { it.readText().trim() }
            proc.waitFor()
            when {
                out.contains("KSU") -> RootMode.KERNELSU
                out.contains("APATCH") -> RootMode.APATCH
                out.contains("MAGISK") -> RootMode.MAGISK
                else -> RootMode.AUTO
            }
        } catch (_: Exception) {
            RootMode.AUTO
        }
    }

    fun buildShellCommand(rootMode: RootMode, modulePath: String): String {
        val safePath = "'" + modulePath.replace("'", "'\"'\"'") + "'"
        return when (rootMode) {
            RootMode.MAGISK -> "magisk --install-module $safePath"
            RootMode.KERNELSU -> "ksud module install $safePath"
            RootMode.APATCH -> "apd module install $safePath"
            RootMode.AUTO -> throw IllegalStateException("RootMode must be resolved before building command")
        }
    }

    fun flashModule(module: ModuleInfo, requestedMode: RootMode = RootMode.AUTO): Flow<String> = callbackFlow {
        val file: File = module.sourceFile
        if (!file.isAbsolute || !file.isFile) {
            close(InstallerXException(-1, "MODULE_FILE_INVALID", "Module file not found: ${file.path}"))
            return@callbackFlow
        }

        val resolvedMode = if (requestedMode == RootMode.AUTO) {
            val detected = detectRootMode()
            if (detected == RootMode.AUTO) {
                close(
                    InstallerXException(
                        -1,
                        "NO_ROOT_MANAGER",
                        "No Magisk, KernelSU, or APatch CLI found via su",
                    ),
                )
                return@callbackFlow
            }
            detected
        } else {
            requestedMode
        }

        val installCmd = buildShellCommand(resolvedMode, file.absolutePath)
        trySend("> $installCmd")

        var process: Process? = null
        var completionHandle: kotlinx.coroutines.DisposableHandle? = null
        try {
            val startedProcess = ProcessBuilder("su", "-c", installCmd)
                .redirectErrorStream(true)
                .start()
            process = startedProcess
            completionHandle = coroutineContext[Job]?.invokeOnCompletion {
                try {
                    startedProcess.destroyForcibly()
                } catch (_: Throwable) {
                }
            }

            val reader = startedProcess.inputStream.bufferedReader()
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                trySend(line!!)
            }

            val exitCode = startedProcess.waitFor()
            if (exitCode == 0) {
                close()
            } else {
                close(
                    InstallerXException(
                        exitCode,
                        "MODULE_INSTALL_FAILED",
                        "Module flash exited with code $exitCode",
                    ),
                )
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            close(
                InstallerXException(
                    -1,
                    "MODULE_CMD_FAILED",
                    "Failed to run module flash command: ${e.message}",
                    e,
                ),
            )
        } finally {
            completionHandle?.dispose()
            try {
                process?.destroyForcibly()
            } catch (_: Throwable) {
            }
        }

        awaitClose {
            try {
                process?.destroyForcibly()
            } catch (_: Throwable) {
            }
        }
    }.flowOn(Dispatchers.IO)
}
