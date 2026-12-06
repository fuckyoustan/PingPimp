package org.pingpimp.tweaks

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import org.pingpimp.root.NativeTweak
import org.pingpimp.root.Shell
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A longer transmit queue only adds bufferbloat, so even the low-latency profile keeps it short. */
enum class Profile(val fqLimit: Int, val fqFlows: Int, val txQueue: Int) {
    WEAK_NETWORK(256, 32, 1000),
    LOW_LATENCY(1024, 1024, 500),
}

data class EngineStatus(
    val online: Boolean = false,
    val iface: String = "",
    val score: Int = 0,
    val rttMs: Int = 0,
    val lossPct: Int = 0,
    val rssi: Int = 0,
    val band: WifiBand = WifiBand.NONE,
    val profile: Profile? = null,
    val mtu: Int = 0,
    val autoActivity: Preset? = null,
)

/** Measures the link, picks a queue profile, and (in Smart Auto) maps the foreground app to a tweak set. */
class AdaptiveEngine(
    private val context: Context,
    private val shell: Shell,
    private val probe: NetworkProbe,
    private val kernel: KernelTuner,
    private val firewall: AppFirewall,
    private val log: TweakLog,
    private val store: SettingsStore,
    private val native: NativeTweak? = null,
) {
    private val _status = MutableStateFlow(EngineStatus())
    val status: StateFlow<EngineStatus> = _status.asStateFlow()

    private var pendingProfile: Profile? = null
    private var pendingCount = 0
    private var profile: Profile? = null

    private var lastRx = 0L
    private var lastRxAt = 0L
    private var candidate: Preset? = null
    private var candidateSince = 0L
    var activity: Preset? = null
        private set

    // --- adapt() throttling state -------------------------------------------
    private var cachedHealth: LinkHealth? = null
    private var healthAt = 0L
    private var lastHwAt = 0L
    private var lastTcKey: String? = null
    private var wifiPsIface: String? = null

    /**
     * Link measurement, cached at [HEALTH_INTERVAL_MS]. Called from the daemon OUTSIDE the
     * engine lock: the old code ran `ping -c 4` while holding the lock every 30 s, so every
     * user toggle and every network change waited behind a ping, and the radio was woken
     * far more often than the score actually needed.
     */
    suspend fun measureHealth() {
        val now = SystemClock.elapsedRealtime()
        if (cachedHealth == null || now - healthAt >= HEALTH_INTERVAL_MS) {
            cachedHealth = probe.health()
            healthAt = now
        }
    }

    suspend fun adapt(config: TweakConfig, vpn: String, ap: String = "") {
        val iface = probe.defaultInterface()
        if (iface == null) {
            if (profile != null) kernel.clearTrafficControl()
            profile = null
            pendingProfile = null
            // The qdisc was just torn down (or never existed): forget the
            // shaping key too, or a reconnect with the same
            // activity/profile/iface combination would look "already shaped"
            // and never rebuild it.
            lastTcKey = null
            _status.value = EngineStatus(autoActivity = activity)
            return
        }
        // The tethering interface is never tuned: an MTU or queue-length write
        // on the live SoftAP interface breaks association and DHCP of hotspot
        // clients on several drivers.
        val apIfaces = ap.split(' ').filter { it.isNotBlank() }.toSet()
        val ifaceIsAp = iface in apIfaces
        val health = cachedHealth ?: probe.health().also { cachedHealth = it; healthAt = SystemClock.elapsedRealtime() }
        val retrans = probe.retransmitPercent()
        val score = probe.score(health, retrans)
        val isWifi = iface.startsWith("wlan")
        val wifi = if (isWifi) probe.wifiLink(iface) else WifiLink(0, 0)

        val weak = score < 65 || (isWifi && wifi.rssi != 0 && wifi.rssi < -80)
        val wanted = if (weak) Profile.WEAK_NETWORK else Profile.LOW_LATENCY
        if (wanted == profile) {
            pendingProfile = null
        } else {
            if (wanted == pendingProfile) pendingCount++ else { pendingProfile = wanted; pendingCount = 1 }
            if (pendingCount >= 2 || profile == null) {
                profile = wanted
                pendingProfile = null
                log.add("Adaptive profile: ${wanted.name} (score $score)")
            }
        }
        val active = profile ?: wanted

        val onVpn = vpn.split(' ').any { it.isNotBlank() && it == iface }
        var mtu = probe.mtuOf(iface)
        if (!onVpn && !ifaceIsAp) {
            val target = probe.probeMtu(iface)
            if (target != mtu) {
                setLink(iface, "mtu", target)
                mtu = target
            }
            // adapt() is the single writer of the queue length and only writes
            // when the live value differs: the old code rewrote txqueuelen on
            // every tick with band adjustments on top (3000/4000 depending on
            // the band), which is pure bufferbloat on a low-latency profile.
            val txq = active.txQueue
            if (probe.txQueueOf(iface) != txq) {
                setLink(iface, "txqlen", txq)
            }
        }
        // RPS/XPS writes are idempotent: re-running the whole script every 30 s
        // was pure shell/iptables churn. Refresh every 5 minutes instead.
        val now = SystemClock.elapsedRealtime()
        if (lastHwAt == 0L || now - lastHwAt >= HW_INTERVAL_MS) {
            kernel.applyHwTweak(firewall, config.boosted)
            lastHwAt = now
        }
        if (config.isOn(Toggle.TRAFFIC_CONTROL)) {
            // Shape only when the combination that defines the shaper actually
            // changed: the old code tore down and rebuilt the qdisc on every
            // single tick, which both spammed the log and dropped the odd burst.
            val act = activity?.id ?: "default"
            val tcKey = "$act|${active.name}|$iface"
            if (tcKey != lastTcKey) {
                kernel.initTrafficControl(act, active.fqLimit, active.fqFlows)
                lastTcKey = tcKey
            }
        } else {
            lastTcKey = null
        }
        // power_save off is a per-interface state: once per interface is
        // enough, not a radio command every 30 seconds.
        if (config.isOn(Toggle.WIFI_LOW_JITTER) && wifiPsIface != iface) {
            kernel.setWifiLowJitter(true)
            wifiPsIface = iface
        }

        _status.value = EngineStatus(
            online = true, iface = iface, score = score, rttMs = health.rttMs, lossPct = health.lossPct,
            rssi = wifi.rssi, band = if (isWifi) wifi.band else WifiBand.NONE,
            profile = active, mtu = mtu, autoActivity = activity,
        )
    }

    /** One Smart Auto step. Returns the new activity when it changed, otherwise null. */
    suspend fun detect(): Preset? {
        val iface = probe.defaultInterface() ?: return null
        val now = SystemClock.elapsedRealtime()
        val rx = probe.rxBytes(iface)
        val speed = if (lastRxAt > 0 && now > lastRxAt) (rx - lastRx) * 1000 / (now - lastRxAt) else 0L
        lastRx = rx
        lastRxAt = now

        val fg = probe.foregroundPackage()
        var found = classify(fg)
        if (speed > DOWNLOAD_BYTES_PER_SEC) {
            // Sustained bulk receive beats the foreground class - including a
            // game that is patching or streaming assets: it needs throughput
            // tuning then, not the latency-tuned GAME set.
            found = Preset.DOWNLOAD
        }

        if (found != candidate) {
            candidate = found
            candidateSince = now
            return null
        }
        if (now - candidateSince < CONFIRM_MS || found == activity) return null
        activity = found
        log.add("Smart Auto: ${found.id} (${fg.ifEmpty { "no app" }})")
        applyActivity(found)
        return found
    }

    /** `ip link set`, natively: a sysfs write instead of a spawned tool. */
    private suspend fun setLink(iface: String, what: String, value: Int) {
        val r = native?.run("setlink", iface, what, value.toString())
        if (r == null) {
            val shellWhat = if (what == "txqlen") "txqueuelen" else what
            shell.run("ip link set dev '$iface' $shellWhat $value")
        }
    }

    fun reset() {
        activity = null
        candidate = null
        lastTcKey = null
    }

    private suspend fun applyActivity(act: Preset) {
        kernel.applyPreset(act)
        when (act) {
            Preset.GAME -> kernel.setTcp("westwood", "bbr", "cubic")
            Preset.DOWNLOAD, Preset.STREAMING -> kernel.setTcp("bbr", "cubic", "reno")
            else -> kernel.setTcp("cubic", "bbr", "reno")
        }
        // Smart Auto deliberately does NOT persist preset/TCP picks into the
        // stored config: they are live-only, the user's manual rows keep their
        // values, and turning Smart Auto off re-applies the stored setup
        // (see setAutoMode). The old store.update made Smart Auto overwrite
        // manual choices silently.
        when (act) {
            Preset.GAME -> {
                kernel.setNicOffloadOff(true)
                kernel.setIrqAffinity(true)
                kernel.setKsoftBoost(true)
                kernel.prioritizeRadioDaemons(true)
                shapeNow("game")
            }
            else -> restoreHardware()
        }
    }

    /** Shape immediately (Smart Auto activity change), and remember the key so the next adapt() does not repeat it. */
    private suspend fun shapeNow(activityId: String) {
        if (!store.config.value.isOn(Toggle.TRAFFIC_CONTROL)) return
        val active = profile ?: Profile.LOW_LATENCY
        kernel.initTrafficControl(activityId, active.fqLimit, active.fqFlows)
        lastTcKey = "$activityId|${active.name}|${probe.defaultInterface().orEmpty()}"
    }

    private suspend fun restoreHardware() {
        val c = store.config.value
        // Manual toggles win: a tweak the user turned on themselves stays on
        // when Smart Auto leaves game mode. Previously this silently reverted
        // the kernel state while the UI still showed the toggle as "on".
        if (!c.isOn(Toggle.NIC_OFFLOAD_OFF)) kernel.setNicOffloadOff(false)
        if (!c.isOn(Toggle.IRQ_AFFINITY)) kernel.setIrqAffinity(false)
        if (!c.isOn(Toggle.KSOFT_BOOST)) kernel.setKsoftBoost(false)
        kernel.prioritizeRadioDaemons(false)
    }

    private fun classify(pkg: String): Preset {
        if (pkg.isEmpty() || pkg == context.packageName) return Preset.DEFAULT
        val lower = pkg.lowercase()
        if (isGame(pkg)) return Preset.GAME
        return when {
            STREAMING.any { lower.contains(it) } -> Preset.STREAMING
            SOCIAL.any { lower.contains(it) } -> Preset.SOCIAL
            BROWSING.any { lower.contains(it) } -> Preset.BROWSING
            else -> Preset.DEFAULT
        }
    }

    @Suppress("DEPRECATION")
    private fun isGame(pkg: String): Boolean {
        if (GAME_PREFIXES.any { pkg.startsWith(it) }) return true
        val info = runCatching { context.packageManager.getApplicationInfo(pkg, 0) }.getOrNull() ?: return false
        return info.category == ApplicationInfo.CATEGORY_GAME || (info.flags and ApplicationInfo.FLAG_IS_GAME) != 0
    }

    private companion object {
        const val DOWNLOAD_BYTES_PER_SEC = 512_000L
        const val CONFIRM_MS = 5_000L
        const val HEALTH_INTERVAL_MS = 60_000L
        const val HW_INTERVAL_MS = 300_000L
        val STREAMING = listOf("youtube", "netflix", "spotify", "twitch", "hotstar", "primevideo", "disney", "mxtech", "vlc", "music")
        val SOCIAL = listOf("whatsapp", "telegram", "instagram", "facebook", "twitter", "tiktok", "discord", "snapchat", "messenger")
        val BROWSING = listOf("chrome", "firefox", "browser", "opera", "brave", "edge")
        val GAME_PREFIXES = listOf(
            "com.tencent.ig", "com.pubg", "com.activision", "com.mobile.legends", "com.moonton",
            "com.garena", "com.supercell", "com.miHoYo", "com.HoYoverse", "com.epicgames", "com.riotgames",
        )
    }
}
