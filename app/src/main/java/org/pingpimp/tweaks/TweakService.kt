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
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.pingpimp.MainActivity
import org.pingpimp.PingPimpApp
import org.pingpimp.R

/** Keeps the tweak daemon alive. At boot it also runs the boot sequence before the daemon loop. */
class TweakService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIF_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (job?.isActive != true) {
            val engine = (application as PingPimpApp).engine
            val boot = intent?.action == ACTION_BOOT
            job = scope.launch {
                if (boot) engine.boot()
                engine.runDaemon()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.tweak_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_power)
            .setContentTitle(getString(R.string.tweak_title))
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val ACTION_BOOT = "org.pingpimp.BOOT"
        const val ACTION_STOP = "org.pingpimp.STOP"
        private const val CHANNEL = "tweaks"
        private const val NOTIF_ID = 2

        fun start(ctx: Context, boot: Boolean = false) {
            val i = Intent(ctx, TweakService::class.java)
            if (boot) i.action = ACTION_BOOT
            ctx.startForegroundService(i)
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, TweakService::class.java).setAction(ACTION_STOP))
        }
    }
}
