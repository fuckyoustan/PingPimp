package org.pingpimp

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.pingpimp.tweaks.TweakService

/**
 * Safety net for the tweak daemon: while "run in background" is on, an
 * inexact allow-while-idle alarm checks every 15 minutes that the engine
 * loop is alive and restarts the service when it is not.
 *
 * START_STICKY already covers most process kills, but not the cases this
 * receiver exists for: OEM task killers (MIUI and friends) that stop the
 * sticky restart, and a service left alive with a dead engine job. On
 * Android 12+ the background foreground-service start may still be refused
 * on a frozen app - which is exactly why the daemon whitelists itself from
 * Doze through the root shell when it starts (see TweakEngine.runDaemon).
 */
class WatchdogReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Same preference gate as BootReceiver: never resurrect a daemon the
        // user explicitly switched off.
        val prefs = context.getSharedPreferences("pingpimp", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("run_in_background", true)) return
        if (!TweakService.daemonRunning) {
            runCatching { TweakService.start(context) }
        }
        schedule(context)
    }

    companion object {
        private const val INTERVAL_MS = 15 * 60_000L

        /** (Re-)arms the check; idempotent, so every service start can call it. */
        fun schedule(context: Context) {
            val am = context.getSystemService(AlarmManager::class.java) ?: return
            am.setAndAllowWhileIdle(
                AlarmManager.RTC,
                System.currentTimeMillis() + INTERVAL_MS,
                pendingIntent(context),
            )
        }

        /** Drops the check entirely; called on the deliberate stop paths. */
        fun cancel(context: Context) {
            context.getSystemService(AlarmManager::class.java)?.cancel(pendingIntent(context))
        }

        private fun pendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, WatchdogReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
