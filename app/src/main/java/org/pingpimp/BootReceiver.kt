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
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        TweakService.start(context, boot = true)
        // The VPN can only start unattended once the user has granted consent before.
        if (Engine.wantsStartOnBoot(context) && VpnService.prepare(context) == null) {
            context.startForegroundService(
                Intent(context, MergeVpnService::class.java).setAction(MergeVpnService.ACTION_BOOT),
            )
        }
    }
}
