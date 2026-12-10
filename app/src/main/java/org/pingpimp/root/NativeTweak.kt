package org.pingpimp.root

import android.content.Context
import java.io.File

/**
 * Runs the Rust tweak binary shipped inside the APK
 * (`jniLibs/<abi>/libpingtweak.so`, extracted by the installer into
 * nativeLibraryDir, which is executable). One native process runs each
 * tweak command: no shell forks, no awk/grep pipelines, parsing in Rust.
 *
 * A one-time `selftest` through the root shell guards devices where the
 * extracted binary cannot be executed (blocked exec, broken installer):
 * after a failure every call returns null, and the caller reports the failed
 * command in the log. There is no script fallback anymore - the shell
 * scripts that used to cover this case are gone from the APK.
 */
class NativeTweak(private val context: Context, private val shell: Shell) {
    private enum class State { UNKNOWN, READY, UNAVAILABLE }

    @Volatile private var state = State.UNKNOWN
    @Volatile private var binPath: String? = null

    /** True when the binary passed its one-time selftest (and is cached ready). */
    suspend fun isAvailable(): Boolean = binary() != null

    /** Resolves (and one-time self-tests) the binary; null = unusable on this device. */
    private suspend fun binary(): String? {
        when (state) {
            State.READY -> return binPath
            State.UNAVAILABLE -> return null
            State.UNKNOWN -> Unit
        }
        val dir = runCatching { context.applicationInfo?.nativeLibraryDir }.getOrNull()
        val bin = if (dir.isNullOrBlank()) null else File(dir, BINARY_NAME)
        if (bin == null || !bin.isFile) {
            state = State.UNAVAILABLE
            return null
        }
        val path = bin.absolutePath
        val r = runCatching { shell.run(quote(path) + " selftest", timeoutMs = 8_000L) }.getOrNull()
        if (r != null && r.ok && r.output.lineSequence().any { it.startsWith("OK ") }) {
            binPath = path
            state = State.READY
            return path
        }
        state = State.UNAVAILABLE
        return null
    }

    /**
     * Executes one native subcommand. Output contracts match what the Kotlin
     * parsers expect ("RESULT <failed> <total>", "IF .../ROUTE ...", ...).
     * Returns null when the binary is unavailable; the caller logs the
     * failure - nothing falls back to a shell script.
     */
    suspend fun run(vararg args: String, timeoutMs: Long = Shell.DEFAULT_TIMEOUT_MS): ShellResult? {
        if (args.isEmpty()) return null
        val bin = binary() ?: return null
        val line = buildString {
            append(quote(bin))
            for (a in args) {
                append(' ')
                append(quote(a))
            }
        }
        return shell.run(line, timeoutMs)
    }

    private fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"

    private companion object {
        const val BINARY_NAME = "libpingtweak.so"
    }
}
