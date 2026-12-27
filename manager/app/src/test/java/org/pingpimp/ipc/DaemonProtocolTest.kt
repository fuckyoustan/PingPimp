package org.pingpimp.ipc

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DaemonProtocolTest {
    @Test fun logFramePreservesEscapedLineBreaks() {
        val response = Protocol.response("""RES 7 0 {"offset":0,"total":2,"next":2,"text":"x\n"}""")
        assertEquals("x\n", response.body.getString("text"))
    }

    @Test fun handshakeRequiresCompatibleProtocolAndCapabilities() {
        assertTrue(Protocol.hello("HELLO 3 1.0.0 {\"events\":true}").getBoolean("events"))
        for (bad in listOf("HELLO 2 v {}", "HELLO 4 v {}", "HELLO x v {}", "REQ 3 v {}", "HELLO 3 version")) {
            assertThrows(DaemonException::class.java) { Protocol.hello(bad) }
        }
    }

    @Test fun requestsKeepArgumentBoundariesAndResponsesKeepIds() {
        val json = JSONObject("""{"set":{"irq":false}}""")
        assertEquals("REQ 12 config $json\n", Protocol.request(12, "config", json))
        assertThrows(IllegalArgumentException::class.java) { Protocol.request(1, "tc\nREQ", json) }
        val res = Protocol.response("""RES 12 127 {"output":"missing\ncommand"}""")
        assertEquals(12L, res.id)
        assertEquals(127, res.exit)
        assertEquals("missing\ncommand", res.body.getString("output"))
        assertThrows(DaemonException::class.java) { Protocol.response("RES 1 x {}") }
        assertEquals("state", Protocol.event("EVT state {}").type)
    }
}
