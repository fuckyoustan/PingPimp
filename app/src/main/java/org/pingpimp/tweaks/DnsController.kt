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
        if (wanted == TweakConfig.DNS_DEFAULT || wanted.isEmpty()) {
            restoreOriginal()
            return
        }
        val currentResult = shell.run("settings get global private_dns_specifier")
        val modeResult = shell.run("settings get global private_dns_mode")
        if (!currentResult.ok || !modeResult.ok) {
            log.add("Private DNS: could not read original settings", LogStatus.FAILED)
            return
        }
        val current = currentResult.output.trim()
        val mode = modeResult.output.trim()
        saveOriginal(mode, current)
        if (mode == "hostname" && current == wanted) return
        shell.run("settings put global private_dns_specifier '$wanted'\nsettings put global private_dns_mode hostname")
        log.add("Private DNS: $wanted")
    }

    private fun saveOriginal(mode: String, host: String) {
        if (store.runtime("dns_original_saved") == "1") return
        store.putRuntime("dns_original_mode", mode)
        store.putRuntime("dns_original_specifier", host)
        store.putRuntime("dns_original_saved", "1")
    }

    /** Restores the exact global Private DNS settings captured before PingPimp first changed them. */
    suspend fun restoreOriginal(): Boolean {
        if (store.runtime("dns_original_saved") != "1") {
            return true
        }
        val mode = store.runtime("dns_original_mode") ?: return false
        val host = store.runtime("dns_original_specifier") ?: "null"
        val safeMode = mode.takeIf { it in setOf("null", "", "off", "opportunistic", "hostname") } ?: return false
        if (safeMode == "hostname" && !DnsProviders.isValidHost(host)) return false
        if (host != "null" && host.isNotEmpty() && !DnsProviders.isValidHost(host)) return false
        val hostCommand = if (host == "null" || host.isEmpty()) "settings delete global private_dns_specifier"
            else "settings put global private_dns_specifier '$host'"
        val modeCommand = if (safeMode == "null" || safeMode.isEmpty()) "settings delete global private_dns_mode"
            else "settings put global private_dns_mode '$safeMode'"
        val script = "$hostCommand\n$modeCommand"
        val result = shell.run(script)
        val modeResult = shell.run("settings get global private_dns_mode")
        val hostResult = shell.run("settings get global private_dns_specifier")
        val restoredMode = modeResult.output.trim()
        val restoredHost = hostResult.output.trim()
        fun absent(value: String) = value == "null" || value.isEmpty()
        val verified = result.ok && modeResult.ok && hostResult.ok &&
            (restoredMode == safeMode || absent(restoredMode) && absent(safeMode)) &&
            (restoredHost == host || absent(restoredHost) && absent(host))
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
                    if (!DnsProviders.isValidHost(wanted)) return
                    val mode = shell.run("settings get global private_dns_mode")
                    val host = shell.run("settings get global private_dns_specifier")
                    if (!mode.ok || !host.ok) return
                    saveOriginal(mode.output.trim(), host.output.trim())
                    val relaxed = shell.run("settings put global private_dns_mode opportunistic\nsettings delete global private_dns_specifier")
                    if (!relaxed.ok) return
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
