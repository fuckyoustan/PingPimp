package org.pingpimp.tweaks

/** One IPv6 diagnostic run, as the native `ipv6check` command reported it. */
data class Ipv6CheckResult(
    val kernel: Kernel = Kernel.NATIVE_FAIL,
    /** Public (scope-global) IPv6 addresses as (address, interface) pairs. */
    val addresses: List<Pair<String, String>> = emptyList(),
    /** Default IPv6 gateway, or null when no `::/0` route exists. */
    val gateway: String? = null,
    /** Average echo RTT in milliseconds and which public server answered. */
    val ping: Pair<Long, String>? = null,
) {
    enum class Kernel { OK, DISABLED, MISSING, NATIVE_FAIL }
}

/**
 * Parser for the native `ipv6check` output, one fact per line:
 *
 * ```
 * KERNEL ok|disabled|missing
 * ADDR <ip> <iface>            (zero or more lines)
 * GW <ip>|none
 * PING <avg_ms> <target>|none
 * ```
 *
 * Empty or unrecognizable output reads as [Ipv6CheckResult.Kernel.NATIVE_FAIL]
 * (the binary refused to run): the check card has to say that out loud
 * instead of silently showing an empty console.
 */
fun parseIpv6Check(output: String): Ipv6CheckResult {
    var kernel: Ipv6CheckResult.Kernel? = null
    val addresses = mutableListOf<Pair<String, String>>()
    var gateway: String? = null
    var ping: Pair<Long, String>? = null
    for (raw in output.lineSequence()) {
        val line = raw.trim()
        when {
            line.startsWith("KERNEL ") -> kernel = when (line.substringAfter("KERNEL ")) {
                "ok" -> Ipv6CheckResult.Kernel.OK
                "disabled" -> Ipv6CheckResult.Kernel.DISABLED
                "missing" -> Ipv6CheckResult.Kernel.MISSING
                else -> null
            }
            line.startsWith("ADDR ") -> {
                // The interface is the whole tail: a device name is one token,
                // but a joined tail keeps future multi-word names parseable.
                val parts = line.substringAfter("ADDR ").split(' ', limit = 2)
                if (parts.size == 2 && parts[0].isNotBlank()) {
                    addresses += parts[0] to parts[1].trim()
                }
            }
            line.startsWith("GW ") -> {
                val value = line.substringAfter("GW ")
                if (value.isNotBlank() && value != "none") gateway = value
            }
            line.startsWith("PING ") -> {
                val parts = line.substringAfter("PING ").split(' ', limit = 2)
                val ms = parts.getOrNull(0)?.toLongOrNull()
                val target = parts.getOrNull(1)?.trim()
                if (ms != null && !target.isNullOrBlank()) ping = ms to target
            }
        }
    }
    if (kernel == null) return Ipv6CheckResult()
    return Ipv6CheckResult(kernel, addresses, gateway, ping)
}
