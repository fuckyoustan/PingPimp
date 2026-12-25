package org.pingpimp.merge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService

class MergeBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }
        // The VPN can only start unattended once the user has granted consent before.
        if (Engine.wantsStartOnBoot(context) && VpnService.prepare(context) == null) {
            context.startForegroundService(
                Intent(context, MergeVpnService::class.java).setAction(MergeVpnService.ACTION_BOOT),
            )
        }
    }
}
