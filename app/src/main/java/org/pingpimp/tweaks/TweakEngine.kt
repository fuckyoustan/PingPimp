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
     * Restores the small set of values PingPimp can safely put back before uninstalling.
     * The caller stops the daemon and VPN first; this runs on the root shell and is
     * deliberately best-effort so a missing binary never blocks the uninstall itself.
     */
    suspend fun restoreForUninstall(): Boolean = lock.withLock {
        adaptive.reset()
        val interfaces = "rmnet0 rmnet1 net wcdma hspa lte ltea ppp0 pdpbr1 wlan0"
        val script = buildString {
            appendLine("if [ -d /data/vendor/wlan_logs ]; then")
            appendLine("  chmod 0770 /data/vendor/wlan_logs 2>/dev/null || true")
            appendLine("fi")
            appendLine("resetprop net.dns1 \"\" 2>/dev/null || true")
            appendLine("resetprop net.dns2 \"\" 2>/dev/null || true")
            for (iface in interfaces.split(' ')) {
                appendLine("resetprop net.$iface.dns1 \"\" 2>/dev/null || true")
                appendLine("resetprop net.$iface.dns2 \"\" 2>/dev/null || true")
            }
            appendLine("settings put global private_dns_mode off")
            appendLine("settings delete global private_dns_specifier")
        }
        val result = shell.run(script, timeoutMs = 60_000L)
        if (result.ok) log.add("Uninstall restore completed", LogStatus.SUCCESS)
        else log.add("Uninstall restore finished with warnings", LogStatus.INFO)
        result.ok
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
        lock.withLock {
            if (algo.isEmpty()) kernel.restoreTcpDefault() else kernel.setTcp(algo)
        }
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

    /**
     * Runs until cancelled. The tick is deliberately cheap: 15 s while the
     * screen is on, 60 s while it is off (the adaptive/health pass is already
     * skipped then), so an idle background service wakes the shell and radio
     * far less often without losing network-change detection.
     */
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
                    // cheap -C check every ~150 s re-installs what went missing.
                    if (tick % 10 == 0) lock.withLock { firewall.verifyIsolation(config.isolated) }
                }
                delay(if (interactive) TICK_MS else IDLE_TICK_MS)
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
        const val TICK_MS = 15_000L
        const val IDLE_TICK_MS = 60_000L
    }
}
