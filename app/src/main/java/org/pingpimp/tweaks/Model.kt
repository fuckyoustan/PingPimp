package org.pingpimp.tweaks

enum class Preset(val id: String) {
    DEFAULT("default"),
    GAME("game"),
    DOWNLOAD("download"),
    STREAMING("streaming"),
    SOCIAL("social"),
    BROWSING("browsing"),
    OUTDOOR("outdoor");

    /** Browsing shares the Social sysctl table. */
    internal val tableKey: Preset get() = if (this == BROWSING) SOCIAL else this

    companion object {
        /** Accepts ids from the old WebUI too ("social media"). */
        fun fromId(id: String?): Preset {
            val clean = id?.trim()?.lowercase()
            if (clean == "social media") return SOCIAL
            return entries.firstOrNull { it.id == clean } ?: DEFAULT
        }
    }
}

/** On/off tweaks. A toggle absent from [TweakConfig.toggles] has never been touched by the user. */
enum class Toggle(val key: String) {
    NET_STATE("net_state"),
    DATA_SAVER("saver"),
    IPV6_OFF("ipv6_state"),
    /** IPv6 Optimize: kept right below Disable IPv6; the UI hides it while the disable is on. */
    IPV6_OPTIMIZE("ipv6_opt"),
    NIC_OFFLOAD_OFF("nic"),
    IRQ_AFFINITY("irq"),
    KSOFT_BOOST("ksoft"),
    WIFI_LOW_JITTER("wifips"),
    CONNTRACK("conntrack"),
    TRAFFIC_CONTROL("tc"),
}

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** What kind of network carries the default route, as far as DNS selection is concerned. */
enum class NetKind { WIFI, MOBILE, UNKNOWN }

/** How an app list entry is used: blocked from the network, or prioritized in the queue. */
enum class AppRule { ISOLATE, BOOST }

data class TweakConfig(
    val preset: Preset = Preset.DEFAULT,
    val autoMode: Boolean = false,
    val tcpAlgo: String = "",
    /** Private DNS hostname, or [DNS_DEFAULT] for the system setting. */
    val dnsManual: String = DNS_DEFAULT,
    val dnsWifi: String = DNS_DEFAULT,
    val dnsMobile: String = DNS_DEFAULT,
    val toggles: Map<Toggle, Boolean> = emptyMap(),
    val isolated: Set<String> = emptySet(),
    val boosted: Set<String> = emptySet(),
    val runInBackground: Boolean = true,
    /** Hide the tuning daemon's silent status notification while it runs. */
    val hideNotification: Boolean = false,
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    /** App language tag; [Language.SYSTEM] follows the device language. */
    val language: String = Language.SYSTEM,
    /** WebUI-style floating bottom navigation instead of the fixed bar. */
    val floatingNav: Boolean = false,
    /** Custom banner file name inside [BannerStore], or empty for the default. */
    val customBanner: String = "",
) {
    fun isOn(toggle: Toggle): Boolean = toggles[toggle] == true

    fun apps(rule: AppRule): Set<String> = if (rule == AppRule.ISOLATE) isolated else boosted

    companion object {
        const val DNS_DEFAULT = "default"
    }
}
