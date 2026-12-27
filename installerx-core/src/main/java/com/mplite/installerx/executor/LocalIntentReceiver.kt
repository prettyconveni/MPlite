// SPDX-License-Identifier: GPL-3.0-only
// Ported from InstallerX-Revived (https://github.com/wxxsfxyzm/InstallerX-Revived)
package com.mplite.installerx.executor

import android.content.IIntentReceiver
import android.content.IIntentSender
import android.content.Intent
import android.content.IntentSender
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import com.mplite.installerx.model.InstallerXException
import com.mplite.installerx.reflect.HiddenApiHelper
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.milliseconds

class LocalIntentReceiver {
    companion object {
        private const val TAG = "InstallerX.Receiver"
        private const val RESULT_TIMEOUT_MS = 5 * 60 * 1000L
    }

    internal val channel = Channel<Intent>(Channel.BUFFERED)

    private val localSender = object : IIntentSender.Stub() {
        override fun send(
            code: Int,
            intent: Intent?,
            resolvedType: String?,
            whitelistToken: IBinder?,
            finishedReceiver: IIntentReceiver?,
            requiredPermission: String?,
            options: Bundle?,
        ) {
            if (intent == null) {
                Log.w(TAG, "Received null intent")
                return
            }
            val result = channel.trySend(intent)
            if (result.isFailure) {
                Log.w(TAG, "Failed to enqueue result intent", result.exceptionOrNull())
            }
        }
    }

    fun getIntentSender(): IntentSender {
        val ctor = HiddenApiHelper.getDeclaredConstructor(
            IntentSender::class.java,
            IIntentSender::class.java,
        ) ?: throw IllegalStateException("IntentSender(IIntentSender) constructor not accessible")
        return ctor.newInstance(localSender) as IntentSender
    }

    suspend fun getResult(): Intent = try {
        withTimeout(RESULT_TIMEOUT_MS.milliseconds) {
            channel.receive()
        }
    } catch (e: TimeoutCancellationException) {
        throw InstallerXException(
            -1,
            "INSTALL_TIMEOUT",
            "Installation timed out waiting for PackageInstaller result",
            e,
        )
    }
}
