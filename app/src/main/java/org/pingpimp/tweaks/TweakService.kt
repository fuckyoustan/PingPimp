package org.pingpimp.tweaks

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.pingpimp.MainActivity
import org.pingpimp.PingPimpApp
import org.pingpimp.R

/**
 * Keeps the tweak daemon alive. At boot it also runs the boot sequence before
 * the daemon loop. While it runs it shows a silent status notification that
 * names the preset Smart Auto is on; the Settings tab can hide that
 * notification, in which case the service steps out of the foreground and
 * keeps tuning without a status icon.
 */
class TweakService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var notifyJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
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
            stopSelf()
            return START_NOT_STICKY
        }
        val engine = (application as PingPimpApp).engine
        // Always enter the foreground first: a startForegroundService() start
        // demands it. When the user hides the status notification we step
        // right back out, so the contract is honoured without an icon.
        startForeground(NOTIF_ID, notification(null), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (engine.store.config.value.hideNotification) hideNotification()
        if (job?.isActive != true) {
            val boot = intent?.action == ACTION_BOOT
            job = scope.launch {
                if (boot) engine.boot()
                engine.runDaemon()
            }
        }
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
                            startForeground(
                                NOTIF_ID,
                                notification(if (auto) preset else null),
                                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                            )
                        }
                    }
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    /** Leaves the foreground and drops the status notification entirely. */
    private fun hideNotification() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
    }

    /** [autoPreset] names the preset Smart Auto currently runs, or null outside Smart Auto. */
    private fun notification(autoPreset: Preset?): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.tweak_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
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
        const val ACTION_BOOT = "org.pingpimp.BOOT"
        const val ACTION_STOP = "org.pingpimp.STOP"
        private const val ACTION_STOP_AND_WAIT = "org.pingpimp.STOP_AND_WAIT"
        private val stopMutex = Mutex()
        @Volatile private var stopWaiter: CompletableDeferred<Boolean>? = null
        @Volatile private var stopRequested = false
        private const val CHANNEL = "tweaks"
        private const val NOTIF_ID = 2

        fun start(ctx: Context, boot: Boolean = false) {
            stopRequested = false
            val i = Intent(ctx, TweakService::class.java)
            if (boot) i.action = ACTION_BOOT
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
