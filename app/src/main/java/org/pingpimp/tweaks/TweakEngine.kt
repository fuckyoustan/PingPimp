package org.pingpimp.tweaks

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.pingpimp.root.Daemon
import org.pingpimp.root.Shell

/** Remote control of the PingPimp daemon. The app applies no tweak itself. */
class TweakEngine(
    private val context: Context,
    private val shell: Shell,
    val store: SettingsStore,
    val log: TweakLog,
) {
    private val daemon = Daemon(shell)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Mutex()
    private var poll: Job? = null

    private val _status = MutableStateFlow(EngineStatus())
    val status: StateFlow<EngineStatus> = _status.asStateFlow()

    val config get() = store.config.value

    suspend fun hasRoot(): Boolean = shell.isRoot()
    suspend fun awaitRootShell(): Boolean = shell.run("true", timeoutMs = 10_000L).ok
    suspend fun moduleInstalled(): Boolean = daemon.installed()

    suspend fun availableTcp(): List<String> =
        shell.run("cat /proc/sys/net/ipv4/tcp_available_congestion_control").output
            .trim().split(Regex("\\s+")).filter { it.isNotEmpty() }

    /** Polls the daemon while the UI is visible. */
    fun setHostVisible(visible: Boolean) {
        poll?.cancel()
        poll = if (!visible) {
            null
        } else {
            scope.launch {
                while (isActive) {
                    refresh()
                    delay(POLL_MS)
                }
            }
        }
    }

    /**
     * Call once root is granted. Hands the old app-side tweak engine's original values
     * (and, on a fresh module, its settings) to the daemon, then follows the daemon.
     */
    suspend fun connect(): Boolean {
        if (!daemon.installed()) {
            log.add("PingPimp module is not installed: flash the module ZIP and reboot", LogStatus.FAILED)
            return false
        }
        lock.withLock {
            if (store.runtime(MIGRATED) == null) {
                val state = read() ?: return false
                if (!importOriginals()) return false
                if (state.untouched && !daemon.run("set", *DaemonState.arguments(config).toTypedArray()).ok) return false
                store.putRuntime(MIGRATED, "1")
            }
        }
        refresh()
        return true
    }

    private suspend fun importOriginals(): Boolean {
        val keys = mapOf(
            "dns_original_mode" to "dns_original_mode",
            "dns_original_specifier" to "dns_original_specifier",
            "saver_original_policy" to "saver_original_policy",
            "saver_original_ingress" to "saver_original_ingress",
            "scan_always" to "wifi_scan_always_enabled",
            "wifi_verbose" to "wifi_verbose_logging_enabled",
            "netstats_enabled" to "netstats_enabled",
        )
        return keys.all { (old, new) ->
            val value = store.runtime(old) ?: return@all true
            daemon.run("import", new, value).ok
        }
    }

    private suspend fun read(): DaemonState? {
        val result = daemon.run("status")
        return if (result.ok) DaemonState.parse(result.output) else null
    }

    /** Pulls settings (the WebUI or CLI may have changed them), measurements and the daemon log. */
    suspend fun refresh(): Unit = lock.withLock {
        if (store.runtime(MIGRATED) == null) return@withLock
        val state = read() ?: return@withLock
        val next = state.config(config)
        if (next != config) store.update { next }
        _status.value = state.status()
        val remote = daemon.run("log")
        if (remote.ok) log.daemon = remote.output
        Unit
    }

    private suspend fun push(vararg pairs: Pair<String, String>): Unit = lock.withLock {
        val result = daemon.run("set", *pairs.flatMap { listOf(it.first, it.second) }.toTypedArray())
        if (!result.ok) log.add("Daemon refused ${pairs.joinToString { it.first }} (exit ${result.exitCode})", LogStatus.FAILED)
    }

    suspend fun setPreset(preset: Preset) {
        store.update { it.copy(preset = preset) }
        push("preset" to preset.id)
    }

    suspend fun setToggle(toggle: Toggle, on: Boolean) {
        store.update { it.copy(toggles = it.toggles + (toggle to on)) }
        push("t_${toggle.key}" to DaemonState.flag(on))
    }

    suspend fun setIpv6Mode(mode: Ipv6Mode) {
        store.update { it.copy(ipv6Mode = mode) }
        push("ipv6" to mode.id)
    }

    suspend fun setTcp(algo: String) {
        store.update { it.copy(tcpAlgo = algo) }
        push("tcp" to algo)
    }

    suspend fun setAutoMode(on: Boolean) {
        store.update { it.copy(autoMode = on) }
        if (on) sendCategories()
        push("auto" to DaemonState.flag(on))
    }

    suspend fun setDns(manual: String? = null, wifi: String? = null, mobile: String? = null) {
        store.update {
            it.copy(
                dnsManual = manual ?: it.dnsManual,
                dnsWifi = wifi ?: it.dnsWifi,
                dnsMobile = mobile ?: it.dnsMobile,
            )
        }
        push("dns_manual" to config.dnsManual, "dns_wifi" to config.dnsWifi, "dns_mobile" to config.dnsMobile)
    }

    suspend fun setAppRule(rule: AppRule, pkg: String, on: Boolean) {
        store.update {
            when (rule) {
                AppRule.ISOLATE -> it.copy(isolated = if (on) it.isolated + pkg else it.isolated - pkg)
                AppRule.BOOST -> it.copy(boosted = if (on) it.boosted + pkg else it.boosted - pkg)
            }
        }
        val key = if (rule == AppRule.ISOLATE) "isolated" else "boosted"
        push(key to config.apps(rule).joinToString(","))
    }

    suspend fun setAutoNotify(on: Boolean) {
        store.update { it.copy(autoNotify = on) }
        push("notify" to DaemonState.flag(on))
    }

    suspend fun setApplyOnBoot(on: Boolean) {
        store.update { it.copy(runInBackground = on) }
        push("boot_apply" to DaemonState.flag(on))
        // Turning it back on also ends a pause left by the last boot.
        if (on) daemon.run("apply")
    }

    /** Android knows app categories the daemon cannot read; Smart Auto uses them. */
    private suspend fun sendCategories() = withContext(Dispatchers.Default) {
        val classifier = AppClassifier(context)
        val packages = context.packageManager.getInstalledApplications(0)
        for (app in packages) {
            val preset = classifier.classify(app.packageName)
            if (preset != Preset.DEFAULT) daemon.run("import", "category", "${app.packageName}=${preset.id}")
        }
    }

    /** One read-only IPv6 diagnostic run. */
    suspend fun runIpv6Check(): Ipv6CheckResult =
        parseIpv6Check(daemon.run("ipv6check", timeoutMs = 90_000L).output)

    /** The daemon undoes every tweak and resets its settings. */
    suspend fun restoreForUninstall(): Boolean {
        if (!daemon.installed()) return true
        val ok = daemon.run("restore", timeoutMs = 120_000L).ok
        log.add("Uninstall restore", if (ok) LogStatus.SUCCESS else LogStatus.FAILED)
        return ok
    }

    /** Removes PingPimp through the package manager; the process normally dies before this returns. */
    suspend fun uninstallSelf(): Boolean {
        val pkg = context.packageName
        val result = shell.run("pm uninstall $pkg", timeoutMs = 60_000L)
        val output = result.output.lowercase()
        val ok = result.ok && !output.contains("failure") &&
            (output.contains("success") || output.isBlank())
        log.add(
            if (ok) "Uninstall requested for $pkg" else "Uninstall failed: ${result.output.trim().ifBlank { "pm returned ${result.exitCode}" }}",
            if (ok) LogStatus.SUCCESS else LogStatus.FAILED,
        )
        return ok
    }

    private companion object {
        const val MIGRATED = "daemon_migrated"
        const val POLL_MS = 5_000L
    }
}
