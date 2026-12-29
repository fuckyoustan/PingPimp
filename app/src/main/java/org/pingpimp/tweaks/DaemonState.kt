package org.pingpimp.tweaks

/** Parsed `PingPimp status` output. */
data class DaemonState(val values: Map<String, String>) {
    private fun cfg(key: String) = values["cfg.$key"]
    private fun st(key: String) = values["st.$key"]
    private fun number(key: String) = st(key)?.toIntOrNull() ?: 0

    /** True when nothing was ever chosen on the daemon side. */
    val untouched: Boolean
        get() = config(TweakConfig()).let { it == TweakConfig(runInBackground = it.runInBackground) }

    /** The daemon owns the tweak settings; [base] keeps the app-only appearance settings. */
    fun config(base: TweakConfig): TweakConfig = base.copy(
        preset = Preset.fromId(cfg("preset")),
        autoMode = cfg("auto") == "1",
        ipv6Mode = Ipv6Mode.fromId(cfg("ipv6")),
        tcpAlgo = cfg("tcp").orEmpty(),
        dnsManual = cfg("dns_manual") ?: TweakConfig.DNS_DEFAULT,
        dnsWifi = cfg("dns_wifi") ?: TweakConfig.DNS_DEFAULT,
        dnsMobile = cfg("dns_mobile") ?: TweakConfig.DNS_DEFAULT,
        toggles = Toggle.entries.filter { cfg("t_${it.key}") == "1" }.associateWith { true },
        isolated = packages("isolated"),
        boosted = packages("boosted"),
        runInBackground = cfg("boot_apply") != "0",
        autoNotify = cfg("notify") == "1",
    )

    private fun packages(key: String) = cfg(key).orEmpty().split(',').filter { it.isNotEmpty() }.toSet()

    fun status(): EngineStatus {
        if (st("online") != "1") return EngineStatus()
        return EngineStatus(
            online = true,
            iface = st("iface").orEmpty(),
            score = number("score"),
            rttMs = number("rtt"),
            lossPct = number("loss"),
            rssi = number("rssi"),
            band = WifiBand.entries.firstOrNull { it.name == st("band") } ?: WifiBand.NONE,
            profile = Profile.entries.firstOrNull { it.name == st("profile") },
            mtu = number("mtu"),
            autoActivity = st("activity")?.takeIf { it.isNotEmpty() }?.let(Preset::fromId),
        )
    }

    companion object {
        fun parse(output: String) = DaemonState(
            output.lineSequence()
                .filter { '=' in it }
                .associate { it.substringBefore('=') to it.substringAfter('=') },
        )

        /** `key value` pairs that make the daemon match [c]. */
        fun arguments(c: TweakConfig): List<String> = listOf(
            "preset" to c.preset.id,
            "auto" to flag(c.autoMode),
            "ipv6" to c.ipv6Mode.id,
            "tcp" to c.tcpAlgo,
            "dns_manual" to c.dnsManual,
            "dns_wifi" to c.dnsWifi,
            "dns_mobile" to c.dnsMobile,
            "isolated" to c.isolated.joinToString(","),
            "boosted" to c.boosted.joinToString(","),
            "boot_apply" to flag(c.runInBackground),
            "notify" to flag(c.autoNotify),
        ).plus(Toggle.entries.map { "t_${it.key}" to flag(c.isOn(it)) })
            .flatMap { listOf(it.first, it.second) }

        fun flag(on: Boolean) = if (on) "1" else "0"
    }
}
