// SPDX-License-Identifier: GPL-3.0-only
package com.mplite.installerx.executor

import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap

/**
 * Tracks in-flight PackageInstaller session IDs started by this process so the
 * relay/installer activity can immediately detect and break self-hijack loops
 * (e.g. when MPlite is the default APK handler or InxLocker redirects
 * CONFIRM_INSTALL back into MPlite).
 */
object ActiveSessionRegistry {
    private val activeSessions = ConcurrentHashMap<Int, CompletableDeferred<Unit>>()

    fun register(sessionId: Int): CompletableDeferred<Unit> {
        val deferred = CompletableDeferred<Unit>()
        activeSessions[sessionId] = deferred
        return deferred
    }

    @JvmStatic
    fun isSelfSession(sessionId: Int): Boolean = sessionId >= 0 && activeSessions.containsKey(sessionId)

    @JvmStatic
    fun notifyLoopDetected(sessionId: Int) {
        if (sessionId >= 0) {
            activeSessions[sessionId]?.complete(Unit)
        }
    }

    fun unregister(sessionId: Int) {
        activeSessions.remove(sessionId)
    }
}
