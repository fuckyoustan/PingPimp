package org.pingpimp.tweaks

import android.os.Build
import org.pingpimp.root.NativeTweak
import org.pingpimp.root.Scripts
import org.pingpimp.root.Shell
import org.pingpimp.root.ShellResult

/** Kernel-facing tweaks: sysctl presets, TCP, qdisc, offload, IRQ, conntrack, RPS/XPS and traffic control.
 *
 * Every kernel write and every probe runs inside the Rust binary; the root
 * shell session is only used for framework tool calls (cmd wifi, settings,
 * cmd netpolicy), which are Android service CLIs, not tweak logic. */
class KernelTuner(
    private val shell: Shell,
    private val scripts: Scripts,
    private val store: SettingsStore,
    private val log: TweakLog,
    private val native: NativeTweak,
) {
    /**
     * Vendor sysctl values snapshotted before this app wrote anything, persisted in the
     * runtime store: a process restart after tweaks were applied must not re-snapshot
     * the tweaked values and mistake them for the ones the device shipped with.
     */
    private var vendor: Map<String, String>? = null

    private fun sysctlBackupKey(path: String) = "sc_" + path.removePrefix("/proc/sys/net/").replace('/', '_')

    /** The on-disk vendor snapshot an earlier run took, or null when none exists yet. */
    private fun loadVendorBackup(keys: List<String>): Map<String, String>? {
        val file = store.readBackup(SYSCTL_BACKUP)
        if (file.isNotEmpty()) {
            val map = keys.mapNotNull { k -> file[k]?.let { k to it } }.toMap()
            if (map.isNotEmpty()) return map
        }
        // Migration fallback for backups written by older builds into prefs.
        if (store.runtime("sc_done") != "1") return null
        val map = HashMap<String, String>()
        for (k in keys) store.runtime(sysctlBackupKey(k))?.let { map[k] = it }
        if (map.isEmpty()) return null
        store.writeBackup(SYSCTL_BACKUP, map)
        return map
    }

    /** Saves the device's own values once, so the Default preset can always put them back exactly. */
    private fun saveVendorBackup(keys: List<String>, current: Map<String, String>): Boolean {
        val values = LinkedHashMap<String, String>()
        for (k in keys) {
            val v = current[k] ?: continue
            if (v.matches(NUMERIC)) values[k] = v
        }
        if (values.isEmpty() || !store.writeBackup(SYSCTL_BACKUP, values)) return false
        // Keep the old pref copy too: it covers upgrades that already had a backup.
        values.forEach { (k, v) -> store.putRuntime(sysctlBackupKey(k), v) }
        store.putRuntime("sc_done", "1")
        return true
    }

    suspend fun applyPreset(preset: Preset): Boolean {
        val keys = PresetTable.keys
        val table = PresetTable.values.getValue(preset.tableKey)
        // Snapshot the device's own values before the first non-default write.
        // DEFAULT then only reads that backup back; it never invents values.
        val current = readSysctls(keys)
        if (vendor == null) vendor = loadVendorBackup(keys)
        if (preset == Preset.DEFAULT && vendor == null) {
            log.add("Network Preset: default (no original backup yet, system values left unchanged)", LogStatus.SKIP)
            return true
        }
        if (vendor == null) {
            if (!saveVendorBackup(keys, current)) {
                log.add("Network Preset: original values could not be saved, left unchanged", LogStatus.FAILED)
                return false
            }
            vendor = store.readBackup(SYSCTL_BACKUP)
        }
        // A partial snapshot cannot tell us the vendor default of a missing
        // key. Restore only known originals instead of inventing defaults.
        val values = if (preset == Preset.DEFAULT) vendor.orEmpty() else keys.zip(table).toMap()
        val toWrite = keys.filter { k -> vendor?.get(k) != null && values[k] != null && current[k] != values[k] }
        val missed = if (toWrite.isEmpty()) 0 else {
            // One native process writes every key; MISS lines mark failures
            // (the generated echo-loop was one shell round-trip per write).
            // Binary unavailable: every write counts as failed - there is no
            // script fallback to rescue the preset.
            val args = toWrite.map { key -> "$key=${values.getValue(key)}" }.toTypedArray()
            failedWrites(native.run("sysctl-write", *args), toWrite.size)
        }
        val total = toWrite.size
        val name = "Network Preset: ${preset.id}"
        val lowLatency = PresetTable.wifiLowLatency.getValue(preset.tableKey)
        val wifiResult = shell.run("cmd wifi force-low-latency-mode ${if (lowLatency) "enabled" else "disabled"} 2>/dev/null")
        val allApplied = missed == 0 && wifiResult.ok
        when {
            !wifiResult.ok -> log.add("$name (Wi-Fi low latency command failed)", LogStatus.FAILED)
            total == 0 -> log.add("$name (already in place)")
            missed == 0 -> log.add(name)
            missed < total -> log.add("$name (${total - missed}/$total applied)", LogStatus.INFO)
            else -> log.add(name, LogStatus.FAILED)
        }

        setDefaultQdisc()
        return allApplied
    }

    private fun failedWrites(result: ShellResult?, total: Int): Int {
        if (result == null) return total
        val misses = result.output.lineSequence().count { it.startsWith("MISS ") }.coerceAtMost(total)
        return if (!result.ok && misses == 0) total else misses
    }

    /** Every requested key in one native round-trip: `V <key> <value>` lines, missing keys absent. */
    private suspend fun readSysctls(keys: List<String>): Map<String, String> {
        val r = native.run("sysctl-read", *keys.toTypedArray()) ?: return emptyMap()
        return parseSysctlOutput(r.output)
    }

    private fun parseSysctlOutput(out: String): Map<String, String> {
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
        val out = scripts.run("qdisc").output
        val line = out.lineSequence().firstOrNull { it.startsWith("QDISC") } ?: return
        when {
            line.contains("none") -> Unit
            line.contains("UNCHANGED") -> log.add("Default qdisc kept at kernel default (new interfaces, hotspot AP included, stay safe)", LogStatus.INFO)
            else -> log.add("Default qdisc: ${line.removePrefix("QDISC ").trim()}")
        }
    }

    suspend fun availableTcp(): List<String> = readOneSysctl("/proc/sys/net/ipv4/tcp_available_congestion_control")
        .trim().split(Regex("\\s+")).filter { it.isNotEmpty() }

    suspend fun currentTcp(): String = readOneSysctl("/proc/sys/net/ipv4/tcp_congestion_control").trim()

    /** One key, native first: /proc read in-process instead of a `cat` spawn. */
    private suspend fun readOneSysctl(path: String): String =
        readSysctls(listOf(path))[path] ?: ""

    /** The algorithm the kernel used before PingPimp first changed it, or null when none was saved. */
    fun originalTcp(): String? =
        store.readBackup(TCP_BACKUP)["tcp_congestion_control"]?.takeIf { it.isNotBlank() }
            ?: store.runtime("tcp_original")?.takeIf { it.isNotBlank() }

    /** Saves the pre-tweak algorithm once; later calls must never overwrite it with a tweaked value. */
    private fun saveTcpOriginal(current: String): Boolean {
        if (originalTcp() != null) return true
        // An older build may have saved the real original in prefs already; migrate
        // that value instead of snapshotting the algorithm it just wrote.
        val known = store.runtime("tcp_original")?.takeIf { it.isNotBlank() }
        val value = known ?: current.takeIf { it.isNotBlank() } ?: return false
        if (!store.writeBackup(TCP_BACKUP, mapOf("tcp_congestion_control" to value))) return false
        if (known == null) store.putRuntime("tcp_original", value)
        return true
    }

    /** Puts back the algorithm saved before the first manual/Smart Auto TCP change. */
    suspend fun restoreTcpDefault(): Boolean {
        val original = originalTcp()
        if (original == null) {
            log.add("TCP congestion control: no original backup yet, left unchanged", LogStatus.SKIP)
            return true
        }
        val ok = writeSysctl("/proc/sys/net/ipv4/tcp_congestion_control", original)
        if (ok) log.add("TCP congestion control: $original (kernel default restored)")
        else log.add("TCP congestion control: could not restore $original", LogStatus.FAILED)
        return ok
    }

    /** Sets the first algorithm in [candidates] the kernel offers; returns it, or null when none could be set. */
    suspend fun setTcp(vararg candidates: String): String? {
        val available = availableTcp()
        val current = currentTcp()
        if (!saveTcpOriginal(current)) {
            log.add("TCP congestion control: original value could not be saved, left unchanged", LogStatus.FAILED)
            return null
        }
        for (algo in candidates) {
            if (algo in available && writeSysctl("/proc/sys/net/ipv4/tcp_congestion_control", algo)) {
                log.add("TCP congestion control: $algo")
                return algo
            }
        }
        log.add("TCP congestion control: none of ${candidates.joinToString()} could be set", LogStatus.FAILED)
        return null
    }

    /** One key write: in-process inside the Rust binary. */
    private suspend fun writeSysctl(path: String, value: String): Boolean =
        native.run("sysctl-write", "$path=$value")?.ok == true

    suspend fun setNicOffloadOff(off: Boolean) {
        val out = scripts.run("nic", if (off) "off" else "on").output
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
        val out = scripts.run("irq", if (pinned) "pin" else "restore").output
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
        val out = scripts.run("ksoft", if (boosted) "boost" else "restore").output
        val failed = out.substringAfter("RESULT ", "1").trim() != "0"
        val label = if (boosted) "Boosted ksoftirqd priority" else "Restored ksoftirqd priority"
        log.add(label, if (failed) LogStatus.FAILED else LogStatus.SUCCESS)
    }

    /** [lowJitter] = Wi-Fi power save off. Only client-mode interfaces are touched (see the native wifips command). */
    suspend fun setWifiLowJitter(lowJitter: Boolean) {
        val out = scripts.run("wifips", if (lowJitter) "off" else "on").output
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
                // One native round-trip for all five (was five `cat`s).
                val current = readSysctls(files.values.map { "$dir/$it" })
                for ((k, f) in files) {
                    current["$dir/$f"]?.let { v -> store.putRuntime("ct_$k", v) }
                }
            }
            // Only the table size is raised (double the default, floor 65536 -
            // room for background QUIC plus tethered clients). The old
            // 3600/60 timeouts were BELOW kernel defaults and silently cut
            // NAT flows that sat idle for an hour (hotspot, SSH), so the
            // timeouts now stay exactly where the kernel put them.
            val defMax = store.runtime("ct_max")?.toIntOrNull()?.takeIf { it > 0 }
            if (defMax == null) {
                log.add("ConnTrack: original table max unavailable, left unchanged", LogStatus.FAILED)
                return
            }
            val target = (defMax.toLong() * 2).coerceIn(65536L, Int.MAX_VALUE.toLong())
            val ok = writeSysctl("$dir/nf_conntrack_max", target.toString())
            if (ok) log.add("ConnTrack: table max raised to $target (timeouts left at kernel defaults)")
            else log.add("ConnTrack: table max write failed", LogStatus.FAILED)
        } else {
            if (files.keys.all { store.runtime("ct_$it") == null }) {
                log.add("ConnTrack: no backup to restore", LogStatus.SKIP)
                return
            }
            val pairs = files.entries.mapNotNull { (k, f) ->
                store.runtime("ct_$k")?.let { v -> "$dir/$f=$v" }
            }
            var failed = 0
            if (pairs.isNotEmpty()) {
                failed = failedWrites(native.run("sysctl-write", *pairs.toTypedArray()), pairs.size)
            }
            if (failed == 0) log.add("ConnTrack: kernel defaults restored")
            else log.add("ConnTrack: $failed/${files.size} restores failed", LogStatus.FAILED)
        }
    }

    suspend fun setNetworkStateDisabled(disabled: Boolean) {
        if (disabled) {
            // Save only states the inverse routine can put back exactly.
            if (store.runtime("scan_always") == null) {
                val v = shell.run("settings get global wifi_scan_always_enabled").output.trim()
                store.putRuntime("scan_always", if (v == "0") "0" else "1")
            }
            if (store.runtime("wifi_verbose") == null) {
                store.putRuntime("wifi_verbose", shell.run("settings get global wifi_verbose_logging_enabled").output.trim())
            }
            if (store.runtime("netstats_enabled") == null) {
                store.putRuntime("netstats_enabled", shell.run("settings get global netstats_enabled").output.trim())
            }
            val r1 = shell.run("cmd wifi set-scan-always-available disabled")
            val r2 = shell.run("cmd wifi set-verbose-logging disabled -l 0")
            val r3 = shell.run("settings put global netstats_enabled 0")
            val ok = r1.ok && r2.ok && r3.ok
            log.add(if (ok) "Network State disabled" else "Network State: a command failed", if (ok) LogStatus.SUCCESS else LogStatus.FAILED)
        } else {
            val saved = store.runtime("scan_always")?.takeIf { it == "0" || it == "1" } ?: "1"
            val verbose = store.runtime("wifi_verbose")?.takeIf { it == "0" || it == "1" }
            val netstats = store.runtime("netstats_enabled")?.takeIf { it == "0" || it == "1" }
            val r = shell.run(
                "cmd wifi set-scan-always-available ${if (saved == "1") "enabled" else "disabled"}" +
                    (verbose?.let { "\ncmd wifi set-verbose-logging ${if (it == "1") "enabled -l 1" else "disabled -l 0"}" } ?: "") +
                    (netstats?.let { "\nsettings put global netstats_enabled $it" } ?: ""),
            )
            log.add(if (r.ok) "Network State restored" else "Network State: restore failed", if (r.ok) LogStatus.SUCCESS else LogStatus.FAILED)
        }
    }

    suspend fun setDataSaver(on: Boolean) {
        if (on && store.runtime("saver_original_saved") != "1") {
            val policy = shell.run("cmd netpolicy get restrict-background 2>/dev/null").output.lowercase()
            val originalPolicy = when {
                "enabled" in policy -> "1"
                "disabled" in policy -> "0"
                else -> null
            }
            val ingress = shell.run("settings get global ingress_rate_limit_bytes_per_second").output.trim()
            if (originalPolicy != null) {
                store.putRuntime("saver_original_policy", originalPolicy)
                store.putRuntime("saver_original_ingress", ingress)
                store.putRuntime("saver_original_saved", "1")
            }
        }
        val policy = if (on) "true" else when (store.runtime("saver_original_policy")) {
            "1" -> "true"
            "0" -> "false"
            else -> "false"
        }
        val ingress = if (on) {
            if (Build.VERSION.SDK_INT >= 33) "cmd settings put global ingress_rate_limit_bytes_per_second 1048576" else ""
        } else {
            when (val original = store.runtime("saver_original_ingress")) {
                null, "null", "" -> "cmd settings delete global ingress_rate_limit_bytes_per_second"
                else -> if (original.length <= 18 && original.all { it in '0'..'9' }) {
                    "cmd settings put global ingress_rate_limit_bytes_per_second $original"
                } else {
                    "cmd settings delete global ingress_rate_limit_bytes_per_second"
                }
            }
        }
        val script = "cmd netpolicy set restrict-background $policy" + if (ingress.isNotEmpty()) "\n$ingress" else ""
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
        val result = scripts.run("ipv6", if (disabled) "off" else "on", if (boot) "boot" else "live", timeoutMs = 40_000L)
        val out = result.output
        when {
            out.contains("BACKUP_FAILED") -> log.add("IPv6: original APN values could not be saved or read", LogStatus.FAILED)
            !result.ok || out.lineSequence().any { it.startsWith("MISS ") } ->
                log.add("IPv6: a kernel or framework command failed; changes may be partial", LogStatus.FAILED)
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

    /** IPv6 Optimize: keeps IPv6 on and applies the user's ipv6.sh table natively -
     * NDP/neighbor cache thresholds (512/1024/2048) and 3 router solicitations.
     * The Rust side backs up the original values once; "off" restores them. */
    suspend fun setIpv6Optimize(optimized: Boolean) {
        val result = scripts.run("ipv6opt", if (optimized) "on" else "off")
        val out = result.output
        when {
            out.contains("BACKUP_FAILED") -> log.add("IPv6 Optimize: original values could not be saved or read", LogStatus.FAILED)
            !result.ok -> log.add("IPv6 Optimize: command failed; changes may be partial", LogStatus.FAILED)
            out.contains("UNSUPPORTED") -> log.add("IPv6 Optimize: this kernel has no IPv6", LogStatus.SKIP)
            out.contains("NOBACKUP") -> log.add("IPv6 Optimize: no backup to restore", LogStatus.SKIP)
            else -> {
                val parts = out.substringAfter("RESULT ", "1 0").trim().split(" ")
                val failed = parts.getOrNull(0)?.toIntOrNull() ?: 1
                val total = parts.getOrNull(1)?.toIntOrNull() ?: 0
                when {
                    total == 0 -> log.add("IPv6 Optimize: nothing to ${if (optimized) "apply" else "restore"}", LogStatus.SKIP)
                    failed == 0 -> log.add(
                        if (optimized) "IPv6 Optimize: NDP cache raised to 512/1024/2048, 3 router solicitations, IPv6 kept on"
                        else "IPv6 Optimize: original values restored",
                    )
                    else -> log.add(
                        "IPv6 Optimize: ${total - failed}/$total ${if (optimized) "applied" else "restored"}",
                        LogStatus.FAILED,
                    )
                }
            }
        }
    }

    /** RPS/XPS masks on every queue, then DSCP/MARK rules for the boosted apps. */
    suspend fun applyHwTweak(firewall: AppFirewall, boosted: Set<String>) {
        val out = scripts.run("hwtweak").output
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

    /** CAKE, then root fq_codel, then plain fq; surface kernel refusals and rollbacks on failure.
     * The native side verifies the grafted qdisc and the link before committing to it: a virtual
     * (framework-managed) default-route interface is refused, and a shaper that silences the
     * link is rolled back to the kernel default - both land in the log, never as a dead network.
     * A driver-owned multiqueue (`mq`) root is never replaced: the native side probes which
     * qdiscs the device accepts and grafts the best of at least two per hardware queue, keeping
     * the kernel default when there is no real choice. */
    suspend fun initTrafficControl(activity: String, fqLimit: Int = 1000, fqFlows: Int = 1024) {
        val out = scripts.run("tc", activity, fqLimit.toString(), fqFlows.toString(), timeoutMs = 30_000L).output
        // "FQ " carries the trailing space on purpose: FQCODEL must not match it.
        val line = out.lineSequence().firstOrNull {
            it.startsWith("CAKE") || it.startsWith("FQCODEL") || it.startsWith("FQ ") ||
                it.startsWith("NOIFACE") || it.startsWith("QDISCFAIL") ||
                it.startsWith("NOTSHAPABLE") || it.startsWith("QDISCROLLBACK") ||
                it.startsWith("MQROOT") || it.startsWith("SHAPER")
        }
        when {
            line == null -> log.add("Traffic control failed", LogStatus.FAILED)
            // Offline is not an error: re-apply when connectivity returns.
            line.startsWith("NOIFACE") -> log.add("Traffic control: no active interface yet, will be applied when the network comes up", LogStatus.INFO)
            line.startsWith("NOTSHAPABLE") -> log.add(
                "Traffic control: the default route is on a managed virtual interface (${line.removePrefix("NOTSHAPABLE ").trim()}); left unshaped",
                LogStatus.INFO,
            )
            line.startsWith("QDISCROLLBACK") -> log.add(
                "Traffic control: shaping broke connectivity on ${line.removePrefix("QDISCROLLBACK ").trim()}; rolled back to the kernel default",
                LogStatus.FAILED,
            )
            // The kernel/driver owns this root. Its `mq` per-queue classes were
            // probed too, but fewer than two qdiscs were accepted, so keeping
            // the kernel default is the intentional result - never an error.
            line.startsWith("MQROOT") -> log.add(
                "Traffic control: ${line.removePrefix("MQROOT ").trim()} keeps the driver's multiqueue qdisc; shaping skipped to protect the connection",
                LogStatus.INFO,
            )
            // The native side probed this device and installed the best of at
            // least two supported qdiscs on every hardware queue.
            line.startsWith("SHAPER") -> {
                val parts = line.removePrefix("SHAPER ").trim().split(' ')
                val iface = parts.getOrNull(0).orEmpty()
                val kind = parts.getOrNull(1).orEmpty()
                log.add("Applied $kind on $iface (auto-selected from the qdiscs this device supports, mode: $activity)", LogStatus.SUCCESS)
            }
            line.startsWith("QDISCFAIL") -> log.add("Traffic control: kernel rejected every shaper on ${line.removePrefix("QDISCFAIL ").trim()}", LogStatus.FAILED)
            line.startsWith("CAKE") -> log.add("Applied CAKE on ${line.removePrefix("CAKE ")} (mode: $activity)")
            line.startsWith("FQCODEL") -> log.add("Applied fq_codel on ${line.removePrefix("FQCODEL ")} (mode: $activity)")
            else -> log.add("Applied fq on ${line.removePrefix("FQ ")} (mode: $activity)")
        }
    }

    suspend fun clearTrafficControl() {
        // The native tclear command skips live SoftAP interfaces on purpose.
        val out = scripts.run("tclear").output
        val n = out.substringAfter("CLEARED ", "0").trim().toIntOrNull() ?: 0
        log.add("Traffic control cleared on $n interfaces")
    }

    suspend fun bootMisc() {
        val out = scripts.run("bootmisc").output
        if (out.contains("WLANLOGS")) log.add("Stopped WLAN diag services and cleared logs")
    }

    suspend fun prioritizeRadioDaemons(boost: Boolean = true) {
        val out = scripts.run("rtboost", if (boost) "boost" else "restore").output
        val parts = out.substringAfter("RESULT ", "1 0").trim().split(" ")
        val failed = parts.getOrNull(0)?.toIntOrNull() ?: 1
        val total = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val label = if (boost) "Radio daemons (rild/netd) reniced to -10" else "Radio daemon priority restored"
        log.add(label, if (failed == 0 || total == 0) LogStatus.SUCCESS else LogStatus.FAILED)
    }

    /** One boot-time report of the tweak engine itself and which root binaries this ROM ships. */
    suspend fun reportBinaryAvailability() {
        if (!native.isAvailable()) {
            log.add("Rust tweak engine unavailable on this device; no tweak can run (there is no script fallback)", LogStatus.FAILED)
            return
        }
        val r = native.run("bincheck") ?: return
        val missing = r.output.lineSequence()
            .filter { it.startsWith("MISSING ") }
            .map { it.removePrefix("MISSING ") }
            .toList()
        if (missing.isNotEmpty()) {
            log.add("Missing binaries, related tweaks will be skipped: ${missing.joinToString()}", LogStatus.INFO)
        }
    }

    private companion object {
        const val SYSCTL_BACKUP = "sysctl_backup.txt"
        const val TCP_BACKUP = "tcp_backup.txt"
        val NUMERIC = Regex("^-?[0-9]+([ \t]+-?[0-9]+)*$")
    }
}
