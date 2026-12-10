package org.pingpimp.tweaks

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import org.pingpimp.root.NativeTweak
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
    private val probe: NetworkProbe,
    private val kernel: KernelTuner,
    private val firewall: AppFirewall,
    private val log: TweakLog,
    private val store: SettingsStore,
    private val native: NativeTweak,
) {
    private val _status = MutableStateFlow(EngineStatus())
    val status: StateFlow<EngineStatus> = _status.asStateFlow()

    private var pendingProfile: Profile? = null
    private var pendingCount = 0
    private var profile: Profile? = null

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
            // The key is the shaper's identity, not the activity label: every
            // non-game activity maps to the same qdisc parameters, so a
            // social -> default switch (or a manual preset apply) is NOT a
            // rebuild - the kernel tree is already exactly right for it.
            val tcKey = "${shaperKeyOf(activity)}|${active.name}|$iface"
            if (tcKey != lastTcKey) {
                kernel.initTrafficControl(shaperKeyOf(activity), active.fqLimit, active.fqFlows)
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

    /**
     * One throughput sample per daemon tick: a single `ifstat` read through
     * the default-route interface. Cheap enough to run every ~15 s so the
     * bulk-transfer window in [detect] has full resolution; the heavy
     * foreground probe keeps its slower cadence.
     *
     * A delta is only a rate while the counter, the interface and the clock
     * all stay comparable: a VPN coming up or down, a wifi->data handover, a
     * driver counter reset, or a sampling gap longer than the window (the
     * screen-off stretch) each make `rx - lastRx` mean nothing, so the base
     * restarts and the window is dropped instead of recording garbage.
     */
    suspend fun sampleThroughput() {
        val iface = probe.defaultInterface() ?: return
        val now = SystemClock.elapsedRealtime()
        val rx = probe.rxBytes(iface)
        val span = now - rxBaseAt
        if (iface != rxIface || rx < rxBase || span <= 0 || span > RATE_GAP_RESET_MS) {
            rxIface = iface
            rxBase = rx
            rxBaseAt = now
            rateSamples.clear()
            return
        }
        rateSamples.addLast(RateSample(span, rx - rxBase))
        rxBase = rx
        rxBaseAt = now
        while (rateSamples.size > 1 && rateSamples.sumOf { it.spanMs } > RATE_WINDOW_MS) {
            rateSamples.removeFirst()
        }
    }

    /** Sustained receive rate over the window, in bytes per second. */
    private fun sustainedRateBps(): Long {
        if (rateSamples.isEmpty()) return 0L
        val span = rateSamples.sumOf { it.spanMs }
        if (span <= 0) return 0L
        return rateSamples.sumOf { it.bytes } * 1000 / span
    }

    /** One Smart Auto step. Returns the new activity when it changed, otherwise null. */
    suspend fun detect(): Preset? {
        if (probe.defaultInterface() == null) return null
        val now = SystemClock.elapsedRealtime()
        val fg = probe.foregroundPackage()
        val rate = sustainedRateBps()
        // The foreground app's own class wins before any rate math runs.
        val fgClass = classify(fg)
        // Hysteresis: entering bulk mode needs ENTER_BPS sustained across the
        // window, staying in it only EXIT_BPS, so a bursty download does not
        // flap the label on and off around a single threshold. Sustained bulk
        // receive still beats a foreground class that is not throughput-native
        // - including a game that is patching or streaming assets: it needs
        // throughput tuning then, not the latency-tuned GAME set.
        //
        // STREAMING is throughput-native and therefore exempt: a 480p+ video
        // sustains ~0.5 Mbit/s BY DESIGN, so the rate is evidence of streaming,
        // not of a download. That was exactly the YouTube misdetection the
        // user reported: 175 KB/s of perfectly normal streaming flipped the
        // preset to download and made the label flap between the two as the
        // rate crossed the hysteresis band.
        //
        // And bulk only overrides a foreground class that exists: when the
        // user is inside PingPimp itself (or no app could be resolved),
        // background traffic - sync, store updates, media auto-download -
        // must not flip the preset to download. That is exactly what used to
        // happen: the controller's foreground service pinned the foreground
        // probe at org.pingpimp while ~129 KB/s of background traffic
        // switched Smart Auto to the download set.
        val realAppInFront = fg.isNotEmpty() && fg != context.packageName
        val bulk = realAppInFront && fgClass != Preset.STREAMING &&
            (if (activity == Preset.DOWNLOAD) rate >= EXIT_BPS else rate >= ENTER_BPS)
        val found = if (bulk) Preset.DOWNLOAD else fgClass

        if (found != candidate) {
            candidate = found
            candidateSince = now
            return null
        }
        if (now - candidateSince < CONFIRM_MS || found == activity) return null
        activity = found
        // The notification names the Smart Auto preset, and status only
        // re-emitted from adapt() used to leave the label a full adapt cycle
        // (45-120 s) behind the switch; push it the moment it changes.
        _status.value = _status.value.copy(autoActivity = activity)
        // The measured rate rides along in the log line: when bulk mode does
        // NOT trigger, the next report shows real numbers to debug with
        // instead of a silent absence (the same lesson as the qdisc
        // refusals: silent failures are unfixable failures).
        log.add(
            if (found == Preset.DOWNLOAD) "Smart Auto: download (sustained ${rate / 1024} KB/s, ${fg.ifEmpty { "no app" }})"
            else "Smart Auto: ${found.id} (${fg.ifEmpty { "no app" }})"
        )
        applyActivity(found)
        return found
    }

    /** `ip link set`, natively: a sysfs write inside the Rust binary instead of a spawned tool. */
    private suspend fun setLink(iface: String, what: String, value: Int) {
        native.run("setlink", iface, what, value.toString())
    }

    fun reset() {
        activity = null
        candidate = null
        lastTcKey = null
        rxIface = null
        rxBase = 0L
        rxBaseAt = 0L
        rateSamples.clear()
        // Same reason as in detect(): without this the notification keeps
        // naming the last Smart Auto activity until the next adapt() pass.
        _status.value = _status.value.copy(autoActivity = null)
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

    /** Shape immediately (Smart Auto activity change or a user toggle), and remember the key so the next adapt() does not repeat it. [activityId] is the shaper key - every non-game activity shapes identically, so callers pass "game" or "default". */
    suspend fun shapeNow(activityId: String) {
        if (!store.config.value.isOn(Toggle.TRAFFIC_CONTROL)) return
        val active = profile ?: Profile.LOW_LATENCY
        kernel.initTrafficControl(activityId, active.fqLimit, active.fqFlows)
        lastTcKey = "$activityId|${active.name}|${probe.defaultInterface().orEmpty()}"
    }

    /** The shaper's kernel identity: only GAME gets its own qdisc parameters, every other activity shapes the same tree. */
    private fun shaperKeyOf(act: Preset?): String = if (act == Preset.GAME) "game" else "default"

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
        // Bulk-transfer detection. The old one-shot check needed a single
        // ~30 s sample to clear 512 KB/s (4 Mbit/s): on a weak link a real
        // download never reaches that, and a bursty one oscillates around the
        // line and flaps the candidate reset forever. The windowed rate with
        // hysteresis catches ~0.5 Mbit/s sustained (weak-link downloads) while
        // music streaming and feed scrolling stay below the entry bar - and
        // video streaming apps are exempt in detect() precisely because their
        // normal rate lives around this line.
        const val ENTER_BPS = 64_000L
        const val EXIT_BPS = 16_000L
        const val RATE_WINDOW_MS = 90_000L
        const val RATE_GAP_RESET_MS = 90_000L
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

    /** One per-tick rx delta with the span it accumulated over. */
    private class RateSample(val spanMs: Long, val bytes: Long)
    private val rateSamples = ArrayDeque<RateSample>()
    private var rxIface: String? = null
    private var rxBase = 0L
    private var rxBaseAt = 0L
}
