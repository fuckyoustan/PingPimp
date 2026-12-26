package org.pingpimp.ipc

import android.content.Context
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.pingpimp.tweaks.*
import org.pingpimp.merge.Engine
import org.pingpimp.merge.MergeVpnService
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RemoteControllerTest {
    private val context = RuntimeEnvironment.getApplication() as Context
    private val prefs = context.getSharedPreferences("pingpimp", 0)
    private val requests = mutableListOf<String>()
    private val state = JSONObject("""{"settings":{"res":false,"irq":false},"seq":4,"active":false,"configured":true,"revision":1}""")
    private var failure = ""
    private var payload = JSONObject()
    private val store by lazy { SettingsStore(context) }
    private val remote by lazy { RemoteController(store) { verb, body, timeout ->
        requests.add(verb)
        payload = body
        if (verb == "diagnostic") assertEquals(if (body.getString("name") == "ipv6check") 40_000L else 5000L, timeout)
        if (failure == verb) throw DaemonException("failed")
        if (verb == "import") state.put("imported", true)
        if (verb == "apply") state.put("active", true)
        state
    } }

    @Test fun reconnectReadsBeforeWrites() = runBlocking {
        prefs.edit().putString("preset", "game").commit()
        remote.refresh()
        assertEquals(listOf("status"), requests)
        assertFalse(remote.status.value.offerImport)
        remote.event(JSONObject(state.toString()).put("active",true).put("seq", 1))
        assertFalse(remote.status.value.active)
        remote.disconnect()
        remote.update(JSONObject().put("irq", true))
        remote.refresh()
        assertEquals(listOf("status", "status"), requests)
    }

    @Test fun migrationWaitsForAck() = runBlocking {
        prefs.edit().putString("rt_dns_original_saved","1").putString("rt_dns_original_mode","off")
            .putString("rt_tcp_original","cubic").putString("rt_sc_done","1")
            .putString("rt_sc_core_netdev_max_backlog","512").commit()
        failure = "import"
        assertFalse(remote.refresh())
        remote.applyNow()
        assertEquals(listOf("status","import"),requests)
        failure = ""
        state.put("imported",true) // daemon committed before the connection dropped
        assertTrue(remote.refresh())
        val values = payload.getJSONObject("originals")
        assertEquals("off",values.getString("private_dns_mode"))
        assertEquals("cubic",values.getString("/proc/sys/net/ipv4/tcp_congestion_control"))
        assertEquals("512",values.getString("/proc/sys/net/core/netdev_max_backlog"))
        remote.refresh()
        assertEquals(2,requests.count { it == "import" })
    }

    @Test fun freshModuleDoesNotReceiveRetiredBackups() = runBlocking {
        prefs.edit().putString("rt_tcp_original", "reno").commit()
        assertTrue(remote.refresh())
        remote.disconnect()
        state.put("imported",false).put("configured",false)
        val fresh = RemoteController(SettingsStore(context)) { verb, _, _ -> requests.add(verb); state }
        assertTrue(fresh.refresh())
        assertEquals(listOf("status", "import", "status"), requests)
    }

    @Test fun ipv6CheckAllowsBothTargetsToTimeOut() = runBlocking {
        state.put("output", "unreachable")
        assertEquals("unreachable", remote.diagnostic("ipv6check"))
    }

    @Test fun originalFilesWinOverLaterPreferences() = runBlocking {
        val dir = java.io.File(context.filesDir,"system_backup").apply { mkdirs() }
        java.io.File(dir,"sysctl_backup.txt").writeText("/proc/sys/net/ipv4/tcp_adv_win_scale=-2")
        java.io.File(dir,"tcp_backup.txt").writeText("tcp_congestion_control=reno")
        prefs.edit().putString("rt_tcp_original","cubic").putString("rt_saver_original_saved","1")
            .putString("rt_saver_original_policy","1").putString("rt_saver_original_ingress","-1")
            .putString("rt_ct_max","2147483646").putString("rt_scan_always","0").commit()
        remote.refresh()
        val values = payload.getJSONObject("originals")
        assertEquals("reno",values.getString("/proc/sys/net/ipv4/tcp_congestion_control"))
        assertEquals("-2",values.getString("/proc/sys/net/ipv4/tcp_adv_win_scale"))
        assertEquals("2147483646",values.getString("/proc/sys/net/netfilter/nf_conntrack_max"))
        assertEquals("0",values.getString("set-scan-always-available"))
        assertEquals("1",values.getString("policy"))
        assertEquals("-1",values.getString("ingress_rate_limit_bytes_per_second"))
    }

    @Test fun onlyExplicitImportSendsPreferences() = runBlocking {
        prefs.edit().putString("preset", "game").putBoolean("t_irq", false).commit()
        state.put("configured",false)
        remote.refresh()
        assertTrue(remote.status.value.offerImport)
        assertEquals(listOf("status"),requests)
        remote.importPreferences()
        val set = payload.getJSONObject("set")
        assertEquals("game",set.getString("preset"))
        assertFalse(set.getBoolean("irq"))
        assertFalse(set.has("nic"))
        assertFalse(set.has("tweaks"))
    }

    @Test fun pausedEditRequiresApply() = runBlocking {
        remote.refresh()
        remote.update(JSONObject().put("irq", true))
        assertEquals(1,payload.getJSONObject("set").length())
        assertFalse(remote.status.value.active)
        remote.applyNow()
        assertTrue(remote.status.value.active)
    }

    private val legacyLog get() = java.io.File(context.filesDir, "pingpimp.log")

    @Test fun activityLogUsesPinnedPages() = runBlocking {
        val offsets = mutableListOf<Int>()
        val client = RemoteController(store) { verb, body, _ ->
            assertEquals("log", verb)
            val offset = body.getInt("offset")
            offsets.add(offset)
            if (offset == 0) {
                assertFalse(body.has("total"))
                JSONObject("""{"offset":0,"total":6,"next":4,"text":"🦀"}""")
            } else {
                assertEquals(6, body.getInt("total"))
                JSONObject("""{"offset":4,"total":6,"next":6,"text":"x\n"}""")
            }
        }
        assertEquals("🦀x\n", client.activityLog())
        assertEquals(listOf(0, 4), offsets)
    }

    @Test fun activityLogRejectsInconsistentPages() = runBlocking {
        for (bad in listOf(
            """{"offset":1,"total":3,"next":3,"text":"yz"}""",
            """{"offset":1,"total":2,"next":1,"text":""}""",
            """{"offset":0,"total":2,"next":2,"text":"xy"}""",
            """{"offset":1,"total":2,"next":2,"text":"é"}""",
            """{"offset":1,"total":"2","next":2,"text":"y"}""",
            """{"offset":1,"total":2,"next":2}""",
        )) {
            var calls = 0
            val client = RemoteController(store) { _, _, _ ->
                check(++calls <= 2)
                if (calls == 1) JSONObject("""{"offset":0,"total":2,"next":1,"text":"x"}""") else JSONObject(bad)
            }
            assertTrue(runCatching { client.activityLog() }.exceptionOrNull() is DaemonException)
            assertEquals(2, calls)
        }
    }

    @Test fun activityLogFailsClosedWhenDaemonIsUnavailable() = runBlocking {
        legacyLog.writeText("stale")
        failure = "log"
        assertTrue(runCatching { remote.activityLog() }.exceptionOrNull() is DaemonException)
        assertEquals(listOf("log"), requests)
        assertEquals("stale", legacyLog.readText())
    }

    @Test fun reconnectUpdatesStatusWithoutDuplicatingDaemonLogs() = runBlocking {
        state.put("active", true).put("skipped", JSONArray("""["ipv6","nic","tc","wifips"]"""))
        assertTrue(remote.refresh())
        remote.event(state.put("seq", 5).put("score", 70))
        remote.event(state.put("seq", 6).put("failed", JSONArray().put("dns")))
        state.put("skipped", JSONArray("""["nic","tc","wifips","ipv6"]"""))
        assertTrue(remote.update(JSONObject().put("irq", true)))
        remote.disconnect()
        assertTrue(remote.refresh())
        remote.event(state.put("seq", 7).put("score", 84).put("logs", JSONArray().put("apply: OK")))
        assertEquals(84, remote.status.value.score)
        assertTrue(remote.status.value.skipped && remote.status.value.failed)
        assertFalse(legacyLog.exists())
    }

    @Test fun changedAndRecurringIssuesUpdateStatus() = runBlocking {
        state.put("skipped", JSONArray().put("ipv6")).put("failed", JSONArray().put("dns"))
        assertTrue(remote.refresh())
        remote.event(state.put("seq", 5).put("skipped", JSONArray().put("nic")))
        remote.event(state.put("seq", 6).put("skipped", JSONArray()).put("failed", JSONArray()))
        assertFalse(remote.status.value.skipped || remote.status.value.failed)
        remote.event(state.put("seq", 7).put("skipped", JSONArray().put("nic")).put("failed", JSONArray().put("dns")))
        assertTrue(remote.status.value.skipped && remote.status.value.failed)
        assertFalse(legacyLog.exists())
    }

    @Test fun failedRefreshRetriesWithoutLocalWrites() = runBlocking {
        failure = "status"
        repeat(3) { assertFalse(remote.refresh()) }
        assertTrue(remote.status.value.failed)
        failure = ""
        assertTrue(remote.refresh())
        failure = "status"
        assertFalse(remote.refresh())
        assertTrue(remote.status.value.failed)
        assertFalse(legacyLog.exists())
    }

    @Test fun partialResultIsNotAnEndlessPendingRequest() = runBlocking {
        state.put("active", true).put("skipped", org.json.JSONArray().put("tc"))
        remote.refresh()
        assertTrue(remote.status.value.skipped)
        assertFalse(remote.status.value.pending)
        remote.event(state.put("seq", 5).put("failed", org.json.JSONArray().put("dns")))
        assertTrue(remote.status.value.failed)
        assertFalse(remote.status.value.pending)
    }

    class OfflineService : MergeVpnService() {
        var monitorStarted = false
        override fun startMonitor(fromBoot: Boolean) { monitorStarted = true }
    }

    @Test fun offlineMergeStillStarts() = runBlocking {
        failure = "diagnostic"
        assertNull(remote.diagnostic("softap",5000L))
        val controller = Robolectric.buildService(OfflineService::class.java).create()
        try {
            val service = controller.get()
            assertEquals(android.app.Service.START_STICKY, service.onStartCommand(null, 0, 1))
            assertTrue(service.monitorStarted)
            assertEquals(Engine.Phase.STARTING, Engine.phase.value)
        } finally {
            controller.destroy()
        }
        assertTrue(org.pingpimp.merge.MergeVpnService::class.java in context.packageManager
            .getPackageInfo(context.packageName, android.content.pm.PackageManager.GET_SERVICES)
            .services.orEmpty().map { Class.forName(it.name) })
        assertEquals(listOf("diagnostic"),requests)
    }

    @Test fun failedRestoreStopsRemoval() = runBlocking {
        remote.refresh()
        failure = "restore"
        assertFalse(remote.remove())
        assertFalse("uninstall" in requests)
    }
}
