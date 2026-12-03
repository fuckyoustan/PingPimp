package org.pingpimp.tweaks

import org.pingpimp.root.Scripts
import org.pingpimp.root.Shell

/** Kernel-facing tweaks: sysctl presets, TCP, qdisc, offload, IRQ, conntrack, RPS/XPS and traffic control. */
class KernelTuner(
    private val shell: Shell,
    private val scripts: Scripts,
    private val store: SettingsStore,
    private val log: TweakLog,
) {
    suspend fun applyPreset(preset: Preset) {
        val keys = PresetTable.keys
        val values = PresetTable.values.getValue(preset.tableKey)
        val script = buildString {
            keys.forEachIndexed { i, key ->
                append("echo '").append(values[i]).append("' > ").append(key)
                append(" 2>/dev/null || echo \"MISS ").append(key).append("\"\n")
            }
        }
        val missed = shell.run(script).output.lineSequence().count { it.startsWith("MISS ") }
        val total = keys.size
        val name = "Network Preset: ${preset.id}"
        when {
            missed == 0 -> log.add(name)
            missed < total -> log.add("$name (${total - missed}/$total applied)", LogStatus.INFO)
            else -> log.add(name, LogStatus.FAILED)
        }

        val lowLatency = PresetTable.wifiLowLatency.getValue(preset.tableKey)
        shell.run("cmd wifi force-low-latency-mode ${if (lowLatency) "enabled" else "disabled"} 2>/dev/null")
        setDefaultQdisc()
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
        val parts = out.substringAfter("RESULT ", "1 ff").trim().split(" ")
        val failed = parts.getOrNull(0) == "1"
        val mask = parts.getOrNull(1) ?: "?"
        val label = if (pinned) "IRQ affinity pinned to perf cores (mask 0x$mask)" else "IRQ affinity restored (mask 0x$mask)"
        log.add(label, if (failed) LogStatus.FAILED else LogStatus.SUCCESS)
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
            // The table is never shrunk below the kernel default: a lowered max
            // overflows with background QUIC plus tethered clients, and the kernel
            // then drops packets outright - the hotspot stops accepting flows.
            // Timeouts stay at or above kernel defaults so NAT flows of hotspot
            // clients do not expire mid-session (established 3600 s vs 5-day kernel
            // default still keeps the table lean).
            val defMax = store.runtime("ct_max")?.toIntOrNull() ?: 32768
            val target = mapOf(
                "max" to defMax.coerceAtLeast(65536).toString(),
                "tcp_est" to "3600",
                "tcp_tw" to "60",
                "udp" to "30",
                "udp_stream" to "120",
            )
            val script = files.entries.joinToString("\n") { (k, f) -> "echo '${target.getValue(k)}' > $dir/$f 2>/dev/null" }
            shell.run(script)
            log.add("ConnTrack optimization applied (max never below default)")
        } else {
            if (files.keys.all { store.runtime("ct_$it") == null }) {
                log.add("ConnTrack: no backup to restore", LogStatus.SKIP)
                return
            }
            for ((k, f) in files) {
                val v = store.runtime("ct_$k") ?: continue
                shell.run("echo '$v' > $dir/$f 2>/dev/null")
            }
            log.add("ConnTrack: kernel defaults restored")
        }
    }

    suspend fun setNetworkStateDisabled(disabled: Boolean) {
        val script = if (disabled) {
            "cmd settings put global netstats_enabled 0\n" +
                "cmd wifi set-scan-always-available disabled\n" +
                "cmd wifi set-verbose-logging disabled -l 0"
        } else {
            "cmd settings delete global netstats_enabled\n" +
                "cmd wifi set-scan-always-available enabled\n" +
                "cmd wifi set-verbose-logging enabled -l 1"
        }
        shell.run(script)
        log.add(if (disabled) "Network State disabled" else "Network State enabled")
    }

    suspend fun setDataSaver(on: Boolean) {
        val script = if (on) {
            "cmd netpolicy set restrict-background true\n" +
                "cmd settings put global ingress_rate_limit_bytes_per_second 1048576"
        } else {
            "cmd netpolicy set restrict-background false\n" +
                "cmd settings delete global ingress_rate_limit_bytes_per_second"
        }
        shell.run(script)
        log.add(if (on) "Data Saver enabled" else "Data Saver disabled")
    }

    /** [boot] skips the APN rewrite and airplane-mode cycle, which break Wi-Fi/RIL right after startup. A live SoftAP forces the same sysctl-only path. */
    suspend fun setIpv6Disabled(disabled: Boolean, boot: Boolean) {
        val out = scripts.run("ipv6.sh", if (disabled) "off" else "on", if (boot) "boot" else "live", timeoutMs = 40_000L).output
        val relaxed = out.contains("APACTIVE")
        log.add(
            "IPv6 ${if (disabled) "disabled" else "enabled"}" +
                (if (boot) " (boot, sysctl only)" else "") +
                (if (relaxed) " (sysctl only: hotspot active, APN/airplane cycle skipped)" else ""),
        )
    }

    /** RPS/XPS masks on every queue, then DSCP/MARK rules for the boosted apps. */
    suspend fun applyHwTweak(firewall: AppFirewall, boosted: Set<String>) {
        val out = scripts.run("hwtweak.sh").output
        val mask = out.lineSequence().firstOrNull { it.startsWith("MASK ") }?.removePrefix("MASK ").orEmpty()
        log.add("RPS/XPS queues set to CPU mask $mask")
        if (boosted.isNotEmpty()) {
            val n = firewall.applyBoost(boosted)
            if (n > 0) log.add("Prioritized traffic for $n boosted apps")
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

    suspend fun prioritizeRadioDaemons() {
        scripts.run("rt_priority.sh")
    }
}
