package org.pingpimp.tweaks

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.PowerManager
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.pingpimp.root.NativeTweak
import org.pingpimp.root.Scripts
import org.pingpimp.root.Shell

/** Owns every tweak: applies saved configuration, handles user changes, and runs the background loop. */
class TweakEngine(
    private val context: Context,
    private val shell: Shell,
    private val native: NativeTweak,
    private val scripts: Scripts,
    val store: SettingsStore,
    val log: TweakLog,
) {
    private val probe = NetworkProbe(scripts, store, native, context.packageName)
    private val kernel = KernelTuner(shell, scripts, store, log, native)
    private val firewall = AppFirewall(context, shell, log)
    private val dns = DnsController(shell, probe, log, store)
    private val adaptive = AdaptiveEngine(context, probe, kernel, firewall, log, store, native)
    private val lock = Mutex()

    /** Set by the activity: the heavy adaptive probes only run while its UI is visible. */
    @Volatile private var hostVisible = false

    /**
     * A visibility wake: [setHostVisible] pokes this when the app comes back
     * to the screen, and the daemon loop cuts its inter-tick sleep short so
     * the connection card, the Smart Auto notification and the profile all
     * refresh immediately instead of up to a minute later.
     */
    private val wake = Channel<Unit>(Channel.CONFLATED)

    fun setHostVisible(visible: Boolean) {
        hostVisible = visible
        if (visible) wake.trySend(Unit)
    }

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
        when (c.ipv6Mode) {
            Ipv6Mode.DISABLE -> kernel.setIpv6Disabled(true, boot)
            Ipv6Mode.OPTIMIZE -> kernel.setIpv6Optimize(true)
            Ipv6Mode.SYSTEM -> Unit
        }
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
            val line = scripts.run("settle").output.lineSequence().firstOrNull { it.startsWith("netd=") }.orEmpty()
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
                Toggle.NIC_OFFLOAD_OFF -> kernel.setNicOffloadOff(on)
                Toggle.IRQ_AFFINITY -> kernel.setIrqAffinity(on)
                Toggle.KSOFT_BOOST -> kernel.setKsoftBoost(on)
                Toggle.WIFI_LOW_JITTER -> kernel.setWifiLowJitter(on)
                Toggle.CONNTRACK -> kernel.setConntrack(on)
                // shapeNow applies the shaper AND records the engine's shaping
                // key. The old direct initTrafficControl call left the key
                // unset, so the next adapt pass tore the fresh qdisc down and
                // rebuilt it - a duplicate log line (and a dropped burst, on
                // kernels where shaping works) every time the toggle was
                // flipped on. It also picks the live profile's fq limits,
                // which the raw call never knew about.
                Toggle.TRAFFIC_CONTROL -> if (on) adaptive.shapeNow("default") else kernel.clearTrafficControl()
            }
        }
    }

    /**
     * The IPv6 picker: one call replaces the old Optimize/Disable toggle
     * pair. The two tweaks write the same sysctls in opposite directions, so
     * the old mode is undone before the new one applies - otherwise they
     * would fight over net.ipv6.conf.all.disable_ipv6.
     */
    suspend fun setIpv6Mode(mode: Ipv6Mode) {
        val old = config.ipv6Mode
        if (mode == old) return
        store.update { it.copy(ipv6Mode = mode) }
        lock.withLock {
            when (old) {
                Ipv6Mode.DISABLE -> kernel.setIpv6Disabled(false, boot = false)
                Ipv6Mode.OPTIMIZE -> kernel.setIpv6Optimize(false)
                Ipv6Mode.SYSTEM -> Unit
            }
            when (mode) {
                Ipv6Mode.DISABLE -> kernel.setIpv6Disabled(true, boot = false)
                Ipv6Mode.OPTIMIZE -> kernel.setIpv6Optimize(true)
                Ipv6Mode.SYSTEM -> Unit
            }
        }
    }

    /**
     * One IPv6 diagnostic run (the Rust port of the user's check.sh): kernel
     * support, public address, default gateway, live echo. Read-only, so it
     * runs without the engine lock; the shell session serializes it against
     * concurrent tweaks. The timeout covers two ping targets on the binary
     * fallback path (3 probes x 3 s each, twice).
     */
    suspend fun runIpv6Check(): Ipv6CheckResult {
        val out = scripts.run("ipv6check", timeoutMs = 90_000L).output
        return parseIpv6Check(out)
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
     * Runs until cancelled. The loop keeps network-change detection responsive
     * but scales its heavy probes with what is actually on screen:
     *
     * - UI visible: 15 s tick, adapt/health every 45 s.
     * - Screen on, UI in background (the common "using another app" case):
     *   30 s tick, adapt/health every 2 minutes. Smart Auto still samples the
     *   foreground app every 30 s, so presets keep switching.
     * - Calm backoff: after 4 ticks with no network change and no pending
     *   preset switch, the tick stretches to 30 s, then 60 s; any change resets it.
     * - Screen off: no periodic probes at all. The loop drops the root shell
     *   and sleeps until a network callback arrives, with a 5 minute safety
     *   snapshot in case a callback was missed.
     *
     * Before this, "screen on" was treated as "user is looking at PingPimp",
     * so a background daemon ran pings, dumpsys and shell probes every 45 s
     * while the phone was being used for something else, and the screen-off
     * path still woke the root shell every minute.
     */
    suspend fun runDaemon() {
        val power = context.getSystemService(PowerManager::class.java)
        val cm = context.getSystemService(ConnectivityManager::class.java)
        // Network callbacks let the screen-off daemon sleep without polling
        // the root shell; a conflated channel means a burst of events still
        // costs one probe.
        val signals = Channel<Unit>(Channel.CONFLATED)
        val callback = object : ConnectivityManager.NetworkCallback() {
            // Also wakes the screen-on sleep, so a network change is still
            // noticed at once while the calm backoff has stretched the tick.
            override fun onAvailable(network: Network) {
                signals.trySend(Unit)
                wake.trySend(Unit)
            }

            override fun onLost(network: Network) {
                signals.trySend(Unit)
                wake.trySend(Unit)
            }
        }
        runCatching { cm?.registerDefaultNetworkCallback(callback) }

        var last = NetSnapshot.EMPTY
        // Probe schedules are wall-clock, not tick counts, so stretching the
        // sleep below (calm backoff) never silently stretches a probe period.
        val startedAt = SystemClock.elapsedRealtime()
        var lastAdaptAt = startedAt
        var lastDetectAt = startedAt
        var lastIsolationAt = startedAt
        var calmTicks = 0
        var changePending = false
        var nextIdleProbe = 0L
        var adaptNow = false
        log.add("Daemon started", LogStatus.INFO)
        // Root Doze/standby exemption, best-effort, re-applied on every daemon
        // start because the runtime whitelist does not survive a reboot:
        // without it an idle phone freezes this daemon, OEM battery savers
        // kill it outright, and Android 12+ refuses the watchdog's background
        // foreground-service restart. One shell round-trip, same seam every
        // other framework tool call uses; a device where the command is
        // unsupported simply logs nothing and keeps running.
        runCatching {
            val r = shell.run("dumpsys deviceidle whitelist +${context.packageName}", timeoutMs = 8_000L)
            if (r.ok && !r.output.contains("error", ignoreCase = true)) {
                log.add("Doze exemption active", LogStatus.INFO)
            }
        }
        try {
            while (true) {
                val screenOn = power?.isInteractive != false
                if (!screenOn) {
                    // Screen off: hold no root shell and do no periodic probes.
                    // Wake for a network change or a rare safety snapshot so a
                    // missed callback cannot leave tuning stale forever.
                    if (last == NetSnapshot.EMPTY) {
                        last = probe.snapshot()
                        nextIdleProbe = SystemClock.elapsedRealtime() + IDLE_PROBE_MS
                    }
                    shell.close()
                    val signaled = withTimeoutOrNull(IDLE_TICK_MS) { signals.receive() } != null
                    val now = SystemClock.elapsedRealtime()
                    if (!signaled && now < nextIdleProbe) continue
                    nextIdleProbe = now + IDLE_PROBE_MS
                    val snap = probe.snapshot()
                    if (snap != last) {
                        last = snap
                        onNetworkChanged(snap)
                    }
                    continue
                }

                val visible = hostVisible
                nextIdleProbe = SystemClock.elapsedRealtime() + IDLE_PROBE_MS
                val snap = probe.snapshot()
                if (snap != last) {
                    changePending = last != NetSnapshot.EMPTY
                    last = snap
                } else if (changePending) {
                    changePending = false
                    onNetworkChanged(snap)
                }
                val nowMs = SystemClock.elapsedRealtime()
                val adaptPeriod = if (visible) 45_000L else 120_000L
                if (adaptNow || due(nowMs, lastAdaptAt, adaptPeriod)) {
                    lastAdaptAt = nowMs
                    // Measurement runs OUTSIDE the engine lock so a ping never
                    // blocks user toggles (and vice versa); only the tweak
                    // application below takes the lock.
                    adaptive.measureHealth()
                    lock.withLock { adaptive.adapt(config, snap.vpn, snap.ap) }
                }
                // Foreground detection shells out to dumpsys, the single
                // heaviest probe in the loop: every 30 s is plenty for
                // Smart Auto and halves those process/memory spikes. The
                // throughput counter read beside it is one cheap sysfs pass,
                // so it samples every tick: the bulk-transfer window needs
                // that resolution or a burst averages away between samples.
                if (config.autoMode) {
                    lock.withLock { adaptive.sampleThroughput() }
                    if (adaptNow || due(nowMs, lastDetectAt, DETECT_PERIOD_MS)) {
                        lastDetectAt = nowMs
                        lock.withLock { adaptive.detect() }
                    }
                }
                // Rules can vanish (netd/iptables flush on some ROMs): a
                // cheap -C check every ~150 s re-installs what went missing.
                if (due(nowMs, lastIsolationAt, if (visible) 150_000L else 300_000L)) {
                    lastIsolationAt = nowMs
                    lock.withLock { firewall.verifyIsolation(config.isolated) }
                }
                // Sleep between ticks; a visibility wake (the app just came
                // back to the screen) cuts the wait short and forces one
                // immediate adapt/detect pass on the next iteration.
                // Calm backoff: while nothing is changing (same network, no
                // pending preset switch, traffic not crossing the bulk line),
                // stretch the sleep 15/30 s -> 60 s. Anything that moves resets
                // it, and a visibility wake or network callback cuts it short.
                val calm = !changePending && !(config.autoMode && adaptive.inTransition())
                calmTicks = if (calm) calmTicks + 1 else 0
                val base = if (visible) TICK_MS else BACKGROUND_TICK_MS
                val sleepMs = minOf(base shl minOf(calmTicks / CALM_STEP_TICKS, 2), MAX_BACKOFF_MS)
                val woken = withTimeoutOrNull(sleepMs) { wake.receive() } != null
                adaptNow = woken && hostVisible
                if (adaptNow) calmTicks = 0
            }
        } catch (e: CancellationException) {
            log.add("Daemon stopped", LogStatus.INFO)
            throw e
        } finally {
            runCatching { cm?.unregisterNetworkCallback(callback) }
        }
    }

    private suspend fun onNetworkChanged(snap: NetSnapshot) {
        log.add("Network change: ${snap.interfaces.trim()}", LogStatus.INFO)
        delay(3000)
        probe.refreshOperator()
        dns.sync(config)
        // The cached measurement may be hours old after a screen-off idle
        // stretch: refresh it (measureHealth only re-probes when the cache is
        // stale) so the profile decision for the new network is not based on
        // the previous network's ping times.
        adaptive.measureHealth()
        lock.withLock { adaptive.adapt(config, snap.vpn, snap.ap) }
    }

    /** True once [periodMs] has passed since [lastAt], with a second of slack so a 15 s tick does not miss a 45 s period by a hair. */
    private fun due(now: Long, lastAt: Long, periodMs: Long) = now - lastAt >= periodMs - 1_000L

    private companion object {
        const val DETECT_PERIOD_MS = 30_000L
        const val CALM_STEP_TICKS = 4
        const val MAX_BACKOFF_MS = 60_000L
        const val TICK_MS = 15_000L
        const val BACKGROUND_TICK_MS = 30_000L
        const val IDLE_TICK_MS = 60_000L
        const val IDLE_PROBE_MS = 5 * 60_000L
    }
}
