package org.pingpimp.root

import android.content.Context

/**
 * Runs the tweak scripts bundled in `assets/sh`, passing arguments as
 * positional parameters.
 *
 * When the Rust binary ([NativeTweak]) is available, the command executes
 * natively instead - one process, zero shell forks, same output contract -
 * and the script only serves as the fallback path for devices where the
 * binary cannot run.
 */
class Scripts(
    private val context: Context,
    private val shell: Shell,
    private val native: NativeTweak? = null,
) {
    private val cache = HashMap<String, String>()

    suspend fun run(name: String, vararg args: String, timeoutMs: Long = Shell.DEFAULT_TIMEOUT_MS): ShellResult {
        nativeCommandOf(name)?.let { cmd ->
            native?.run(cmd, *args, timeoutMs = timeoutMs)?.let { return it }
        }
        val body = synchronized(cache) {
            cache.getOrPut(name) {
                context.assets.open("sh/$name").bufferedReader().use { it.readText() }
            }
        }
        val quoted = args.joinToString(" ") { "'" + it.replace("'", "'\\''") + "'" }
        return shell.run("set -- $quoted\n$body", timeoutMs)
    }

    /** `nic.sh` -> `nic`; commands whose Rust name differs from the file. */
    private fun nativeCommandOf(name: String): String? = when (name) {
        "qdisc.sh" -> "qdisc"
        "ipv6.sh" -> "ipv6"
        "fg.sh" -> "fg"
        "nic.sh" -> "nic"
        "ksoft.sh" -> "ksoft"
        "rt_priority.sh" -> "rtboost"
        "tc.sh" -> "tc"
        "settle.sh" -> "settle"
        "irq.sh" -> "irq"
        "snapshot.sh" -> "snapshot"
        "wifips.sh" -> "wifips"
        "tclear.sh" -> "tclear"
        "hwtweak.sh" -> "hwtweak"
        "boot_misc.sh" -> "bootmisc"
        else -> null
    }
}
