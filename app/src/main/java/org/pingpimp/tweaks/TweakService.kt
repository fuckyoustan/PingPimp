package org.pingpimp.tweaks

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import org.pingpimp.ipc.DaemonException
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.pingpimp.MainActivity
import org.pingpimp.PingPimpApp
import org.pingpimp.R

class TweakService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var notifyJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Clear the stop latch when the ordered start is delivered. Clearing it
        // while queuing the intent lets an older pending STOP overwrite it.
        if (intent?.action == ACTION_START || intent?.action == ACTION_BOOT) {
            TweakService.stopRequested = false
        }
        if (TweakService.stopRequested && intent?.action != ACTION_STOP_AND_WAIT) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP_AND_WAIT) {
            scope.launch {
                TweakService.stopRequested = true
                job?.cancelAndJoin()
                job = null
                notifyJob?.cancelAndJoin()
                notifyJob = null
                stopForeground(STOP_FOREGROUND_REMOVE)
                TweakService.stopWaiter?.complete(true)
                TweakService.stopWaiter = null
                stopSelfResult(startId)
            }
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP) {
            TweakService.stopRequested = true
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        val engine = (application as PingPimpApp).engine
        // Always enter the foreground first: a startForegroundService() start
        // demands it. The "hidden" mode no longer steps back out - see
        // hideNotification() below.
        promoteForeground(notification(null))
        if (engine.store.config.value.hideNotification) hideNotification()
        if (job?.isActive != true) launchDaemon(intent?.action == ACTION_BOOT)
        if (TweakService.stopWaiter?.isCompleted == true) TweakService.stopWaiter = null
        if (notifyJob?.isActive != true) {
            notifyJob = scope.launch {
                // Follow the hide toggle and the announced preset live: the
                // notification only gets re-posted when its content really
                // changed, not on every status tick.
                combine(engine.status, engine.store.config) { s, c ->
                    Triple(c.hideNotification, c.autoMode, s.autoActivity ?: c.preset)
                }.distinctUntilChanged().collect { (hidden, auto, preset) ->
                    if (hidden) {
                        hideNotification()
                    } else {
                        runCatching {
                            promoteForeground(notification(if (auto) preset else null))
                        }
                    }
                }
            }
        }
        return START_STICKY
    }

    private fun launchDaemon(boot: Boolean) {
        val app = application as PingPimpApp
        val engine = app.engine
        job = scope.launch {
            daemonRunning = true
            val events = launch {
                while (isActive) {
                    val state = withTimeoutOrNull(5000L) { app.daemon.events.first { it.type == "state" }.body }
                    try {
                        engine.acceptState(state ?: app.daemon.request("status", timeoutMs = 5000L))
                    } catch (_: DaemonException) { }
                }
            }
            try {
                var needsBoot = boot
                app.daemon.connected.collectLatest { connected ->
                    if (!connected) return@collectLatest
                    val session = app.daemon.sessionId
                    try {
                        if (!app.daemon.execute("tuning", listOf("start"), 10000).ok) return@collectLatest
                        if (needsBoot) engine.boot()
                        needsBoot = false
                        engine.runDaemon()
                    } finally {
                        withContext(NonCancellable) {
                            if (app.daemon.sessionId === session) app.daemon.execute("tuning", listOf("stop"), 5000)
                        }
                    }
                }
            } finally {
                events.cancel()
                daemonRunning = false
            }
        }
    }

    /**
     * Swiping PingPimp from recents removes the task, not this service: a
     * foreground service keeps the process - and the tuning daemon - alive
     * through the swipe. The engine job still gets a health check here so a
     * dead loop (not only a dead process) cannot leave the tweaks frozen
     * after the task is gone.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!TweakService.stopRequested && job?.isActive != true) launchDaemon(boot = false)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    /**
     * Hides the status notification without leaving the foreground: the old
     * stopForeground() made the process killable the moment the task was
     * swiped from recents, which silently ended tuning on hidden-notification
     * setups. A min-importance channel shows no status bar icon and keeps the
     * daemon running through the swipe (Android 13+ still lists it under
     * "active apps", which is the honest price of an immortal tuner).
     */
    private fun hideNotification() {
        runCatching {
            promoteForeground(notification(null, silent = true))
        }
    }

    /** The typed overload was added in API 29; keep the minSdk 26 path callable. */
    private fun promoteForeground(value: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, value, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, value)
        }
    }

    /** [autoPreset] names the preset Smart Auto currently runs, or null outside Smart Auto. */
    private fun notification(autoPreset: Preset?, silent: Boolean = false): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        val channel = if (silent) CHANNEL_SILENT else CHANNEL
        nm.createNotificationChannel(
            NotificationChannel(
                channel,
                getString(R.string.tweak_channel),
                if (silent) NotificationManager.IMPORTANCE_MIN else NotificationManager.IMPORTANCE_LOW,
            ),
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_power)
            .setContentTitle(getString(R.string.tweak_title))
            .apply { autoPreset?.let { setContentText(getString(R.string.notif_auto_preset, getString(it.label()))) } }
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    private fun Preset.label(): Int = when (this) {
        Preset.DEFAULT -> R.string.preset_default
        Preset.GAME -> R.string.preset_game
        Preset.DOWNLOAD -> R.string.preset_download
        Preset.STREAMING -> R.string.preset_streaming
        Preset.SOCIAL -> R.string.preset_social
        Preset.BROWSING -> R.string.preset_browsing
        Preset.OUTDOOR -> R.string.preset_outdoor
    }

    companion object {
        private const val ACTION_START = "org.pingpimp.START"
        const val ACTION_BOOT = "org.pingpimp.BOOT"
        const val ACTION_STOP = "org.pingpimp.STOP"
        private const val ACTION_STOP_AND_WAIT = "org.pingpimp.STOP_AND_WAIT"
        private val stopMutex = Mutex()
        @Volatile private var stopWaiter: CompletableDeferred<Boolean>? = null
        @Volatile private var stopRequested = false

        @Volatile var daemonRunning = false
            private set

        private const val CHANNEL = "tweaks"
        private const val CHANNEL_SILENT = "tweaks_silent"
        private const val NOTIF_ID = 2

        fun start(ctx: Context, boot: Boolean = false) {
            val i = Intent(ctx, TweakService::class.java)
            i.action = if (boot) ACTION_BOOT else ACTION_START
            ctx.startForegroundService(i)
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, TweakService::class.java).setAction(ACTION_STOP))
        }

        /** Stops and joins the daemon before the caller begins a restore operation. */
        suspend fun stopAndWait(ctx: Context): Boolean = stopMutex.withLock {
            val waiter = CompletableDeferred<Boolean>()
            stopWaiter = waiter
            try {
                ctx.startService(Intent(ctx, TweakService::class.java).setAction(ACTION_STOP_AND_WAIT))
            } catch (_: Exception) {
                stopWaiter = null
                return@withLock false
            }
            return withTimeoutOrNull(10_000L) { waiter.await() } == true
        }
    }
}
