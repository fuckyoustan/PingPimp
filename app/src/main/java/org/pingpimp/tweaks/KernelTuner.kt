package org.pingpimp.tweaks

import android.os.Build
import org.pingpimp.root.Scripts
import org.pingpimp.root.Shell

/** Kernel-facing tweaks: sysctl presets, TCP, qdisc, offload, IRQ, conntrack, RPS/XPS and traffic control. */
class KernelTuner(
    private val shell: Shell,
    private val scripts: Scripts,
    private val store: SettingsStore,
    private val log: TweakLog,
) {
    /**
     * Vendor sysctl values snapshotted before this app wrote anything, persisted in the
     * runtime store: a process restart after tweaks were applied must not re-snapshot
     * the tweaked values and mistake them for the ones the device shipped with.
     */
    private var vendor: Map<String, String>? = null

    private fun sysctlBackupKey(path: String) = "sc_" + path.removePrefix("/proc/sys/net/").replace('/', '_')

    /** The persisted vendor snapshot an earlier run took, or null when none exists yet. */
    private fun loadVendorBackup(keys: List<String>): Map<String, String>? {
        if (store.runtime("sc_done") != "1") return null
        val map = HashMap<String, String>()
        for (k in keys) store.runtime(sysctlBackupKey(k))?.let { map[k] = it }
        return map.ifEmpty { null }
    }

    /** Saves the device's own values once, so the Default preset can always put them back exactly. */
    private fun saveVendorBackup(keys: List<String>, current: Map<String, String>) {
        var saved = 0
        for (k in keys) {
            val v = current[k] ?: continue
            if (v.matches(NUMERIC)) {
                store.putRuntime(sysctlBackupKey(k), v)
                saved++
            }
        }
        if (saved > 0) store.putRuntime("sc_done", "1")
    }

    suspend fun applyPreset(preset: Preset) {
        val keys = PresetTable.keys
        val table = PresetTable.values.getValue(preset.tableKey)
        // Read the current values once: (a) to snapshot what the device shipped
        // with before we touch anything, so DEFAULT restores exactly that
        // ("completely reversible" then means what it says), and (b) to write
        // only the keys that actually differ instead of re-writing the whole
        // table on every Smart Auto step.
        val current = readSysctls(keys)
        if (vendor == null) {
            vendor = loadVendorBackup(keys) ?: current.also { saveVendorBackup(keys, it) }
        }
        val values = if (preset == Preset.DEFAULT) {
            keys.mapIndexed { i, k -> vendor?.get(k) ?: table[i] }
        } else {
            table
        }
        val toWrite = keys.filterIndexed { i, k -> current[k] != values[i] }
        val missed = if (toWrite.isEmpty()) 0 else {
            val script = buildString {
                toWrite.forEach { key ->
                    val i = keys.indexOf(key)
                    append("echo '").append(values[i]).append("' > ").append(key)
                    append(" 2>/dev/null || echo \"MISS ").append(key).append("\"\n")
                }
            }
            shell.run(script).output.lineSequence().count { it.startsWith("MISS ") }
        }
        val total = toWrite.size
        val name = "Network Preset: ${preset.id}"
        when {
            total == 0 -> log.add("$name (already in place)")
            missed == 0 -> log.add(name)
            missed < total -> log.add("$name (${total - missed}/$total applied)", LogStatus.INFO)
            else -> log.add(name, LogStatus.FAILED)
        }

        val lowLatency = PresetTable.wifiLowLatency.getValue(preset.tableKey)
        shell.run("cmd wifi force-low-latency-mode ${if (lowLatency) "enabled" else "disabled"} 2>/dev/null")
        setDefaultQdisc()
    }

    /** One shell round-trip for every key: `V <key> <value>` lines, missing keys absent. */
    private suspend fun readSysctls(keys: List<String>): Map<String, String> {
        val script = keys.joinToString("\n") { key ->
            "v=\$(cat '$key' 2>/dev/null) && echo \"V $key \$v\" || echo \"MISS $key\""
        }
        val out = shell.run(script).output
        val map = HashMap<String, String>()
        out.lineSequence().forEach { line ->
            if (line.startsWith("V ")) {
                val rest = line.removePrefix("V ")
                val key = rest.substringBefore(' ')
                val value = rest.substringAfter(' ', "")
                if (key.isNotEmpty()) map[key] = value
            }
        }
        return map
    }

    private suspend fun setDefaultQdisc() {
        val out = scripts.run("qdisc.sh").output
        val line = out.lineSequence().firstOrNull { it.startsWith("QDISC") } ?: return
        when {
            line.contains("none") -> Unit
            line.contains("UNCHANGED") -> log.add("Default qdisc kept at kernel default (new interfaces, hotspot AP included, stay safe)", LogStatus.INFO)
            else -> log.add("Default qdisc: ${line.removePrefix("QDISC ").trim()}")
        }
    }

    suspend fun availableTcp(): List<String> =
        shell.run("cat /proc/sys/net/ipv4/tcp_available_congestion_control 2>/dev/null")
            .output.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }

    suspend fun currentTcp(): String =
        shell.run("cat /proc/sys/net/ipv4/tcp_congestion_control 2>/dev/null").output.trim()

    /** Sets the first algorithm in [candidates] the kernel offers; returns it, or null when none could be set. */
    suspend fun setTcp(vararg candidates: String): String? {
        val available = availableTcp()
        for (algo in candidates) {
            if (algo in available && shell.run("echo '$algo' > /proc/sys/net/ipv4/tcp_congestion_control").ok) {
                log.add("TCP congestion control: $algo")
                return algo
            }
        }
        log.add("TCP congestion control: none of ${candidates.joinToString()} could be set", LogStatus.FAILED)
        return null
    }

    suspend fun setNicOffloadOff(off: Boolean) {
        val out = scripts.run("nic.sh", if (off) "off" else "on").output
        val verb = if (off) "disabled" else "restored"
        if (out.contains("UNSUPPORTED")) {
            log.add("NIC Offloading: ethtool not available on this ROM", LogStatus.SKIP)
            return
        }
        val parts = out.substringAfter("RESULT ", "0 0").trim().split(" ")
        val ok = parts.getOrNull(0)?.toIntOrNull() ?: 0
        val total = parts.getOrNull(1)?.toIntOrNull() ?: 0
        if (ok > 0) log.add("NIC Offloading: GRO/GSO $verb on $ok/$total interfaces")
        else log.add("NIC Offloading: driver rejected changes", LogStatus.SKIP)
    }

    suspend fun setIrqAffinity(pinned: Boolean) {
        val out = scripts.run("irq.sh", if (pinned) "pin" else "restore").output
        if (out.contains("IRQBALANCE")) {
            log.add("IRQ affinity left to the vendor irqbalance daemon (our pins would be undone anyway)", LogStatus.INFO)
            return
        }
        val parts = out.substringAfter("RESULT ", "1 0 ?").trim().split(" ")
        val failed = parts.getOrNull(0)?.toIntOrNull() ?: 1
        val total = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val mask = parts.getOrNull(2) ?: "?"
        when {
            total == 0 -> log.add("IRQ affinity: no network IRQs found", LogStatus.SKIP)
            failed == 0 -> log.add(
                if (pinned) "IRQ affinity pinned to the big cluster (mask 0x$mask, $total IRQs)"
                else "IRQ affinity restored (mask 0x$mask)",
            )
            failed == total -> log.add("IRQ affinity: every write failed", LogStatus.FAILED)
            else -> log.add(
                "IRQ affinity: ${total - failed}/$total IRQs moved (mask 0x$mask)",
                LogStatus.INFO,
            )
        }
    }

    suspend fun setKsoftBoost(boosted: Boolean) {
        val out = scripts.run("ksoft.sh", if (boosted) "boost" else "restore").output
        val failed = out.substringAfter("RESULT ", "1").trim() != "0"
        val label = if (boosted) "Boosted ksoftirqd priority" else "Restored ksoftirqd priority"
        log.add(label, if (failed) LogStatus.FAILED else LogStatus.SUCCESS)
    }

    /** [lowJitter] = Wi-Fi power save off. Only client-mode interfaces are touched (see wifips.sh). */
    suspend fun setWifiLowJitter(lowJitter: Boolean) {
        val out = scripts.run("wifips.sh", if (lowJitter) "off" else "on").output
        val name = "Wi-Fi Low-Jitter"
        when {
            out.contains("UNSUPPORTED") -> log.add("$name: iw not available", LogStatus.SKIP)
            out.startsWith("OK") -> log.add("$name: power_save ${if (lowJitter) "disabled" else "restored"} on ${out.removePrefix("OK ").trim()}")
            out.startsWith("SKIP") -> log.add("$name: no client Wi-Fi interface (hotspot active?)", LogStatus.INFO)
            else -> log.add("$name: driver rejected", LogStatus.SKIP)
        }
    }

    suspend fun setConntrack(optimized: Boolean) {
        val dir = "/proc/sys/net/netfilter"
        val files = linkedMapOf(
            "max" to "nf_conntrack_max",
            "tcp_est" to "nf_conntrack_tcp_timeout_established",
            "tcp_tw" to "nf_conntrack_tcp_timeout_time_wait",
            "udp" to "nf_conntrack_udp_timeout",
            "udp_stream" to "nf_conntrack_udp_timeout_stream",
        )
        if (optimized) {
            // Back up the kernel defaults once, so turning the tweak off restores them exactly.
            if (files.keys.none { store.runtime("ct_$it") != null }) {
                for ((k, f) in files) {
                    val v = shell.run("cat $dir/$f 2>/dev/null").output.trim()
                    if (v.isNotEmpty()) store.putRuntime("ct_$k", v)
                }
            }
            // Only the table size is raised (double the default, floor 65536 -
            // room for background QUIC plus tethered clients). The old
            // 3600/60 timeouts were BELOW kernel defaults and silently cut
            // NAT flows that sat idle for an hour (hotspot, SSH), so the
            // timeouts now stay exactly where the kernel put them.
            val defMax = store.runtime("ct_max")?.toIntOrNull() ?: 32768
            val target = (defMax * 2).coerceAtLeast(65536)
            val ok = shell.run("echo '$target' > $dir/nf_conntrack_max").ok
            if (ok) log.add("ConnTrack: table max raised to $target (timeouts left at kernel defaults)")
            else log.add("ConnTrack: table max write failed", LogStatus.FAILED)
        } else {
            if (files.keys.all { store.runtime("ct_$it") == null }) {
                log.add("ConnTrack: no backup to restore", LogStatus.SKIP)
                return
            }
            var failed = 0
            for ((k, f) in files) {
                val v = store.runtime("ct_$k") ?: continue
                if (!shell.run("echo '$v' > $dir/$f 2>/dev/null").ok) failed++
            }
            if (failed == 0) log.add("ConnTrack: kernel defaults restored")
            else log.add("ConnTrack: $failed/${files.size} restores failed", LogStatus.FAILED)
        }
    }

    suspend fun setNetworkStateDisabled(disabled: Boolean) {
        if (disabled) {
            // Remember the scan-always state the user actually had, so the
            // restore path puts that back instead of blindly forcing it on.
            if (store.runtime("scan_always") == null) {
                val v = shell.run("settings get global wifi_scan_always_enabled").output.trim()
                store.putRuntime("scan_always", if (v == "0") "0" else "1")
            }
            val r1 = shell.run("cmd wifi set-scan-always-available disabled")
            val r2 = shell.run("cmd wifi set-verbose-logging disabled -l 0")
            val ok = r1.ok && r2.ok
            log.add(if (ok) "Network State disabled" else "Network State: a command failed", if (ok) LogStatus.SUCCESS else LogStatus.FAILED)
        } else {
            val saved = store.runtime("scan_always")?.takeIf { it == "0" || it == "1" } ?: "1"
            val r = shell.run("cmd wifi set-scan-always-available ${if (saved == "1") "enabled" else "disabled"}")
            // Verbose logging is off by default and stays off: the old restore
            // path ran `set-verbose-logging enabled -l 1`, which did the exact
            // opposite of the tweak it was undoing.
            log.add(if (r.ok) "Network State restored" else "Network State: restore failed", if (r.ok) LogStatus.SUCCESS else LogStatus.FAILED)
        }
    }

    suspend fun setDataSaver(on: Boolean) {
        val script = if (on) {
            // Data Saver proper: restrict background data for non-foreground apps.
            "cmd netpolicy set restrict-background true" +
                // Ingress rate limit only exists from Android 13 on, and it caps
                // EVERY inbound flow (game patch downloads included) at ~1 MiB/s.
                // Older versions ignore the setting, so it is not even attempted.
                if (Build.VERSION.SDK_INT >= 33) "\ncmd settings put global ingress_rate_limit_bytes_per_second 1048576" else ""
        } else {
            "cmd netpolicy set restrict-background false\n" +
                "cmd settings delete global ingress_rate_limit_bytes_per_second"
        }
        val ok = shell.run(script).ok
        if (on) {
            val rate = if (Build.VERSION.SDK_INT >= 33) "; ingress capped at ~8 Mbit/s" else ""
            log.add(if (ok) "Data Saver enabled (background restricted$rate)" else "Data Saver: command failed", if (ok) LogStatus.SUCCESS else LogStatus.FAILED)
        } else {
            log.add(if (ok) "Data Saver disabled" else "Data Saver: restore failed", if (ok) LogStatus.SUCCESS else LogStatus.FAILED)
        }
    }

    /** [boot] skips the APN rewrite and airplane-mode cycle, which break Wi-Fi/RIL right after startup. A live SoftAP forces the same sysctl-only path. */
    suspend fun setIpv6Disabled(disabled: Boolean, boot: Boolean) {
        val out = scripts.run("ipv6.sh", if (disabled) "off" else "on", if (boot) "boot" else "live", timeoutMs = 40_000L).output
        when {
            out.contains("IPV6ONLY") -> log.add(
                "IPv6 toggle refused: this carrier's data APNs are IPv6-only (forcing IPv4 would switch mobile data off)",
                LogStatus.INFO,
            )
            else -> {
                val relaxed = out.contains("APACTIVE")
                val cycle = out.contains("CYCLE_SKIPPED")
                log.add(
                    "IPv6 ${if (disabled) "disabled" else "enabled"}" +
                        (if (boot) " (boot, sysctl only)" else "") +
                        (if (relaxed) " (sysctl only: hotspot active, APN/airplane cycle skipped)" else "") +
                        (if (!boot && !relaxed && !cycle && disabled) " (brief airplane-mode cycle: active calls/VPN will drop)" else "") +
                        (if (cycle) " (APN updated; toggle airplane mode yourself to re-attach - needs Android 11+)" else ""),
                )
            }
        }
    }

    /** RPS/XPS masks on every queue, then DSCP/MARK rules for the boosted apps. */
    suspend fun applyHwTweak(firewall: AppFirewall, boosted: Set<String>) {
        val out = scripts.run("hwtweak.sh").output
        val mask = out.lineSequence().firstOrNull { it.startsWith("MASK ") }?.removePrefix("MASK ").orEmpty()
        if (out.contains("NOIW")) {
            log.add("RPS/XPS set to CPU mask $mask (iw missing: possible hotspot interfaces were left alone)", LogStatus.INFO)
        } else {
            log.add("RPS/XPS queues set to CPU mask $mask")
        }
        if (boosted.isNotEmpty()) {
            val n = firewall.applyBoost(boosted)
            if (n > 0) log.add("Prioritized traffic for $n boosted apps (DSCP EF where supported; effect depends on the upload direction and the router honoring it)")
        }
    }

    /** CAKE when the kernel has it, otherwise a three-band prio tree with fq_codel leaves. */
    suspend fun initTrafficControl(activity: String, fqLimit: Int = 1000, fqFlows: Int = 1024) {
        val out = scripts.run("tc.sh", activity, fqLimit.toString(), fqFlows.toString(), timeoutMs = 30_000L).output
        val line = out.lineSequence().firstOrNull { it.startsWith("CAKE") || it.startsWith("FQCODEL") || it.startsWith("NOIFACE") }
        when {
            line == null -> log.add("Traffic control failed", LogStatus.FAILED)
            line.startsWith("NOIFACE") -> log.add("No active interface for traffic control", LogStatus.FAILED)
            line.startsWith("CAKE") -> log.add("Applied CAKE on ${line.removePrefix("CAKE ")} (mode: $activity)")
            else -> log.add("Applied fq_codel on ${line.removePrefix("FQCODEL ")} (mode: $activity)")
        }
    }

    suspend fun clearTrafficControl() {
        // tclear.sh skips live SoftAP interfaces on purpose.
        val out = scripts.run("tclear.sh").output
        val n = out.substringAfter("CLEARED ", "0").trim().toIntOrNull() ?: 0
        log.add("Traffic control cleared on $n interfaces")
    }

    suspend fun bootMisc() {
        val out = scripts.run("boot_misc.sh").output
        if (out.contains("WLANLOGS")) log.add("Stopped WLAN diag services and cleared logs")
    }

    suspend fun prioritizeRadioDaemons(boost: Boolean = true) {
        val out = scripts.run("rt_priority.sh", if (boost) "boost" else "restore").output
        val parts = out.substringAfter("RESULT ", "1 0").trim().split(" ")
        val failed = parts.getOrNull(0)?.toIntOrNull() ?: 1
        val total = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val label = if (boost) "Radio daemons (rild/netd) reniced to -10" else "Radio daemon priority restored"
        log.add(label, if (failed == 0 || total == 0) LogStatus.SUCCESS else LogStatus.FAILED)
    }

    /** One boot-time report of which root binaries this ROM actually ships. */
    suspend fun reportBinaryAvailability() {
        val script = "for b in iw ethtool tc sysctl awk iptables ip; do " +
            "if command -v \$b >/dev/null 2>&1; then echo \"OK \$b\"; else echo \"MISSING \$b\"; fi; done"
        val missing = shell.run(script).output.lineSequence()
            .filter { it.startsWith("MISSING ") }
            .map { it.removePrefix("MISSING ") }
            .toList()
        if (missing.isNotEmpty()) {
            log.add("Missing binaries, related tweaks will be skipped: ${missing.joinToString()}", LogStatus.INFO)
        }
    }

    private companion object {
        val NUMERIC = Regex("^[0-9 \t]+$")
    }
}
