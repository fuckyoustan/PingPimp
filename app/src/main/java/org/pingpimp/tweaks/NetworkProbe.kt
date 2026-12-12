package org.pingpimp.tweaks

import java.io.File
import kotlin.math.abs
import org.pingpimp.root.NativeTweak
import org.pingpimp.root.Scripts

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
 * Read-only measurements of the active network, every one of them inside the
 * Rust binary: rule-based netlink route lookups, raw-socket ICMP, /proc and
 * /sys reads, in-process property access. No shell pipelines, no fallback -
 * when the binary cannot run, the probe reports its neutral value (offline,
 * zero, default) and the log already said why.
 */
class NetworkProbe(
    private val scripts: Scripts,
    private val store: SettingsStore,
    private val native: NativeTweak,
    private val selfPkg: String = "",
) {
    private var prevOutSegs = 0L
    private var prevRetransSegs = 0L
    private var operatorCache: String? = null

    /** Interface carrying the default route, or null when offline. */
    suspend fun defaultInterface(): String? {
        // Rule-based netlink lookup in the Rust binary (see route.rs): zero
        // spawns and it sees Android's per-network tables. An empty answer
        // (binary unusable, or truly offline) is reported as offline.
        val r = native.run("route") ?: return null
        return r.output.trim().lineSequence().firstOrNull { it.isNotEmpty() }
    }

    suspend fun networkKey(iface: String): String {
        val r = native.run("routedetails")
        val gw = r?.output?.let { Regex("gw=(\\S+)").find(it)?.groupValues?.get(1) } ?: "direct"
        return iface + "_" + gw.replace('.', '_').replace(':', '_')
    }

    suspend fun health(): LinkHealth {
        // Raw-socket ICMP in the binary (it falls back to the system ping
        // binary internally, still one native process).
        val r = native.run("health", "4", "2000", "1.1.1.1", timeoutMs = 20_000L) ?: return LinkHealth.DEAD
        val out = r.output
        if (out.contains("DEAD")) return LinkHealth.DEAD
        val rtt = Regex("rtt=(\\d+)").find(out)?.groupValues?.get(1)?.toIntOrNull()
        val loss = Regex("loss=(\\d+)").find(out)?.groupValues?.get(1)?.toIntOrNull()
        val jitter = Regex("jitter=(\\d+)").find(out)?.groupValues?.get(1)?.toIntOrNull()
        if (rtt != null && loss != null && jitter != null) return LinkHealth(rtt, loss, jitter)
        return LinkHealth.DEAD
    }

    /** Share of TCP segments retransmitted since the previous call, in percent. */
    suspend fun retransmitPercent(): Double {
        val r = native.run("retrans") ?: return 0.0
        val out = r.output
        val o = Regex("out=(\\d+)").find(out)?.groupValues?.get(1)?.toLongOrNull() ?: return 0.0
        val re = Regex("re=(\\d+)").find(out)?.groupValues?.get(1)?.toLongOrNull() ?: return 0.0
        val dOut = o - prevOutSegs
        val dRe = re - prevRetransSegs
        prevOutSegs = o
        prevRetransSegs = re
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
        // One `iw` pass in the binary; `iw` is a tiny C tool, so the old
        // dumpsys fallback (a full app_process runtime, tens of MB, every
        // adapt pass) stayed gone. Unavailable binary or missing values read
        // as "unknown", which the link score already covers.
        val r = native.run("wifilink", iface) ?: return WifiLink(0, 0)
        val rssi = Regex("rssi=(-?\\d+)").find(r.output)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val freq = Regex("freq=(\\d+)").find(r.output)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        return WifiLink(rssi, freq)
    }

    suspend fun snapshot(): NetSnapshot {
        val lines = scripts.run("snapshot").output.lines()
        fun field(prefix: String) = lines.firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)?.trim().orEmpty()
        return NetSnapshot(field("IF"), field("ROUTE"), field("VPN"), field("AP"))
    }

    /**
     * True when any interface is acting as a SoftAP / hotspot / P2P group
     * owner right now. One `iw dev` pass inside the binary (shared with the
     * tweak commands): `NOIW`, or `AP <iface...>` where an empty list means
     * no hotspot.
     */
    suspend fun anySoftAp(): Boolean {
        val r = native.run("softap", timeoutMs = 5_000L) ?: return false
        val out = r.output.trim()
        return out.startsWith("AP") && out.removePrefix("AP").trim().isNotEmpty()
    }

    /**
     * /proc oom_score_adj scan first (cheap), dumpsys only when ambiguous.
     * [selfPkg] rides along so the native `fg` command ignores the tuner's
     * own process: its foreground service keeps oom_score_adj == 0 long
     * after the app was swiped from recents, which used to pin Smart Auto
     * on the controller itself while the user was in another app.
     */
    suspend fun foregroundPackage(): String =
        scripts.run("fg", selfPkg).output.trim().lineSequence().firstOrNull().orEmpty()

    /**
     * Received bytes of [iface]. The kernel counter is a plain sysfs file, so the
     * app process reads it directly: no process spawn, no root shell. Some ROMs
     * block that read for app domains (SELinux); the first failure switches this
     * probe to the native `ifstat` for good instead of retrying every tick.
     */
    suspend fun rxBytes(iface: String): Long {
        if (directRx && IFACE_NAME.matches(iface)) {
            val v = runCatching {
                File("/sys/class/net/$iface/statistics/rx_bytes").readText().trim().toLong()
            }.getOrNull()
            if (v != null) return v
            directRx = false
        }
        return nativeStat(iface, "rx=")?.toLong() ?: 0L
    }

    @Volatile private var directRx = true

    suspend fun mtuOf(iface: String): Int = nativeStat(iface, "mtu=")?.toInt() ?: 1500

    suspend fun txQueueOf(iface: String): Int = nativeStat(iface, "txq=")?.toInt() ?: 0

    /** One `ifstat` round-trip returns rx/mtu/txq together; each reader picks its field. */
    private suspend fun nativeStat(iface: String, field: String): String? {
        val r = native.run("ifstat", iface) ?: return null
        return Regex("$field(-?\\d+)").find(r.output)?.groupValues?.get(1)
    }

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

        val r = native.run("mtu-search", timeoutMs = 30_000L) ?: return cur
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
        // Unexpected output: keep the current MTU, nothing is cached.
        return cur
    }

    private fun clampMtu(raw: Int, cur: Int): Int {
        // An MTU above what the modem or driver is configured for makes
        // packets vanish; below 1280 it breaks IPv6 and every sane tunnel.
        return if (cur >= MTU_MIN) raw.coerceIn(MTU_MIN, cur) else raw.coerceAtMost(cur)
    }

    /** SIM operator identity (MCC+MNC), so a carrier change invalidates the MTU cache. */
    private fun operator(): String = operatorCache ?: ""

    suspend fun refreshOperator() {
        // In-process __system_property_get inside the binary; no getprop spawn.
        operatorCache = native.run("getprop", "gsm.sim.operator.numeric")
            ?.output?.trim().orEmpty()
    }

    private companion object {
        val IFACE_NAME = Regex("[A-Za-z0-9_.:-]{1,15}")
        const val MTU_CACHE_MS = 7 * 24 * 60 * 60 * 1000L
        const val MTU_MIN = 1280
    }
}
