package org.pingpimp.merge

import org.pingpimp.MainActivity
import org.pingpimp.R

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.service.quicksettings.TileService
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import org.pingpimp.PingPimpApp
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Captures all traffic with a TUN and hands it to the native engine, which re-dials every flow over
 * Wi-Fi, mobile data or Ethernet. The app itself is excluded from the VPN, so the engine's own
 * sockets (pinned to a specific network) leave the phone directly.
 */
class MergeVpnService : VpnService() {

    companion object {
        const val ACTION_START = "org.netmerge.android.START"
        const val ACTION_STOP = "org.netmerge.android.STOP"
        const val ACTION_BOOT = "org.netmerge.android.BOOT"
        private const val TAG = "NetMerge"
        private const val CHANNEL = "status"
        private const val NOTIF_ID = 1
        private const val MTU = 9000

        /** How long to wait for the first network before bringing the VPN up anyway. */
        private const val NETWORK_WAIT_MS = 3000L
        private const val ACTION_STOP_AND_WAIT = "org.netmerge.android.STOP_AND_WAIT"
        private val stopMutex = Mutex()
        @Volatile private var stopWaiter: CompletableDeferred<Boolean>? = null

        val running: Boolean get() = Engine.running

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, MergeVpnService::class.java).setAction(ACTION_START))
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, MergeVpnService::class.java).setAction(ACTION_STOP))
        }

        /** Stops capture and waits until shutdown has closed the VPN descriptor. */
        suspend fun stopAndWait(ctx: Context): Boolean = stopMutex.withLock {
            val waiter = CompletableDeferred<Boolean>()
            stopWaiter = waiter
            try {
                ctx.startService(Intent(ctx, MergeVpnService::class.java).setAction(ACTION_STOP_AND_WAIT))
            } catch (_: Exception) {
                stopWaiter = null
                return@withLock false
            }
            val stopped = withTimeoutOrNull(10_000L) { waiter.await() } == true
            if (!stopped) stopWaiter = null
            stopped
        }
    }

    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }

    /**
     * Tells the engine which app owns a connection, so one app's connections are spread over the
     * networks together (a store opens only two or three downloads; placed one by one they
     * often all land on the same network). -1 means unknown, and the engine then groups by server.
     */
    private val ownerResolver = object : netmerge.OwnerResolver {
        override fun ownerUid(proto: Long, srcIP: String, srcPort: Long, dstIP: String, dstPort: Long): Long {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return -1
            return try {
                connectivity.getConnectionOwnerUid(
                    proto.toInt(),
                    InetSocketAddress(InetAddress.getByName(srcIP), srcPort.toInt()),
                    InetSocketAddress(InetAddress.getByName(dstIP), dstPort.toInt()),
                ).toLong()
            } catch (e: Exception) {
                -1
            }
        }
    }

    private var tun: ParcelFileDescriptor? = null
    private var tracker: NetworkTracker? = null
    private var ticks = 0
    private val main = Handler(Looper.getMainLooper())

    /**
     * Set once any native engine call has thrown. The library loads lazily, so
     * a broken load surfaces as an Error (UnsatisfiedLinkError /
     * NoClassDefFoundError), not an Exception; without this latch every call
     * would crash the process again, and START_STICKY would restart the service
     * straight back into the same crash: the app could not be reopened.
     */
    @Volatile private var engineBroken = false

    /**
     * Runs one native engine call. A failure marks the engine broken for this
     * run and the service shuts itself down cleanly instead of force-closing
     * the whole app.
     */
    private fun <T> native(fallback: T, call: () -> T): T = try {
        call()
    } catch (t: Throwable) {
        if (!engineBroken) {
            engineBroken = true
            Log.e(TAG, "netmerge engine call failed; stopping the service", t)
        }
        fallback
    }

    /**
     * Hotspot guard: a full-tunnel capture under a live SoftAP breaks the
     * tethered data path on several devices (tethering DNS is forwarded by
     * the phone's own resolver, which the capture reroutes). While any AP
     * interface is up the capture pauses; it resumes on its own once sharing
     * stops. [tetherPaused] distinguishes our pause from the engine's own
     * auto-pause, so the two never fight over resuming.
     */
    @Volatile private var tetherPaused = false
    private val tetherScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val refresh = object : Runnable {
        override fun run() {
            native(Unit) { Engine.sample() }
            if (engineBroken) {
                shutdown()
                return
            }
            if (ticks++ % 2 == 0) updateNotification()
            if (ticks % 30 == 1) checkTethering()
            val phase = Engine.phase.value
            if (!tetherPaused) {
                when (native(0L) { netmerge.Netmerge.autoTick(phase == Engine.Phase.ON) }.toInt()) {
                    1 -> if (phase == Engine.Phase.ON) pauseCapture()
                    2 -> if (phase == Engine.Phase.PAUSED) resumeCapture()
                }
            }
            if (engineBroken) {
                shutdown()
                return
            }
            main.postDelayed(this, 1000)
        }
    }
    private val establishAnyway = Runnable { establish() }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_AND_WAIT) {
            shutdown()
            stopWaiter?.complete(Engine.phase.value == Engine.Phase.OFF)
            stopWaiter = null
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP) {
            runCatching { netmerge.Netmerge.autoUserSet(false) }
            shutdown()
            return START_NOT_STICKY
        }
        // ACTION_START, or the system starting us for always-on VPN (action android.net.VpnService).
        goForeground()
        if (Engine.phase.value == Engine.Phase.OFF) begin(intent?.action == ACTION_BOOT)
        return START_STICKY
    }

    /**
     * Starts tracking networks first and brings the TUN up once at least one is known. Bringing
     * it up with no networks makes every app's first connections fail (and Android briefly marks
     * the VPN as having no internet), which is what made merging sometimes not work right after
     * switching it on.
     */
    private fun begin(fromBoot: Boolean) {
        Engine.setPhase(Engine.Phase.STARTING)
        Engine.loadSettings(this)
        requestTileUpdate()
        native(Unit) { netmerge.Netmerge.startMonitor() }
        main.removeCallbacks(refresh)
        main.post(refresh)
        tetherPaused = false
        // At boot, with pausing by itself on, merging waits until two networks work, like the PC
        // version at sign-in. A tap (or the system's always-on VPN) starts it right away.
        val wait = fromBoot && Engine.autoPause.value
        if (fromBoot) native(Unit) { netmerge.Netmerge.autoStart() } else native(Unit) { netmerge.Netmerge.autoUserSet(true) }
        if (engineBroken) {
            // The native engine is unusable (bad library, broken environment): unwind
            // instead of crashing, so the app itself stays alive and reopenable.
            shutdown()
            return
        }
        val t = NetworkTracker(this) { nets -> main.post { onNetworks(nets) } }
        tracker = t
        t.start()
        if (wait) {
            Engine.setPhase(Engine.Phase.PAUSED)
            updateNotification()
            requestTileUpdate()
        } else {
            main.postDelayed(establishAnyway, NETWORK_WAIT_MS)
        }
    }

    private fun establish() {
        main.removeCallbacks(establishAnyway)
        if (Engine.phase.value != Engine.Phase.STARTING || tun != null) return
        val nets = tracker?.current().orEmpty()

        val builder = Builder()
            .setSession(getString(R.string.app_name))
            .setMtu(MTU)
            .addAddress("198.18.0.1", 24)
            .addRoute("0.0.0.0", 0)
            // DNS goes into the TUN like everything else and is balanced over all networks.
            .addDnsServer("1.1.1.1")
            .addDnsServer("8.8.8.8")
            .addDisallowedApplication(packageName)
            .setConfigureIntent(
                PendingIntent.getActivity(
                    this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)
        if (nets.isNotEmpty()) builder.setUnderlyingNetworks(nets.map { it.network }.toTypedArray())
        // IPv6: a ULA so apps still prefer IPv4 on dual-stack sites (see upstream tun.go).
        runCatching {
            builder.addAddress("fd6e:6d65:7267::1", 64)
            builder.addRoute("::", 0)
            builder.addDnsServer("2606:4700:4700::1111")
        }.onFailure { Log.w(TAG, "IPv6 not captured", it) }

        val pfd = try {
            builder.establish()
        } catch (e: Exception) {
            Log.e(TAG, "establish failed", e)
            null
        }
        if (pfd == null) {
            // Not prepared (permission revoked) or another VPN took over.
            shutdown()
            return
        }
        tun = pfd
        pushNetworks(nets)
        try {
            // The engine owns the descriptor from here and closes it in stop().
            netmerge.Netmerge.setOwnerResolver(ownerResolver)
            netmerge.Netmerge.start(pfd.detachFd().toLong(), MTU.toLong())
        } catch (e: Throwable) {
            // Throwable, not Exception: a failed lazy library load raises
            // UnsatisfiedLinkError/NoClassDefFoundError, and a Rust panic is
            // rethrown as a RuntimeException - all must unwind cleanly.
            Log.e(TAG, "engine start failed", e)
            shutdown()
            return
        }
        Engine.setPhase(Engine.Phase.ON)
        requestTileUpdate()
    }

    /** Stops capturing but keeps watching the networks. Traffic goes back to the system's own path. */
    private fun pauseCapture() {
        native(Unit) { netmerge.Netmerge.pause() }
        runCatching { tun?.close() }
        tun = null
        Engine.setPhase(Engine.Phase.PAUSED)
        updateNotification()
        requestTileUpdate()
    }

    /**
     * Polls (every 30 s) whether a SoftAP / hotspot interface is live and
     * pauses or resumes the capture accordingly. Level-triggered: a capture
     * that turns ON while sharing is already active is also paused on the
     * next check. Runs the shell probe off the main thread; the decision
     * itself stays on the main handler so it can never interleave with
     * [refresh].
     */
    private fun checkTethering() {
        val shell = (application as? PingPimpApp)?.shell ?: return
        tetherScope.launch {
            val out = shell.run("iw dev 2>/dev/null", timeoutMs = 5_000L).output
            val softAp = out.lineSequence()
                .mapNotNull { Regex("^\\s*type\\s+(\\S+)\\s*$").find(it)?.groupValues?.get(1) }
                .any { it == "AP" || it == "AP_VLAN" || it == "P2P-GO" }
            main.post {
                val phase = Engine.phase.value
                if (softAp) {
                    if (phase == Engine.Phase.ON) {
                        tetherPaused = true
                        Log.i(TAG, "SoftAP active: pausing capture so hotspot clients keep their path")
                        pauseCapture()
                    }
                } else if (tetherPaused && phase == Engine.Phase.PAUSED) {
                    tetherPaused = false
                    Log.i(TAG, "SoftAP gone: resuming capture")
                    resumeCapture()
                }
            }
        }
    }

    private fun resumeCapture() {
        Engine.setPhase(Engine.Phase.STARTING)
        establish()
    }

    private fun onNetworks(nets: List<NetworkTracker.Tracked>) {
        when (Engine.phase.value) {
            Engine.Phase.OFF -> return
            Engine.Phase.STARTING -> {
                pushNetworks(nets)
                if (nets.isNotEmpty()) establish()
            }
            Engine.Phase.ON, Engine.Phase.PAUSED -> {
                pushNetworks(nets)
                updateNotification()
            }
        }
    }

    private fun pushNetworks(nets: List<NetworkTracker.Tracked>) {
        val arr = JSONArray()
        for (n in nets) {
            arr.put(
                JSONObject()
                    .put("name", n.name)
                    .put("handle", n.network.networkHandle.toString())
                    .put("v4", n.v4)
                    .put("v6", n.v6)
                    .put("downKbps", n.downKbps),
            )
        }
        runCatching { netmerge.Netmerge.setNetworks(arr.toString()) }
            .onFailure { Log.e(TAG, "setNetworks", it) }
        // Tells the system which networks we really use (metering, status bar icons). An empty
        // array would mean "no connectivity"; null means "follow the default network".
        if (tun != null) {
            setUnderlyingNetworks(if (nets.isEmpty()) null else nets.map { it.network }.toTypedArray())
        }
    }

    private fun shutdown() {
        main.removeCallbacks(refresh)
        main.removeCallbacks(establishAnyway)
        tetherScope.cancel()
        tetherPaused = false
        if (Engine.phase.value != Engine.Phase.OFF) native(Unit) { netmerge.Netmerge.stop() }
        native(Unit) { netmerge.Netmerge.setOwnerResolver(null) }
        Engine.setPhase(Engine.Phase.OFF)
        tracker?.stop()
        tracker = null
        runCatching { tun?.close() }
        tun = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        requestTileUpdate()
        // A fresh START retries the engine (it may load fine after an update or
        // a reboot); a broken engine never loops because this stop is clean.
        engineBroken = false
    }

    override fun onRevoke() {
        // Another VPN started or the user turned us off in Settings.
        shutdown()
    }

    override fun onDestroy() {
        if (Engine.phase.value != Engine.Phase.OFF) shutdown()
        super.onDestroy()
    }

    private fun requestTileUpdate() {
        TileService.requestListeningState(this, ComponentName(this, MergeTileService::class.java))
    }

    // --- notification ---

    private fun goForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW),
        )
        val n = buildNotification(getString(R.string.notif_waiting))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // systemExempted covers active VPN apps; fall back to specialUse if the system disagrees.
            try {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
            } catch (e: SecurityException) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            }
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun buildNotification(text: String, title: String = getString(R.string.notif_title)): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, MergeVpnService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_merge)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, getString(R.string.stop), stop).build())
            .build()
    }

    private fun updateNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Engine.phase.value == Engine.Phase.PAUSED) {
            nm.notify(NOTIF_ID, buildNotification(getString(R.string.notif_paused), getString(R.string.notif_paused_title)))
            return
        }
        if (Engine.phase.value != Engine.Phase.ON) return
        val stats = Engine.stats.value
        val text = if (stats.isEmpty()) getString(R.string.notif_waiting)
        else stats.joinToString("\n") { "${it.name}: ${Stats.rate(it.rateIn + it.rateOut)} · ${it.status}" }
        nm.notify(NOTIF_ID, buildNotification(text))
    }
}
