package netmerge

/**
 * Tells the engine which app owns a connection. Implemented by the VPN service
 * with ConnectivityManager.getConnectionOwnerUid; -1 means unknown.
 */
interface OwnerResolver {
    fun ownerUid(
        proto: Long,
        srcIP: String,
        srcPort: Long,
        dstIP: String,
        dstPort: Long,
    ): Long
}
