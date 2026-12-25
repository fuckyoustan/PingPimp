package org.pingpimp.ipc

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.pingpimp.tweaks.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DaemonProtocolTest {
    @Test fun configPreservesExplicitOffAndOfflineProfiles() {
        val c = TweakConfig(autoMode = true, preset = Preset.GAME, isolated = setOf("test.app"),
            toggles = mapOf(Toggle.IRQ_AFFINITY to false), dnsWifi = "dns.example")
        val set = c.daemonConfig(mapOf("test.player" to Preset.STREAMING)).getJSONObject("set")
        assertTrue(set.getBoolean("res"))
        assertTrue(set.getBoolean("smartauto"))
        assertTrue(set.getBoolean("dns"))
        assertEquals("test.app", set.getJSONArray("appfirewall").getString(0))
        val t = set.getJSONObject("tweaks")
        assertFalse(t.getBoolean("irq"))
        assertFalse(t.has("nic"))
        assertEquals("streaming", t.getJSONObject("apps").getString("test.player"))
        assertEquals("game", t.getString("preset"))
        assertEquals(PresetTable.keys.size, t.getJSONArray("browsing").length())
        assertTrue(t.getJSONArray("game").getString(0).startsWith("/proc/sys/net/core/netdev_max_backlog="))
    }

    @Test fun onlySavedSmartAutoReportsAnActiveProfile() {
        val state = JSONObject("""{"smartauto":{"saved":true,"tweaks":{"active":"game"}}}""")
        assertEquals(Preset.GAME, daemonPreset(state))
        state.getJSONObject("smartauto").put("saved", false)
        assertNull(daemonPreset(state))
        assertNull(daemonPreset(JSONObject()))
    }
    @Test fun handshakeRequiresCompatibleProtocolAndCapabilities() {
        assertTrue(Protocol.hello("HELLO 2 1.0.0 {\"events\":true}").getBoolean("events"))
        Protocol.hello("HELLO 3 1.1.0 {}")
        for (bad in listOf("HELLO 1 1.0.0 {}", "HELLO x v {}", "REQ 2 v {}", "HELLO 2 version")) {
            assertThrows(DaemonException::class.java) { Protocol.hello(bad) }
        }
    }
    @Test fun requestsKeepArgumentBoundariesAndResponsesKeepIds() {
        val json = JSONObject("""{"args":["a b","c"]}""")
        assertEquals("REQ 12 tc $json\n", Protocol.request(12, "tc", json))
        assertThrows(IllegalArgumentException::class.java) { Protocol.request(1, "tc\nREQ", json) }
        val res = Protocol.response("""RES 12 127 {"output":"missing\ncommand"}""")
        assertEquals(12L, res.id)
        assertEquals(127, res.exit)
        assertEquals("missing\ncommand", res.body.getString("output"))
        assertThrows(DaemonException::class.java) { Protocol.response("RES 1 x {}") }
        assertEquals("state", Protocol.event("EVT state {}").type)
    }
}
