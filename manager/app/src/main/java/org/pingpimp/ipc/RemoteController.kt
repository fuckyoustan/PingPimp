package org.pingpimp.ipc

import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.pingpimp.tweaks.AppRule
import org.pingpimp.tweaks.LogStatus
import org.pingpimp.tweaks.SettingsStore

data class RemoteStatus(
    val ready: Boolean = false,
    val online: Boolean = false,
    val score: Int = 0,
    val active: Boolean = false,
    val pending: Boolean = false,
    val failed: Boolean = false,
    val skipped: Boolean = false,
    val offerImport: Boolean = false,
)

class RemoteController(
    private val store: SettingsStore,
    private val send: suspend (String, JSONObject, Long) -> JSONObject,
) {
    private val lock = Mutex()
    private val state = MutableStateFlow(RemoteStatus())
    val status = state.asStateFlow()
    private var seq = -1L
    private var recent = emptyList<String>()
    private var lastFailed = emptySet<String>()
    private var lastSkipped = emptySet<String>()
    private var lastRefreshError: String? = null

    suspend fun disconnect() = lock.withLock { state.value = RemoteStatus() }

    suspend fun refresh(): Boolean = lock.withLock {
        state.value = RemoteStatus()
        seq = -1L
        try {
            var snapshot = send("status", JSONObject(), 10_000L)
            if (!store.acknowledged) {
                val originals = store.originals()
                if (originals.length() != 0) {
                    snapshot = send("import", JSONObject().put("originals", originals), 30_000L)
                    if (!snapshot.optBoolean("imported")) throw DaemonException("Backup not confirmed")
                    store.acknowledged = true
                }
            }
            accept(snapshot)
            lastRefreshError = null
            true
        } catch (e: IOException) {
            val message = e.message.orEmpty()
            val repeated = lastRefreshError == message
            lastRefreshError = message
            failure(e, repeated)
        }
    }

    private fun failure(e: IOException, repeated: Boolean = false): Boolean {
        state.value = state.value.copy(failed = true, pending = false)
        if (!repeated) store.log.add(e.message.orEmpty(), LogStatus.FAILED)
        return false
    }

    suspend fun event(body: JSONObject) = lock.withLock {
        if (state.value.ready && body.optLong("seq", -1) > seq) {
            try { accept(body) } catch (e: IOException) { failure(e) }
        }
    }

    private fun JSONArray?.featureIds(): Set<String> {
        if (this == null || length() == 0) return emptySet()
        return (0 until length()).mapTo(linkedSetOf()) { optString(it) }
    }

    private fun accept(body: JSONObject) {
        if (body.optBoolean("conflict")) throw DaemonException("Backup conflict")
        val settings = body.optJSONObject("settings") ?: throw DaemonException("Missing settings")
        seq = body.optLong("seq", -1)
        store.accept(settings)
        val score = body.optString("score").toIntOrNull()
        val active = body.optBoolean("active")
        val failed = body.optJSONArray("failed").featureIds()
        val skipped = body.optJSONArray("skipped").featureIds()
        val next = RemoteStatus(
            ready = true, online = active && score != null, score = score ?: 0, active = active,
            pending = active && failed.isEmpty() && skipped.isEmpty() &&
                body.optLong("applied") != body.optLong("revision"),
            failed = failed.isNotEmpty(), skipped = skipped.isNotEmpty(),
            offerImport = !body.optBoolean("configured") && store.preferences().length() > 0,
        )
        val logs = body.optJSONArray("logs") ?: JSONArray()
        val lines = (0 until logs.length()).map { logs.optString(it) }
        val overlap = (minOf(recent.size, lines.size) downTo 0).first { recent.takeLast(it) == lines.take(it) }
        lines.drop(overlap).forEach { store.log.add(it, LogStatus.INFO) }
        recent = lines
        if (next.failed && failed != lastFailed) store.log.add("Failed: ${JSONArray(failed)}", LogStatus.FAILED)
        if (next.skipped && skipped != lastSkipped) store.log.add("Skipped: ${JSONArray(skipped)}", LogStatus.SKIP)
        lastFailed = failed
        lastSkipped = skipped
        state.value = next
    }

    private suspend fun write(verb: String, data: JSONObject = JSONObject()): Boolean {
        if (!state.value.ready) return false
        state.value = state.value.copy(pending = true)
        return try {
            val deadline = if (verb == "restore" || verb == "uninstall") 125_000L else 60_000L
            accept(send(verb, data, deadline))
            true
        } catch (e: IOException) { failure(e) }
    }

    suspend fun update(set: JSONObject) = lock.withLock { write("config", JSONObject().put("set", set)) }
    suspend fun applyNow() = lock.withLock { write("apply") }
    suspend fun importPreferences() = lock.withLock {
        state.value.offerImport && write("config", JSONObject().put("set", store.preferences()))
    }

    suspend fun appRule(rule: AppRule, pkg: String, on: Boolean) = lock.withLock {
        val key = if (rule == AppRule.ISOLATE) "isolated" else "boosted"
        val old = store.config.value.apps(rule)
        val set = JSONObject().put(key, JSONArray(if (on) old + pkg else old - pkg))
        write("config", JSONObject().put("set", set))
    }

    suspend fun remove() = lock.withLock { write("restore") && write("uninstall") }

    suspend fun diagnostic(name: String, timeout: Long = if (name == "ipv6check") 40_000L else 15_000L): String? = withTimeoutOrNull(timeout) {
        try {
            send("diagnostic", JSONObject().put("name", name), timeout).optString("output")
        } catch (_: IOException) { null }
    }
}
