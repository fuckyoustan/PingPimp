package org.pingpimp.root

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.pingpimp.ipc.DaemonTransport

class NativeTweak(private val transport: DaemonTransport) {
    private val checking = Mutex()
    private var verified: Any? = null

    suspend fun isAvailable(): Boolean = checking.withLock {
        val session = transport.sessionId ?: return false
        if (session === verified) return true
        val result = transport.execute("selftest", emptyList(), 8_000L)
        if (!result.ok || !result.output.startsWith("OK ")) return false
        verified = session
        true
    }

    suspend fun run(command: String, vararg args: String, timeoutMs: Long = 20_000L): ShellResult? {
        if (!isAvailable()) return null
        return transport.execute(command, args.toList(), timeoutMs)
    }
}
