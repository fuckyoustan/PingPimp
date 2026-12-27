package org.pingpimp.root

/** The command line of the PingPimp Magisk module. Every argument is shell-quoted. */
class Daemon(private val shell: Shell) {

    suspend fun run(vararg args: String, timeoutMs: Long = Shell.DEFAULT_TIMEOUT_MS): ShellResult =
        shell.run((listOf(BINARY) + args.map(::quote)).joinToString(" "), timeoutMs)

    suspend fun installed(): Boolean = shell.run("[ -x $BINARY ]").ok

    private fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"

    companion object {
        const val BINARY = "/data/adb/modules/PingPimp/system/bin/PingPimp"
    }
}
