package org.pingpimp.tweaks

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class LogStatus { SUCCESS, FAILED, SKIP, INFO }

data class LogLine(val time: String, val message: String, val status: LogStatus)

/** Activity log: the newest [CAPACITY] lines in memory, mirrored to a text file the user can export. */
class TweakLog(private val file: File) {
    private val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    private val _lines = MutableStateFlow<List<LogLine>>(emptyList())
    val lines: StateFlow<List<LogLine>> = _lines.asStateFlow()

    @Synchronized
    fun add(message: String, status: LogStatus = LogStatus.SUCCESS) {
        val line = LogLine(format.format(Date()), message, status)
        _lines.value = (_lines.value + line).takeLast(CAPACITY)
        runCatching {
            if (file.length() > MAX_FILE_BYTES) file.writeText("")
            file.appendText("[${line.time}] $message | ${status.name}\n")
        }
    }

    @Synchronized
    fun clear() {
        _lines.value = emptyList()
        runCatching { file.writeText("") }
    }

    fun exportText(): String = runCatching { file.readText() }.getOrDefault("")

    private companion object {
        const val CAPACITY = 300
        const val MAX_FILE_BYTES = 512 * 1024L
    }
}
