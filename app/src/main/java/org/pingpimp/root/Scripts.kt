package org.pingpimp.root

/**
 * The tweak command bridge: every tweak runs inside the Rust binary
 * (`jniLibs/<abi>/libpingtweak.so`, extracted by the installer into
 * nativeLibraryDir, which is executable) through the persistent root shell
 * session. One native process per command: no script forks, no awk/grep
 * pipelines, parsing in Rust.
 *
 * There is no shell-script fallback anymore: the .sh files that used to be
 * bundled in assets/sh are gone, and a device where the binary cannot run
 * simply gets a failed command (exit 127) that the log surfaces like any
 * other refusal.
 */
class Scripts(private val native: NativeTweak) {

    suspend fun run(command: String, vararg args: String, timeoutMs: Long = Shell.DEFAULT_TIMEOUT_MS): ShellResult =
        native.run(command, *args, timeoutMs = timeoutMs) ?: ShellResult(EXIT_NATIVE_UNAVAILABLE, "")

    private companion object {
        /** Command not found, in shell exit-code language: the binary is unusable. */
        const val EXIT_NATIVE_UNAVAILABLE = 127
    }
}
