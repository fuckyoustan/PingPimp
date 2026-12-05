package org.pingpimp.root

import android.content.Context
import java.io.File

/**
 * Runs the Rust tweak binary shipped inside the APK
 * (`jniLibs/<abi>/libpingtweak.so`, extracted by the installer into
 * nativeLibraryDir, which is executable). One native process replaces each
 * `.sh` script: no shell forks, no awk/grep pipelines, parsing in Rust.
 *
 * A one-time `selftest` through the root shell guards devices where the
 * extracted binary cannot be executed (blocked exec, broken installer):
 * after a failure every call returns null and the callers transparently
 * fall back to the bundled shell scripts.
 */
class NativeTweak(private val context: Context, private val shell: Shell) {
    private enum class State { UNKNOWN, READY, UNAVAILABLE }

    @Volatile private var state = State.UNKNOWN
    @Volatile private var binPath: String? = null

    /** Resolves (and one-time self-tests) the binary; null = use scripts. */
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
     * Executes one native subcommand. Output contracts match the script each
     * command replaced, so existing parsers keep working. Returns null when
     * the binary is unavailable (caller falls back to the shell script).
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
