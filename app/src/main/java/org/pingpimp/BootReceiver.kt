package org.pingpimp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import org.pingpimp.merge.Engine
import org.pingpimp.merge.MergeVpnService
import org.pingpimp.tweaks.TweakService

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // MY_PACKAGE_REPLACED matters as much as BOOT_COMPLETED: an app
        // update kills the daemon just as thoroughly as a reboot, and
        // without this branch tuning stayed off until the next reboot.
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }
        // Honour "Run in background": before this check the daemon came back
        // after every reboot even when the user had switched it off.
        val prefs = context.getSharedPreferences("pingpimp", Context.MODE_PRIVATE)
        if (prefs.getBoolean("run_in_background", true)) {
            TweakService.start(context, boot = true)
        }
        // The VPN can only start unattended once the user has granted consent before.
        if (Engine.wantsStartOnBoot(context) && VpnService.prepare(context) == null) {
            context.startForegroundService(
                Intent(context, MergeVpnService::class.java).setAction(MergeVpnService.ACTION_BOOT),
            )
        }
    }
}
