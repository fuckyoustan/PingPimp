package org.pingpimp.tweaks

enum class Profile { WEAK_NETWORK, LOW_LATENCY }

enum class WifiBand { NONE, UNKNOWN, GHZ_2_4, GHZ_5, GHZ_6 }

/** What the daemon last measured, as printed by `PingPimp status` (`st.` lines). */
data class EngineStatus(
    val online: Boolean = false,
    val iface: String = "",
    val score: Int = 0,
    val rttMs: Int = 0,
    val lossPct: Int = 0,
    val rssi: Int = 0,
    val band: WifiBand = WifiBand.NONE,
    val profile: Profile? = null,
    val mtu: Int = 0,
    val autoActivity: Preset? = null,
)
