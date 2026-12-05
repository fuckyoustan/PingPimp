package netmerge

/**
 * Kotlin face of the Rust merge engine. The methods keep the names and
 * signatures the old gomobile binding exposed, so the VPN service does not
 * care which language implements them.
 */
class Netmerge private constructor() {
    companion object {
        init {
            System.loadLibrary("netmerge")
        }

        fun start(fd: Long, mtu: Long) = Native.start(fd, mtu)
        fun pause() = Native.pause()
        fun stop() = Native.stop()
        fun startMonitor() = Native.startMonitor()
        fun isRunning(): Boolean = Native.isRunning()
        fun setOwnerResolver(resolver: OwnerResolver?) = Native.setOwnerResolver(resolver)
        fun setNetworks(json: String) = Native.setNetworks(json)
        fun setAutoWeights(on: Boolean) = Native.setAutoWeights(on)
        fun setIPv6Mode(mode: String) = Native.setIPv6Mode(mode)
        fun setLimitsJSON(json: String) = Native.setLimitsJSON(json)
        fun setLimit(name: String, mbit: Double) = Native.setLimit(name, mbit)
        fun stats(): String = Native.stats() ?: "[]"
        fun autoSetEnabled(enabled: Boolean, on: Boolean) = Native.autoSetEnabled(enabled, on)
        fun autoStart() = Native.autoStart()
        fun autoUserSet(on: Boolean) = Native.autoUserSet(on)
        fun autoTick(on: Boolean): Long = Native.autoTick(on)
    }
}

object Native {
    external fun start(fd: Long, mtu: Long)
    external fun pause()
    external fun stop()
    external fun startMonitor()
    external fun isRunning(): Boolean
    external fun setOwnerResolver(resolver: OwnerResolver?)
    external fun setNetworks(json: String)
    external fun setAutoWeights(on: Boolean)
    external fun setIPv6Mode(mode: String)
    external fun setLimitsJSON(json: String)
    external fun setLimit(name: String, mbit: Double)
    external fun stats(): String?
    external fun autoSetEnabled(enabled: Boolean, on: Boolean)
    external fun autoStart()
    external fun autoUserSet(on: Boolean)
    external fun autoTick(on: Boolean): Long
}
