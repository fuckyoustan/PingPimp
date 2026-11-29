package org.pingpimp.tweaks

import org.pingpimp.root.Shell

/** Private DNS, either one global host or a host per network kind. */
class DnsController(
    private val shell: Shell,
    private val probe: NetworkProbe,
    private val log: TweakLog,
) {
    suspend fun apply(host: String) {
        val wanted = host.trim()
        val current = shell.run("settings get global private_dns_specifier").output.trim()
        val mode = shell.run("settings get global private_dns_mode").output.trim()
        if (wanted == TweakConfig.DNS_DEFAULT || wanted.isEmpty()) {
            if (mode == "opportunistic" && (current == "null" || current.isEmpty())) return
            shell.run("settings put global private_dns_mode opportunistic\nsettings delete global private_dns_specifier")
            log.add("Private DNS: system default")
            return
        }
        if (mode == "hostname" && current == wanted) return
        shell.run("settings put global private_dns_specifier '$wanted'\nsettings put global private_dns_mode hostname")
        log.add("Private DNS: $wanted")
    }

    suspend fun detectKind(): NetKind {
        val iface = probe.defaultInterface() ?: return NetKind.UNKNOWN
        return when {
            iface.startsWith("wlan") -> NetKind.WIFI
            iface.startsWith("rmnet") || iface.startsWith("ccmni") || iface.startsWith("v4-rmnet") -> NetKind.MOBILE
            else -> NetKind.UNKNOWN
        }
    }

    /** Auto mode picks the host for the current network kind; manual mode keeps the single host. */
    suspend fun sync(config: TweakConfig) {
        if (!config.autoMode) {
            apply(config.dnsManual)
            return
        }
        when (detectKind()) {
            NetKind.WIFI -> apply(config.dnsWifi)
            NetKind.MOBILE -> apply(config.dnsMobile)
            NetKind.UNKNOWN -> Unit
        }
    }
}
