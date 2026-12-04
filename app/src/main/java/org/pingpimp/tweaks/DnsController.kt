package org.pingpimp.tweaks

import org.pingpimp.root.Shell

/** Private DNS, either one global host or a host per network kind. */
class DnsController(
    private val shell: Shell,
    private val probe: NetworkProbe,
    private val log: TweakLog,
    private val store: SettingsStore,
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
        if (wanted != TweakConfig.DNS_DEFAULT && store.runtime("dns_original_saved") != "1") {
            store.putRuntime("dns_original_mode", mode)
            store.putRuntime("dns_original_specifier", current)
            store.putRuntime("dns_original_saved", "1")
        }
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

    /** Restores the exact global Private DNS settings captured before PingPimp first changed them. */
    suspend fun restoreOriginal(): Boolean {
        if (store.runtime("dns_original_saved") != "1") {
            apply(TweakConfig.DNS_DEFAULT)
            return true
        }
        val mode = store.runtime("dns_original_mode") ?: return false
        val host = store.runtime("dns_original_specifier") ?: "null"
        val safeMode = mode.takeIf { it in setOf("off", "opportunistic", "hostname") } ?: return false
        val script = if (safeMode == "hostname" && host != "null" && DnsProviders.isValidHost(host)) {
            "settings put global private_dns_specifier '$host'\nsettings put global private_dns_mode hostname"
        } else if (safeMode == "hostname") {
            return false
        } else {
            "settings put global private_dns_mode '$safeMode'\nsettings delete global private_dns_specifier"
        }
        val result = shell.run(script)
        val restoredMode = shell.run("settings get global private_dns_mode").output.trim()
        val restoredHost = shell.run("settings get global private_dns_specifier").output.trim()
        val verified = result.ok && restoredMode == safeMode && (safeMode != "hostname" || restoredHost == host)
        if (verified) log.add("Private DNS: original settings restored")
        else log.add("Private DNS: original settings restore failed", LogStatus.FAILED)
        return verified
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
