package org.pingpimp.root

data class ShellResult(val exitCode: Int, val output: String) {
    val ok get() = exitCode == 0
}

class Scripts(private val native: NativeTweak) {
    suspend fun run(command: String, vararg args: String, timeoutMs: Long = 20_000L): ShellResult =
        native.run(command, *args, timeoutMs = timeoutMs) ?: ShellResult(EXIT_NATIVE_UNAVAILABLE, "")

    companion object {
        const val EXIT_NATIVE_UNAVAILABLE = 127
    }
}
