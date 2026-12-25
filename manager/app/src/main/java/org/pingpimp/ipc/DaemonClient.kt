package org.pingpimp.ipc

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.pingpimp.BuildConfig
import org.pingpimp.root.ShellResult

class DaemonException(message: String, val exit: Int = 127) : IOException(message)
data class Evt(val type: String, val body: JSONObject)
internal data class Response(val id: Long, val exit: Int, val body: JSONObject)

internal object Protocol {
    private fun fields(line: String, tag: String, size: Int): List<String> =
        line.split(' ', limit = size).takeIf { it.size == size && it.first() == tag }
            ?: throw DaemonException("Invalid $tag frame")

    private fun json(s: String) = try { JSONObject(s) } catch (_: JSONException) {
        throw DaemonException("Invalid daemon JSON")
    }

    fun hello(line: String): JSONObject {
        val f = fields(line, "HELLO", 4)
        if ((f[1].toIntOrNull() ?: 0) < 2 || f[2].isBlank()) throw DaemonException("Incompatible daemon")
        return json(f[3])
    }

    fun request(id: Long, cmd: String, args: JSONObject): String {
        require(cmd.matches(Regex("[a-z0-9-]+")))
        return "REQ $id $cmd $args\n"
    }

    fun response(line: String): Response {
        val f = fields(line, "RES", 4)
        return Response(f[1].toLongOrNull() ?: throw DaemonException("Invalid ID"),
            f[2].toIntOrNull() ?: throw DaemonException("Invalid exit"), json(f[3]))
    }

    fun event(line: String) = fields(line, "EVT", 3).let { Evt(it[1], json(it[2])) }
}

fun interface DaemonTransport {
    val sessionId: Any? get() = this
    suspend fun execute(cmd: String, args: List<String>, timeoutMs: Long): ShellResult
}

class DaemonClient(private val path: File) : DaemonTransport {
    private class Session(val socket: LocalSocket, val caps: JSONObject) {
        @Volatile var pending: Pair<Long, CompletableDeferred<Response>>? = null
    }

    private val active = MutableStateFlow<Session?>(null)
    override val sessionId: Any? get() = active.value?.caps
    private val updates = MutableSharedFlow<Evt>(extraBufferCapacity = 8)
    val events = updates.asSharedFlow()
    val connected = active.map { it != null }
    private val ids = AtomicLong()
    private val commands = Mutex()

    init {
        thread(name = "pingpimp-ipc", isDaemon = true) {
            while (true) {
                try {
                    path.delete()
                    LocalSocket().use { owner ->
                        owner.bind(LocalSocketAddress(path.absolutePath, LocalSocketAddress.Namespace.FILESYSTEM))
                        val listener = LocalServerSocket(owner.fileDescriptor)
                        while (true) {
                            val peer = listener.accept()
                            try { peer.use { receive(it) } } catch (_: IOException) { /* Peer disconnected. */ }
                        }
                    }
                } catch (e: IOException) {
                    android.util.Log.w("PingPimp", "Cannot listen for pingtweakd", e)
                    Thread.sleep(5000)
                }
            }
        }
    }

    private fun receive(peer: LocalSocket) {
        if (peer.peerCredentials.uid != 0) return
        peer.soTimeout = 10_000
        val input = peer.inputStream.bufferedReader()
        fun read() = input.readLine() ?: throw DaemonException("Daemon disconnected")
        peer.outputStream.write("HELLO 2 ${BuildConfig.VERSION_NAME} {}\n".toByteArray())
        val session = Session(peer, Protocol.hello(read()))
        peer.soTimeout = 0
        active.value = session
        try {
            while (true) {
                val line = read()
                if (line.startsWith("EVT ")) updates.tryEmit(Protocol.event(line))
                else {
                    val reply = Protocol.response(line)
                    session.pending?.takeIf { it.first == reply.id }?.second?.complete(reply)
                }
            }
        } finally {
            active.value = null
            session.pending?.second?.completeExceptionally(DaemonException("Daemon disconnected"))
        }
    }

    suspend fun awaitDaemon(timeoutMs: Long): JSONObject = withTimeoutOrNull(timeoutMs) {
        active.filterNotNull().first().caps
    } ?: throw DaemonException("Daemon unavailable")

    suspend fun request(cmd: String, args: JSONObject = JSONObject(), timeoutMs: Long = 20_000L): JSONObject =
        commands.withLock {
            val session = active.value ?: throw DaemonException("Daemon unavailable")
            val id = ids.incrementAndGet()
            val bytes = Protocol.request(id, cmd, args).toByteArray()
            if (bytes.size > 65536) throw DaemonException("Request too large", 64)
            val reply = CompletableDeferred<Response>()
            session.pending = id to reply
            try {
                val result = withTimeoutOrNull(timeoutMs) {
                    withContext(Dispatchers.IO) { session.socket.outputStream.write(bytes) }
                    reply.await()
                } ?: throw DaemonException("Daemon timed out", 124)
                if (result.exit != 0) throw DaemonException(result.body.optString("output"), result.exit)
                result.body
            } catch (e: DaemonException) {
                if (e.exit == 124) runCatching { session.socket.close() }
                throw e
            } catch (e: IOException) {
                runCatching { session.socket.close() }
                throw DaemonException(e.message.orEmpty())
            } finally {
                session.pending = null
            }
        }

    override suspend fun execute(cmd: String, args: List<String>, timeoutMs: Long): ShellResult = try {
        val response = request(cmd, JSONObject().put("args", JSONArray(args)), timeoutMs)
        ShellResult(0, response.optString("output"))
    } catch (e: DaemonException) {
        ShellResult(e.exit, e.message.orEmpty())
    }
}
