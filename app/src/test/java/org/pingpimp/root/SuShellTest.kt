package org.pingpimp.root

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class SuShellTest {
    private fun shellUsing(process: () -> Process): SuShell {
        val constructor = SuShell::class.java.declaredConstructors.single { it.parameterCount == 1 }
        constructor.isAccessible = true
        return constructor.newInstance(process) as SuShell
    }

    @Test fun waitsForCompleteMarkerExitCodeAcrossReads() = runBlocking {
        val shell = shellUsing { ChunkedProcess() }
        try {
            assertEquals(ShellResult(0, "hello"), shell.run("echo hello", 2_000L))
        } finally { shell.close() }
    }

    private class ChunkedProcess : Process() {
        private val input = PipedInputStream()
        private val output = PipedOutputStream(input)
        private var alive = true
        private val writer = object : ByteArrayOutputStream() {
            override fun flush() {
                val marker = Regex("__PP_END_[a-f0-9]+__").find(toString())?.value ?: return
                reset()
                thread(isDaemon = true) {
                    runCatching {
                        output.write("hello\n$marker".toByteArray())
                        output.flush()
                        Thread.sleep(100)
                        output.write("0\n".toByteArray())
                        output.flush()
                    }
                }
            }
        }
        override fun getOutputStream(): OutputStream = writer
        override fun getInputStream(): InputStream = input
        override fun getErrorStream(): InputStream = InputStream.nullInputStream()
        override fun waitFor(): Int = 0
        override fun exitValue(): Int = if (alive) throw IllegalThreadStateException() else 0
        override fun isAlive() = alive
        override fun destroy() { alive = false; output.close() }
        override fun destroyForcibly(): Process { destroy(); return this }
    }
}
