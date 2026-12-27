package org.pingpimp.tweaks

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class LogStatus { SUCCESS, FAILED, SKIP, INFO }

/**
 * Activity log persisted to disk. The UI never renders it live, so keeping a
 * second copy of every line in a StateFlow only wasted RAM and allocations on
 * a daemon that can run all day. Save/Share read the file directly.
 */
class TweakLog(private val file: File) {
    private val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    @Synchronized
    fun add(message: String, status: LogStatus = LogStatus.SUCCESS) {
        val time = format.format(Date())
        runCatching {
            if (file.length() > MAX_FILE_BYTES) file.writeText("")
            file.appendText("[$time] $message | ${status.name}\n")
        }
    }

    /** Last log read from the daemon: `epochSeconds|status|message` lines. */
    @Volatile var daemon: String = ""

    @Synchronized
    fun exportText(): String {
        val remote = daemon.lineSequence().filter { it.isNotBlank() }.joinToString("") { line ->
            val parts = line.split('|', limit = 3)
            val time = parts[0].toLongOrNull()
            if (parts.size < 3 || time == null) "$line\n" else "[${format.format(Date(time * 1000))}] ${parts[2]} | ${parts[1]}\n"
        }
        return runCatching { file.readText() }.getOrDefault("") + remote
    }

    private companion object {
        const val MAX_FILE_BYTES = 128 * 1024L
    }
}
