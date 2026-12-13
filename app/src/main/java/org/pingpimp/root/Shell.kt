package org.pingpimp.root

import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class ShellResult(val exitCode: Int, val output: String) {
    val ok: Boolean get() = exitCode == 0
}

/** Seam to the root shell, so tweak logic never touches `su` or processes directly. */
interface Shell {
    suspend fun run(script: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): ShellResult

    /** True when `su` grants uid 0. */
    suspend fun isRoot(): Boolean

    /** Releases the session (and its root shell process) when it is not needed. */
    suspend fun close() {}

    companion object {
        const val DEFAULT_TIMEOUT_MS = 20_000L
    }
}

/**
 * One persistent `su` session. Commands are serialized; each one ends with a marker line that
 * carries its exit code, so output of several scripts never interleaves.
 */
class SuShell internal constructor(private val startProcess: () -> Process) : Shell {
    constructor() : this({ ProcessBuilder("su").redirectErrorStream(true).start() })
    private val mutex = Mutex()
    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private var reader: InputStreamReader? = null

    override suspend fun isRoot(): Boolean {
        val r = run("id -u", timeoutMs = 10_000L)
        return r.ok && r.output.trim() == "0"
    }

    override suspend fun run(script: String, timeoutMs: Long): ShellResult = mutex.withLock {
        withContext(Dispatchers.IO) {
            val done = withTimeoutOrNull(timeoutMs) { execute(script) }
            if (done != null) {
                done
            } else {
                // Command hung: drop the session so the next call starts clean.
                closeSession()
                ShellResult(EXIT_TIMEOUT, "")
            }
        }
    }

    override suspend fun close() {
        mutex.withLock {
            withContext(Dispatchers.IO) { closeSession() }
        }
    }

    private suspend fun execute(script: String): ShellResult {
        val w = ensureSession() ?: return ShellResult(EXIT_NO_ROOT, "")
        val marker = "__PP_END_" + UUID.randomUUID().toString().replace("-", "") + "__"
        try {
            w.write("{\n$script\n}\necho \"$marker\$?\"\n")
            w.flush()
        } catch (e: java.io.IOException) {
            closeSession()
            return ShellResult(EXIT_NO_ROOT, "")
        }
        val r = reader ?: return ShellResult(EXIT_NO_ROOT, "")
        val buf = StringBuilder()
        val chunk = CharArray(4096)
        while (true) {
            while (r.ready()) {
                val n = r.read(chunk)
                if (n < 0) {
                    closeSession()
                    return ShellResult(EXIT_NO_ROOT, buf.toString())
                }
                buf.append(chunk, 0, n)
            }
            val at = buf.indexOf(marker)
            if (at >= 0) {
                val end = buf.indexOf("\n", at + marker.length)
                if (end >= 0) {
                    val code = buf.substring(at + marker.length, end).trim().toIntOrNull() ?: EXIT_NO_ROOT
                    return ShellResult(code, buf.substring(0, at).trimEnd('\n'))
                }
            }
            delay(15)
        }
    }

    private fun ensureSession(): BufferedWriter? {
        val alive = process?.isAlive == true
        if (alive) return writer
        closeSession()
        return try {
            val p = startProcess()
            process = p
            reader = InputStreamReader(p.inputStream)
            writer = BufferedWriter(OutputStreamWriter(p.outputStream))
            writer
        } catch (e: java.io.IOException) {
            null
        }
    }

    private fun closeSession() {
        // Ask the shell to leave, then make sure the su process itself is gone.
        // A timeout used to leave the old session to be reaped lazily; with
        // force-kill, repeated probes cannot accumulate root shell processes.
        runCatching { writer?.write("exit\n") }
        runCatching { writer?.flush() }
        runCatching { writer?.close() }
        runCatching { reader?.close() }
        runCatching { process?.destroy() }
        runCatching { process?.destroyForcibly() }
        process = null
        writer = null
        reader = null
    }

    companion object {
        const val EXIT_NO_ROOT = 127
        const val EXIT_TIMEOUT = 124
    }
}
