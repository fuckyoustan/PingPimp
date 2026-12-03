package org.pingpimp.tweaks

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import org.pingpimp.root.Shell
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class Profile(val fqLimit: Int, val fqFlows: Int, val txQueue: Int) {
    WEAK_NETWORK(256, 32, 1000),
    LOW_LATENCY(1024, 1024, 3000),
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

    suspend fun adapt(config: TweakConfig, vpn: String, ap: String = "") {
        val iface = probe.defaultInterface()
        if (iface == null) {
            if (profile != null) kernel.clearTrafficControl()
            profile = null
            pendingProfile = null
            _status.value = EngineStatus(autoActivity = activity)
            return
        }
        // The tethering interface is never tuned: an MTU or queue-length write
        // on the live SoftAP interface breaks association and DHCP of hotspot
        // clients on several drivers.
        val apIfaces = ap.split(' ').filter { it.isNotBlank() }.toSet()
        val ifaceIsAp = iface in apIfaces
        val health = probe.health()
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

        var txq = active.txQueue
        if (wifi.band == WifiBand.GHZ_2_4) txq += 1000
        if (wifi.band == WifiBand.GHZ_6) txq = txq.coerceAtMost(1500)

        val onVpn = vpn.split(' ').any { it.isNotBlank() && it == iface }
        var mtu = probe.mtuOf(iface)
        if (!onVpn && !ifaceIsAp) {
            val target = probe.probeMtu(iface)
            if (target != mtu) {
                shell.run("ip link set dev '$iface' mtu $target")
                mtu = target
            }
            shell.run("ip link set dev '$iface' txqueuelen $txq")
        }
        kernel.applyHwTweak(firewall, config.boosted)
        if (config.isOn(Toggle.TRAFFIC_CONTROL)) {
            kernel.initTrafficControl(activity?.id ?: "default", active.fqLimit, active.fqFlows)
        }
        if (config.isOn(Toggle.WIFI_LOW_JITTER)) kernel.setWifiLowJitter(true)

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
        if (found != Preset.GAME && speed > DOWNLOAD_BYTES_PER_SEC) found = Preset.DOWNLOAD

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

    fun reset() {
        activity = null
        candidate = null
    }

    private suspend fun applyActivity(act: Preset) {
        kernel.applyPreset(act)
        val tcp = when (act) {
            Preset.GAME -> kernel.setTcp("westwood", "bbr", "cubic")
            Preset.DOWNLOAD, Preset.STREAMING -> kernel.setTcp("bbr", "cubic", "reno")
            else -> kernel.setTcp("cubic", "bbr", "reno")
        }
        // Smart Auto owns the preset and TCP rows while it is on: keep the
        // stored values in step with what was just applied so the disabled
        // rows read the live state, and the manual setup resumes from it
        // when Smart Auto is turned off.
        store.update { it.copy(preset = act, tcpAlgo = tcp.orEmpty()) }
        when (act) {
            Preset.GAME -> {
                kernel.setNicOffloadOff(true)
                kernel.setIrqAffinity(true)
                kernel.setKsoftBoost(true)
                kernel.prioritizeRadioDaemons()
                kernel.initTrafficControl("game")
            }
            Preset.DOWNLOAD, Preset.STREAMING -> restoreHardware()
            else -> restoreHardware()
        }
    }

    private suspend fun restoreHardware() {
        kernel.setNicOffloadOff(false)
        kernel.setIrqAffinity(false)
        kernel.setKsoftBoost(false)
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
        val STREAMING = listOf("youtube", "netflix", "spotify", "twitch", "hotstar", "primevideo", "disney", "mxtech", "vlc", "music")
        val SOCIAL = listOf("whatsapp", "telegram", "instagram", "facebook", "twitter", "tiktok", "discord", "snapchat", "messenger")
        val BROWSING = listOf("chrome", "firefox", "browser", "opera", "brave", "edge")
        val GAME_PREFIXES = listOf(
            "com.tencent.ig", "com.pubg", "com.activision", "com.mobile.legends", "com.moonton",
            "com.garena", "com.supercell", "com.miHoYo", "com.HoYoverse", "com.epicgames", "com.riotgames",
        )
    }
}
