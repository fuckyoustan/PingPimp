package org.pingpimp.tweaks

import org.pingpimp.root.Shell

/** Private DNS, either one global host or a host per network kind. */
class DnsController(
    private val shell: Shell,
    private val probe: NetworkProbe,
    private val log: TweakLog,
) {
    /**
     * True while Private DNS was relaxed because a hotspot is active:
     * hostname-mode (DoT) Private DNS breaks the tethered DNS path on several
     * ROMs - hotspot clients resolve through the phone's dnsmasq, which cannot
     * follow DoT. The configured host is restored as soon as sharing stops.
     */
    private var relaxedForTether = false

    suspend fun apply(host: String) {
        val wanted = host.trim()
        // Command-injection guard: this value is interpolated into a root
        // `settings put` line. Only a syntactically valid hostname may pass;
        // the old `contains('.')` check happily let quotes and shell syntax
        // through. Validation also lives in the UI, but this is the hard gate.
        if (wanted != TweakConfig.DNS_DEFAULT && wanted.isNotEmpty() && !DnsProviders.isValidHost(wanted)) {
            log.add("Private DNS: rejected invalid host '$wanted'", LogStatus.FAILED)
            return
        }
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
        val wanted = if (!config.autoMode) {
            config.dnsManual
        } else {
            when (detectKind()) {
                NetKind.WIFI -> config.dnsWifi
                NetKind.MOBILE -> config.dnsMobile
                NetKind.UNKNOWN -> return
            }
        }
        val softAp = probe.anySoftAp()
        if (softAp) {
            if (wanted.isNotEmpty() && wanted != TweakConfig.DNS_DEFAULT) {
                if (!relaxedForTether) {
                    shell.run("settings put global private_dns_mode opportunistic\nsettings delete global private_dns_specifier")
                    relaxedForTether = true
                    log.add("Private DNS: relaxed to system default while the hotspot is active (tethered DNS must resolve)", LogStatus.INFO)
                }
                return
            }
        } else if (relaxedForTether) {
            relaxedForTether = false
            log.add("Private DNS: hotspot closed, re-applying $wanted", LogStatus.INFO)
        }
        apply(wanted)
    }
}
