package org.pingpimp.root

import android.content.Context

/** Runs the small root snippets bundled in `assets/sh`, passing arguments as positional parameters. */
class Scripts(private val context: Context, private val shell: Shell) {
    private val cache = HashMap<String, String>()

    suspend fun run(name: String, vararg args: String, timeoutMs: Long = Shell.DEFAULT_TIMEOUT_MS): ShellResult {
        val body = synchronized(cache) {
            cache.getOrPut(name) {
                context.assets.open("sh/$name").bufferedReader().use { it.readText() }
            }
        }
        val quoted = args.joinToString(" ") { "'" + it.replace("'", "'\\''") + "'" }
        return shell.run("set -- $quoted\n$body", timeoutMs)
    }
}
