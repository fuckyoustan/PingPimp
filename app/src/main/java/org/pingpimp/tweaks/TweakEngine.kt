package org.pingpimp.tweaks

import android.content.Context
import android.os.PowerManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.pingpimp.root.Scripts
import org.pingpimp.root.Shell

/** Owns every tweak: applies saved configuration, handles user changes, and runs the background loop. */
class TweakEngine(
    private val context: Context,
    private val shell: Shell,
    private val scripts: Scripts,
    val store: SettingsStore,
    val log: TweakLog,
) {
    private val probe = NetworkProbe(shell, scripts, store)
    private val kernel = KernelTuner(shell, scripts, store, log)
    private val firewall = AppFirewall(context, shell, log)
    private val dns = DnsController(shell, probe, log, store)
    private val adaptive = AdaptiveEngine(context, shell, probe, kernel, firewall, log, store)
    private val lock = Mutex()

    val status = adaptive.status
    val config get() = store.config.value

    suspend fun availableTcp(): List<String> = kernel.availableTcp()
    suspend fun currentTcp(): String = kernel.currentTcp()
    suspend fun hasRoot(): Boolean = shell.isRoot()
    suspend fun awaitRootShell(): Boolean = shell.run("true", timeoutMs = 10_000L).ok

    /**
     * Restores tweaks before uninstall. Call only after the daemon has stopped and root is verified.
     * Exact originals are used where PingPimp saved them; other settings use inverse routines and
     * cannot promise to reproduce prior user/vendor state. Returns false on known required failures.
     */
    suspend fun restoreForUninstall(): Boolean = lock.withLock {
        var ok = true
        val c = config
        adaptive.reset()

        // Sysctl preset values have a persistent vendor snapshot; Default restores it when available.
        kernel.applyPreset(Preset.DEFAULT)

        // Use a saved TCP choice if available, else the conservative common kernel default.
        // Do not touch TCP if neither the manual control nor Smart Auto ever selected it.
        if (c.tcpAlgo.isNotEmpty() || store.runtime("tcp_original") != null) {
            val tcpTarget = store.runtime("tcp_original") ?: "cubic"
            if (kernel.setTcp(tcpTarget) == null) ok = false
        }

        // DNS has no original-state snapshot. Only run its existing inverse when PingPimp
        // configured a non-default host; it cannot reproduce custom DNS chosen beforehand.
        if (c.dnsManual != TweakConfig.DNS_DEFAULT || c.dnsWifi != TweakConfig.DNS_DEFAULT || c.dnsMobile != TweakConfig.DNS_DEFAULT) {
            if (!dns.restoreOriginal()) ok = false
        }

        suspend fun restoreStep(block: suspend () -> Boolean) {
            val before = log.lines.value.size
            try {
                if (!block()) ok = false
            } catch (_: Exception) {
                ok = false
            }
            if (log.lines.value.drop(before).any { it.status == LogStatus.FAILED }) ok = false
        }
        for (toggle in Toggle.entries) {
            if (!c.isOn(toggle)) continue
            restoreStep {
                when (toggle) {
                    Toggle.NET_STATE -> { kernel.setNetworkStateDisabled(false); true }
                    Toggle.DATA_SAVER -> { kernel.setDataSaver(false); true }
                    Toggle.IPV6_OFF -> scripts.run("ipv6.sh", "on", "live", timeoutMs = 40_000L).ok
                    Toggle.NIC_OFFLOAD_OFF -> { kernel.setNicOffloadOff(false); true }
                    Toggle.IRQ_AFFINITY -> { kernel.setIrqAffinity(false); true }
                    Toggle.KSOFT_BOOST -> { kernel.setKsoftBoost(false); true }
                    Toggle.WIFI_LOW_JITTER -> { kernel.setWifiLowJitter(false); true }
                    Toggle.CONNTRACK -> { kernel.setConntrack(false); true }
                    Toggle.TRAFFIC_CONTROL -> { kernel.clearTrafficControl(); true }
                }
            }
        }
        // Remove configured UID rules. Uninstalled packages may no longer map to UIDs, so the
        // firewall's package-based cleanup can only do its best for those entries.
        for (pkg in c.isolated) runCatching { firewall.restore(pkg) }.onFailure { ok = false }
        for (pkg in c.boosted) runCatching { firewall.removeBoost(pkg) }.onFailure { ok = false }

        // These are not snapshotted per interface. Apply conservative inverse routines; dynamic
        // interfaces and driver behavior mean the original MTU/queue/steering/offload is unknown.
        runCatching { kernel.clearTrafficControl() }.onFailure { ok = false }
        runCatching { kernel.setNicOffloadOff(false) }.onFailure { ok = false }
        runCatching { kernel.setIrqAffinity(false) }.onFailure { ok = false }
        runCatching { kernel.setKsoftBoost(false) }.onFailure { ok = false }
        runCatching { kernel.prioritizeRadioDaemons(false) }.onFailure { ok = false }
        runCatching { scripts.run("wifips.sh", "on") }.onFailure { ok = false }
        if (c.isOn(Toggle.DATA_SAVER)) {
            val policy = store.runtime("saver_original_policy")
            if (policy !in setOf("0", "1")) ok = false
        }
        // IPv6/APN restoration already runs above only when that tweak was enabled.
        runCatching {
            val result = shell.run("for n in /sys/class/net/*; do [ -e \"\$n/mtu\" ] || continue; i=\${n##*/}; case \"\$i\" in lo|v4-*|dummy*|ifb*) continue ;; esac; ip link set dev \"\$i\" mtu 1500 2>/dev/null && echo OK_MTU; ip link set dev \"\$i\" txqueuelen 1000 2>/dev/null && echo OK_TXQ; done")
            if (!result.ok || result.output.isBlank() || result.output.lineSequence().any { it.startsWith("OK_") }.not()) ok = false
        }.onFailure { ok = false }
        runCatching {
            val result = scripts.run("hwtweak.sh", "restore")
            val failed = result.output.lineSequence().firstOrNull { it.startsWith("RESTORE_FAILED ") }
                ?.substringAfter(' ')?.toIntOrNull() ?: 1
            if (!result.ok || failed > 0) ok = false
        }.onFailure { ok = false }

        store.update { it.copy(
            preset = Preset.DEFAULT, autoMode = false, tcpAlgo = "", dnsManual = TweakConfig.DNS_DEFAULT,
            dnsWifi = TweakConfig.DNS_DEFAULT, dnsMobile = TweakConfig.DNS_DEFAULT,
            toggles = emptyMap(), isolated = emptySet(), boosted = emptySet(), runInBackground = false,
        ) }
        log.add(if (ok) "Uninstall restore completed (some originals are not snapshotted)" else "Uninstall restore incomplete", if (ok) LogStatus.SUCCESS else LogStatus.FAILED)
        ok
    }

    /** Applies the saved configuration. [boot] switches IPv6 to its sysctl-only path. */
    suspend fun applyConfig(boot: Boolean) = lock.withLock {
        val c = config
        kernel.applyPreset(c.preset)
        if (c.isOn(Toggle.IPV6_OFF)) kernel.setIpv6Disabled(true, boot)
        if (c.isOn(Toggle.NET_STATE)) kernel.setNetworkStateDisabled(true)
        if (c.isOn(Toggle.DATA_SAVER)) kernel.setDataSaver(true)
        if (c.isOn(Toggle.NIC_OFFLOAD_OFF)) kernel.setNicOffloadOff(true)
        if (c.isOn(Toggle.IRQ_AFFINITY)) kernel.setIrqAffinity(true)
        if (c.isOn(Toggle.KSOFT_BOOST)) kernel.setKsoftBoost(true)
        if (c.isOn(Toggle.WIFI_LOW_JITTER)) kernel.setWifiLowJitter(true)
        if (c.isOn(Toggle.CONNTRACK)) kernel.setConntrack(true)
        if (c.tcpAlgo.isNotEmpty()) kernel.setTcp(c.tcpAlgo)
        firewall.isolateAll(c.isolated)
    }

    /** Waits for netd and an interface so the first tweak pass does not race the radio stack. */
    private suspend fun settle() {
        val first = store.firstRun
        val deadline = (if (first) 45 else 60) * 1000L
        var waited = 0L
        while (waited < deadline) {
            val line = scripts.run("settle.sh").output.lineSequence().firstOrNull { it.startsWith("netd=") }.orEmpty()
            val netd = line.contains("netd=running")
            val iface = line.contains("iface=1")
            val route = line.contains("route=1")
            if (netd && iface && (!first || route)) break
            delay(2000)
            waited += 2000
        }
        if (first) delay(5000)
    }

    suspend fun boot() {
        log.add("Boot: waiting for network stack", LogStatus.INFO)
        settle()
        kernel.reportBinaryAvailability()
        applyConfig(boot = true)
        lock.withLock { kernel.bootMisc() }
        if (config.autoMode) dns.sync(config) else dns.apply(config.dnsManual)
        probe.refreshOperator()
        store.firstRun = false
        log.add("Boot sequence finished")
    }

    suspend fun setPreset(preset: Preset) {
        store.update { it.copy(preset = preset) }
        lock.withLock { kernel.applyPreset(preset) }
    }

    suspend fun setToggle(toggle: Toggle, on: Boolean) {
        store.update { it.copy(toggles = it.toggles + (toggle to on)) }
        lock.withLock {
            when (toggle) {
                Toggle.NET_STATE -> kernel.setNetworkStateDisabled(on)
                Toggle.DATA_SAVER -> kernel.setDataSaver(on)
                Toggle.IPV6_OFF -> kernel.setIpv6Disabled(on, boot = false)
                Toggle.NIC_OFFLOAD_OFF -> kernel.setNicOffloadOff(on)
                Toggle.IRQ_AFFINITY -> kernel.setIrqAffinity(on)
                Toggle.KSOFT_BOOST -> kernel.setKsoftBoost(on)
                Toggle.WIFI_LOW_JITTER -> kernel.setWifiLowJitter(on)
                Toggle.CONNTRACK -> kernel.setConntrack(on)
                Toggle.TRAFFIC_CONTROL -> if (on) kernel.initTrafficControl("default") else kernel.clearTrafficControl()
            }
        }
    }

    suspend fun setTcp(algo: String) {
        store.update { it.copy(tcpAlgo = algo) }
        if (algo.isNotEmpty()) lock.withLock { kernel.setTcp(algo) }
    }

    suspend fun setAutoMode(on: Boolean) {
        store.update { it.copy(autoMode = on) }
        if (!on && adaptive.activity != null) {
            adaptive.reset()
            applyConfig(boot = false)
        }
        dns.sync(config)
    }

    suspend fun setDns(manual: String? = null, wifi: String? = null, mobile: String? = null) {
        store.update {
            it.copy(
                dnsManual = manual ?: it.dnsManual,
                dnsWifi = wifi ?: it.dnsWifi,
                dnsMobile = mobile ?: it.dnsMobile,
            )
        }
        dns.sync(config)
    }

    suspend fun setAppRule(rule: AppRule, pkg: String, on: Boolean) {
        store.update {
            when (rule) {
                AppRule.ISOLATE -> it.copy(isolated = if (on) it.isolated + pkg else it.isolated - pkg)
                AppRule.BOOST -> it.copy(boosted = if (on) it.boosted + pkg else it.boosted - pkg)
            }
        }
        lock.withLock {
            when (rule) {
                AppRule.ISOLATE -> if (on) firewall.isolate(pkg) else firewall.restore(pkg)
                AppRule.BOOST -> if (on) firewall.applyBoost(setOf(pkg)) else firewall.removeBoost(pkg)
            }
        }
    }

    /** Runs until cancelled: a 10 s tick that reacts to network changes and runs the adaptive engine. */
    suspend fun runDaemon() {
        val power = context.getSystemService(PowerManager::class.java)
        var last = NetSnapshot.EMPTY
        var tick = 0
        var changePending = false
        log.add("Daemon started", LogStatus.INFO)
        try {
            while (true) {
                val snap = probe.snapshot()
                val interactive = power?.isInteractive != false
                if (snap != last) {
                    changePending = last != NetSnapshot.EMPTY
                    last = snap
                } else if (changePending) {
                    changePending = false
                    onNetworkChanged(snap)
                }
                tick++
                if (interactive) {
                    if (tick % 3 == 0) {
                        // Measurement runs OUTSIDE the engine lock so a ping never
                        // blocks user toggles (and vice versa); only the tweak
                        // application below takes the lock.
                        adaptive.measureHealth()
                        lock.withLock { adaptive.adapt(config, snap.vpn, snap.ap) }
                    }
                    if (config.autoMode) lock.withLock { adaptive.detect() }
                    // Rules can vanish (netd/iptables flush on some ROMs): a
                    // cheap -C check every ~100 s re-installs what went missing.
                    if (tick % 10 == 0) lock.withLock { firewall.verifyIsolation(config.isolated) }
                }
                delay(TICK_MS)
            }
        } catch (e: CancellationException) {
            log.add("Daemon stopped", LogStatus.INFO)
            throw e
        }
    }

    private suspend fun onNetworkChanged(snap: NetSnapshot) {
        log.add("Network change: ${snap.interfaces.trim()}", LogStatus.INFO)
        delay(3000)
        probe.refreshOperator()
        dns.sync(config)
        lock.withLock { adaptive.adapt(config, snap.vpn, snap.ap) }
    }

    private companion object {
        const val TICK_MS = 10_000L
    }
}
