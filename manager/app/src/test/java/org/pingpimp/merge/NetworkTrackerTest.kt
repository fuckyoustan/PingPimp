package org.pingpimp.merge

import android.app.Application
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.Network
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class NetworkTrackerTest {
    /** `Network` and `LinkAddress` used by production code are hidden/package-private stub classes. */
    private fun network(id: Int): Network {
        val constructor = Network::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType)
        constructor.isAccessible = true
        return constructor.newInstance(id)
    }

    private fun linkProperties(interfaceAddress: String): LinkProperties {
        val constructor = LinkAddress::class.java.getDeclaredConstructor(InetAddress::class.java, Int::class.javaPrimitiveType)
        constructor.isAccessible = true
        val address = constructor.newInstance(InetAddress.getByName(interfaceAddress.substringBefore('/')), 24)
        val properties = LinkProperties()
        properties.javaClass.getMethod("addLinkAddress", LinkAddress::class.java)
            .invoke(properties, address)
        return properties
    }

    @Test
    fun losingFirstNetworkDoesNotRenameRemainingNetwork() {
        val tracker = NetworkTracker(RuntimeEnvironment.getApplication()) {}
        tracker.start()
        try {
            val callbacksField = NetworkTracker::class.java.getDeclaredField("callbacks")
                .apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val callbacks = callbacksField.get(tracker) as List<ConnectivityManager.NetworkCallback>
            val mobile = callbacks[1]
            val first = network(100)
            val second = network(101)
            for (network in listOf(first, second)) {
                mobile.onAvailable(network)
                mobile.onLinkPropertiesChanged(network, linkProperties("192.0.2.2/24"))
            }
            assertEquals(listOf("Mobile data", "Mobile data 2"), tracker.current().map { it.name })
            mobile.onLost(first)
            assertEquals("Mobile data 2", tracker.current().single().name)

            // Reusing the free first slot must not duplicate or rename the survivor.
            mobile.onAvailable(first)
            mobile.onLinkPropertiesChanged(first, linkProperties("192.0.2.3/24"))
            assertEquals(listOf("Mobile data 2", "Mobile data"), tracker.current().map { it.name })
        } finally {
            tracker.stop()
        }
    }
}
