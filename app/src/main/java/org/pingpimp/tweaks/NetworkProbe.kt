package org.pingpimp.tweaks

import kotlin.math.abs
import org.pingpimp.root.NativeTweak
import org.pingpimp.root.Scripts
import org.pingpimp.root.Shell

data class LinkHealth(val rttMs: Int, val lossPct: Int, val jitterMs: Int) {
    companion object {
        val DEAD = LinkHealth(rttMs = 999, lossPct = 100, jitterMs = 0)
    }
}

enum class WifiBand { NONE, UNKNOWN, GHZ_2_4, GHZ_5, GHZ_6 }

data class WifiLink(val rssi: Int, val frequencyMhz: Int) {
    val band: WifiBand
        get() = when {
            frequencyMhz >= 5925 -> WifiBand.GHZ_6
            frequencyMhz >= 4900 -> WifiBand.GHZ_5
            frequencyMhz >= 2400 -> WifiBand.GHZ_2_4
            else -> WifiBand.UNKNOWN
        }
}

/** What the daemon diffs between ticks to detect a network event. [ap] lists live SoftAP / hotspot interfaces. */
data class NetSnapshot(val interfaces: String, val route: String, val vpn: String, val ap: String) {
    companion object {
        val EMPTY = NetSnapshot("", "", "", "")
    }
}

/**
 * Read-only measurements of the active network.
 *
 * Every probe has two paths: the Rust binary (one native process, in-process
 * parsing, /proc instead of spawned tools) and the original shell command as
 * fallback for devices where the binary cannot execute.
 */
class NetworkProbe(
    private val shell: Shell,
    private val scripts: Scripts,
    private val store: SettingsStore,
    private val native: NativeTweak? = null,
) {
    private var prevOutSegs = 0L
    private var prevRetransSegs = 0L
    private var operatorCache: String? = null

    /** Interface carrying the default route, or null when offline. */
    suspend fun defaultInterface(): String? {
        // Rule-based netlink lookup in the Rust binary (see route.rs): zero
        // spawns and it sees Android's per-network tables. Only a non-empty
        // answer counts - an empty one (binary crashed, timed out, or truly
        // offline) must fall through to the shell instead of being reported
        // as "offline" like it used to.
        native?.run("route")?.let { r ->
            val first = r.output.trim().lineSequence().firstOrNull { it.isNotEmpty() }
            if (first != null) return first
        }
        val out = shell.run("ip route get 1.1.1.1 2>/dev/null").output
        val tokens = out.trim().split(Regex("\\s+"))
        val at = tokens.indexOf("dev")
        return tokens.getOrNull(at + 1)?.takeIf { at >= 0 && it.isNotEmpty() }
    }

    suspend fun networkKey(iface: String): String {
        native?.run("routedetails")?.let { r ->
            val gw = Regex("gw=(\\S+)").find(r.output)?.groupValues?.get(1) ?: return@let
            return iface + "_" + gw.replace('.', '_').replace(':', '_')
        }
        val out = shell.run("ip route get 1.1.1.1 2>/dev/null").output
        val tokens = out.trim().split(Regex("\\s+"))
        val at = tokens.indexOf("via")
        val gw = tokens.getOrNull(at + 1)?.takeIf { at >= 0 } ?: "direct"
        return iface + "_" + gw.replace('.', '_').replace(':', '_')
    }

    suspend fun health(): LinkHealth {
        // Raw-socket ICMP in the binary (fallback inside: system ping).
        native?.run("health", "4", "2000", "1.1.1.1", timeoutMs = 20_000L)?.let { r ->
            val out = r.output
            if (out.contains("DEAD")) return LinkHealth.DEAD
            val rtt = Regex("rtt=(\\d+)").find(out)?.groupValues?.get(1)?.toIntOrNull()
            val loss = Regex("loss=(\\d+)").find(out)?.groupValues?.get(1)?.toIntOrNull()
            val jitter = Regex("jitter=(\\d+)").find(out)?.groupValues?.get(1)?.toIntOrNull()
            if (rtt != null && loss != null && jitter != null) return LinkHealth(rtt, loss, jitter)
        }
        val out = shell.run("ping -c 4 -W 2 1.1.1.1 2>/dev/null", timeoutMs = 20_000L).output
        val loss = Regex("(\\d+)% packet loss").find(out)?.groupValues?.get(1)?.toIntOrNull() ?: 100
        val times = Regex("time=([0-9.]+)").findAll(out)
            .mapNotNull { it.groupValues[1].substringBefore('.').toIntOrNull() }
            .toList()
        if (times.isEmpty()) return LinkHealth.DEAD
        val avg = times.sum() / times.size
        val jitter = if (times.size > 1) times.zipWithNext { a, b -> abs(b - a) }.sum() / (times.size - 1) else 0
        return LinkHealth(avg, loss, jitter)
    }

    /** Share of TCP segments retransmitted since the previous call, in percent. */
    suspend fun retransmitPercent(): Double {
        native?.run("retrans")?.let { r ->
            val out = Regex("out=(\\d+)").find(r.output)?.groupValues?.get(1)?.toLongOrNull() ?: return@let
            val re = Regex("re=(\\d+)").find(r.output)?.groupValues?.get(1)?.toLongOrNull() ?: return@let
            val dOut = out - prevOutSegs
            val dRe = re - prevRetransSegs
            prevOutSegs = out
            prevRetransSegs = re
            if (dOut <= 0 || dRe < 0) return 0.0
            return (dRe * 1000 / dOut) / 10.0
        }
        val lines = shell.run("grep '^Tcp:' /proc/net/snmp 2>/dev/null").output.lines().filter { it.isNotBlank() }
        if (lines.size < 2) return 0.0
        val header = lines[0].trim().split(Regex("\\s+"))
        val values = lines[1].trim().split(Regex("\\s+"))
        val outIdx = header.indexOf("OutSegs")
        val reIdx = header.indexOf("RetransSegs")
        if (outIdx <= 0 || reIdx <= 0) return 0.0
        val outNow = values.getOrNull(outIdx)?.toLongOrNull() ?: return 0.0
        val reNow = values.getOrNull(reIdx)?.toLongOrNull() ?: return 0.0
        val dOut = outNow - prevOutSegs
        val dRe = reNow - prevRetransSegs
        prevOutSegs = outNow
        prevRetransSegs = reNow
        if (dOut <= 0 || dRe < 0) return 0.0
        return (dRe * 1000 / dOut) / 10.0
    }

    /** 0..100, weighting RTT, loss, jitter and retransmissions. */
    fun score(h: LinkHealth, retransPercent: Double): Int {
        val pRtt = (h.rttMs / 6).coerceAtMost(30)
        val pLoss = (h.lossPct * 3).coerceAtMost(35)
        val pJitter = h.jitterMs.coerceAtMost(15)
        val pRetrans = (retransPercent.toInt() * 3).coerceAtMost(20)
        return (100 - pRtt - pLoss - pJitter - pRetrans).coerceIn(0, 100)
    }

    suspend fun wifiLink(iface: String): WifiLink {
        // `iw` is a tiny C tool. The old dumpsys wifi fallback started a full
        // app_process runtime (tens of MB, every adapt pass) on devices where
        // iw is missing; returning "unknown" is cheaper and the link score
        // already covers the cases where RSSI is unavailable.
        native?.run("wifilink", iface)?.let { r ->
            val rssi = Regex("rssi=(-?\\d+)").find(r.output)?.groupValues?.get(1)?.toIntOrNull()
            val freq = Regex("freq=(\\d+)").find(r.output)?.groupValues?.get(1)?.toIntOrNull()
            if (rssi != null && freq != null) return WifiLink(rssi, freq)
        }
        val link = shell.run("iw dev '$iface' link 2>/dev/null").output
        val rssi = Regex("signal:\\s*(-?\\d+)").find(link)?.groupValues?.get(1)?.toIntOrNull()
        val freq = Regex("freq:\\s*(\\d+)").find(link)?.groupValues?.get(1)?.toIntOrNull()
        return WifiLink(rssi ?: 0, freq ?: 0)
    }

    suspend fun snapshot(): NetSnapshot {
        // Runs natively through Scripts when the binary is available
        // (snapshot command); the .sh remains as fallback.
        val lines = scripts.run("snapshot.sh").output.lines()
        fun field(prefix: String) = lines.firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)?.trim().orEmpty()
        return NetSnapshot(field("IF"), field("ROUTE"), field("VPN"), field("AP"))
    }

    /** True when any interface is acting as a SoftAP / hotspot / P2P group owner right now. */
    suspend fun anySoftAp(): Boolean =
        shell.run("iw dev 2>/dev/null", timeoutMs = 5_000L).output
            .lineSequence()
            .mapNotNull { Regex("^\\s*type\\s+(\\S+)\\s*$").find(it)?.groupValues?.get(1) }
            .any { it == "AP" || it == "AP_VLAN" || it == "P2P-GO" }

    /** /proc oom_score_adj scan first (cheap), dumpsys only when ambiguous. */
    suspend fun foregroundPackage(): String = scripts.run("fg.sh").output.trim().lineSequence().firstOrNull().orEmpty()

    suspend fun rxBytes(iface: String): Long = nativeStat(iface, "rx=")?.toLong() ?: shellStat(
        iface, "/statistics/rx_bytes", 0L,
    ) { it.toLongOrNull() ?: 0L }

    suspend fun mtuOf(iface: String): Int = nativeStat(iface, "mtu=")?.toInt() ?: shellStat(
        iface, "/mtu", 1500,
    ) { it.toIntOrNull() ?: 1500 }

    suspend fun txQueueOf(iface: String): Int = nativeStat(iface, "txq=")?.toInt() ?: shellStat(
        iface, "/tx_queue_len", 0,
    ) { it.toIntOrNull() ?: 0 }

    /** One `ifstat` round-trip returns rx/mtu/txq together; each reader picks its field. */
    private suspend fun nativeStat(iface: String, field: String): String? {
        val r = native?.run("ifstat", iface) ?: return null
        return Regex("$field(-?\\d+)").find(r.output)?.groupValues?.get(1)
    }

    private suspend fun <T> shellStat(iface: String, suffix: String, default: T, parse: (String) -> T): T =
        shell.run("cat /sys/class/net/$iface$suffix 2>/dev/null").output.trim().let { if (it.isEmpty()) default else parse(it) }

    /**
     * Largest MTU the path carries without fragmentation. The whole DF-probe
     * binary search runs inside one native process (was: up to twenty `ping`
     * spawns through the root shell). A failed probe (network not validated
     * yet, which is the normal state right after first boot) returns the
     * current MTU and is never cached.
     *
     * Wi-Fi is not probed at all: it is 1500 in practice on every
     * hotspot/router, and the binary search only ever *shrinks* the MTU when
     * a probe is lost. The clat interface (v4-*) is sized by clatd and left
     * alone. The cache key includes the SIM operator, results expire after a
     * week, and each probe is retried once so a single random packet loss can
     * no longer lock the interface to a tiny MTU. The result is floored at
     * 1280: a path that drops every sized ping would otherwise shrink the
     * link to protocol minimums and break IPv6 over it.
     */
    suspend fun probeMtu(iface: String): Int {
        val cur = mtuOf(iface)
        if (iface.startsWith("wlan")) return cur
        if (iface.startsWith("v4-")) return cur
        val key = "mtu_cache_" + networkKey(iface) + "_" + operator()
        store.runtime(key)?.let { cached ->
            val mtu = cached.substringBefore(' ').toIntOrNull()
            val at = cached.substringAfter(' ', "0").toLongOrNull() ?: 0L
            if (mtu != null && at > 0L && System.currentTimeMillis() - at < MTU_CACHE_MS) return mtu
            store.putRuntime(key, null)
        }

        // Native: one process runs the reachability gate + binary search.
        native?.run("mtu-search", timeoutMs = 30_000L)?.let { r ->
            val out = r.output.trim()
            if (out == "UNREACH") return cur
            if (out.startsWith("MTU ")) {
                val raw = out.removePrefix("MTU ").trim().toIntOrNull()
                if (raw != null) {
                    if (raw == 0) return cur // nothing fit: keep the current MTU
                    val mtu = clampMtu(raw, cur)
                    store.putRuntime(key, "$mtu ${System.currentTimeMillis()}")
                    return mtu
                }
            }
            // Unexpected output: the shell fallback decides.
        }
        return probeMtuViaShell(iface, cur)
    }

    private fun clampMtu(raw: Int, cur: Int): Int {
        // An MTU above what the modem or driver is configured for makes
        // packets vanish; below 1280 it breaks IPv6 and every sane tunnel.
        return if (cur >= MTU_MIN) raw.coerceIn(MTU_MIN, cur) else raw.coerceAtMost(cur)
    }

    /** Shell fallback: the pre-native probe loop, unchanged. */
    private suspend fun probeMtuViaShell(iface: String, cur: Int): Int {
        if (!shell.run("ping -c 1 -W 2 1.1.1.1 >/dev/null 2>&1").ok) return cur

        var lo = 1000
        var hi = 1472
        var best = 0
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            if (dfPingFits(mid)) {
                best = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        if (best == 0) return cur
        val raw = best + 28
        val mtu = clampMtu(raw, cur)
        store.putRuntime("mtu_cache_" + networkKey(iface) + "_" + operator(), "$mtu ${System.currentTimeMillis()}")
        return mtu
    }

    /** One DF probe, retried once: a lone lost packet must not shrink the search range. */
    private suspend fun dfPingFits(size: Int): Boolean {
        repeat(2) {
            if (shell.run("ping -M do -c 1 -W 1 -s $size 1.1.1.1 >/dev/null 2>&1").ok) return true
        }
        return false
    }

    /** SIM operator identity (MCC+MNC), so a carrier change invalidates the MTU cache. */
    private fun operator(): String = operatorCache ?: ""

    suspend fun refreshOperator() {
        operatorCache = shell.run("getprop gsm.sim.operator.numeric 2>/dev/null").output.trim().ifBlank { "" }
    }

    private companion object {
        const val MTU_CACHE_MS = 7 * 24 * 60 * 60 * 1000L
        const val MTU_MIN = 1280
    }
}
