package org.pingpimp.tweaks

import android.app.Application
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.pingpimp.root.NativeTweak
import org.pingpimp.root.Scripts
import org.pingpimp.ipc.DaemonTransport
import org.pingpimp.root.ShellResult
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RootTweakRegressionTest {
    private lateinit var context: Application
    private lateinit var store: SettingsStore
    private lateinit var shell: DeviceTransport
    private lateinit var native: NativeTweak
    private lateinit var log: TweakLog
    private lateinit var kernel: KernelTuner

    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("pingpimp", 0).edit().clear().commit()
        File(context.filesDir, "system_backup").deleteRecursively()
        store = SettingsStore(context)
        shell = DeviceTransport()
        native = NativeTweak(shell)
        log = TweakLog(File(context.cacheDir, "root-tweak-test.log").apply { delete() })
        kernel = KernelTuner(Scripts(native), store, log, native)
    }

    @Test fun disablingResumedAutoImmediatelyRestoresManualProfile() = runBlocking {
        store.update { it.copy(autoMode = true, preset = Preset.SOCIAL) }
        val engine = TweakEngine(context, native, Scripts(native), store, log)
        val state = org.json.JSONObject("""{"smartauto":{"saved":true,"tweaks":{"active":"game"}}}""")
        engine.acceptState(state)
        assertEquals(Preset.GAME, engine.status.value.autoActivity)
        engine.setAutoMode(false)
        assertNull(engine.status.value.autoActivity)
        assertTrue(shell.commands.any { it.startsWith("sysctl-read ") })
    }

    @Test fun reconnectUndoesOfflineChangesAndReappliesNewOnes() = runBlocking {
        val engine = TweakEngine(context, native, Scripts(native), store, log)
        val state = org.json.JSONObject("""{"appfirewall":["org.pingpimp"],"smartauto":{"saved":false,"tweaks":{"nic":true,"ipv6Mode":"optimize","boosted":["org.pingpimp"]}}}""")
        store.update { it.copy(toggles = mapOf(Toggle.NIC_OFFLOAD_OFF to false, Toggle.KSOFT_BOOST to true)) }
        engine.reconcile(state)
        assertTrue("nic on" in shell.commands)
        assertTrue("ipv6opt off" in shell.commands)
        assertTrue("ksoft boost" in shell.commands)
        assertTrue(shell.commands.any { it.startsWith("firewall remove isolate ") })
        assertTrue(shell.commands.any { it.startsWith("firewall remove mark ") })
    }

    @Test fun unavailableDaemonCanReconnectWithoutRestartingApp() = runBlocking {
        shell.commandResults["selftest"] = ShellResult(127, "")
        assertEquals(127, Scripts(native).run("snapshot").exitCode)
        shell.commandResults.remove("selftest")
        assertTrue(Scripts(native).run("snapshot").ok)
    }

    @Test fun failedDaemonRestoreBlocksUninstall() = runBlocking {
        shell.commandResults["restore"] = ShellResult(1, "")
        val engine = TweakEngine(context, native, Scripts(native), store, log)
        assertFalse(engine.restoreForUninstall())
        assertFalse("uninstall" in shell.commands)
    }

    @Test fun conntrackRestoresTheActualKernelLimit() = runBlocking {
        val key = "/proc/sys/net/netfilter/nf_conntrack_max"
        shell.sysctls[key] = "100000"
        kernel.setConntrack(true)
        assertEquals("200000", shell.sysctls[key])
        kernel.setConntrack(false)
        assertEquals("100000", shell.sysctls[key])
    }

    @Test fun conntrackDoesNotInventAnOriginalWhenReadFails() = runBlocking {
        kernel.setConntrack(true)
        assertNull(shell.sysctls["/proc/sys/net/netfilter/nf_conntrack_max"])
    }

    @Test fun conntrackDoublingDoesNotOverflowIntoASmallerLimit() = runBlocking {
        val key = "/proc/sys/net/netfilter/nf_conntrack_max"
        shell.sysctls[key] = "1500000000"
        kernel.setConntrack(true)
        assertEquals("2147483647", shell.sysctls[key])
    }

    @Test fun defaultPresetLeavesKeysMissingFromBackupUnchanged() = runBlocking {
        val saved = "/proc/sys/net/core/netdev_max_backlog"
        val unsaved = "/proc/sys/net/core/netdev_budget"
        store.writeBackup("sysctl_backup.txt", mapOf(saved to "123"))
        shell.sysctls[saved] = "321"
        shell.sysctls[unsaved] = "987"
        kernel.applyPreset(Preset.DEFAULT)
        assertEquals("123", shell.sysctls[saved])
        assertEquals("987", shell.sysctls[unsaved])
    }

    @Test fun gamePresetLeavesKeysMissingFromPersistedBackupUnchanged() = runBlocking {
        val saved = "/proc/sys/net/core/netdev_max_backlog"
        val unsaved = "/proc/sys/net/core/netdev_budget"
        store.writeBackup("sysctl_backup.txt", mapOf(saved to "123"))
        shell.sysctls[saved] = "123"
        shell.sysctls[unsaved] = "987"
        kernel.applyPreset(Preset.GAME)
        assertEquals("987", shell.sysctls[unsaved])
    }

    @Test fun nonzeroNativePresetExitCannotReportSuccess() = runBlocking {
        shell.sysctls["/proc/sys/net/core/netdev_max_backlog"] = "123"
        shell.writeResult = ShellResult(1, "")
        assertFalse(kernel.applyPreset(Preset.GAME))
        assertTrue(log.exportText().contains("| FAILED"))
    }

    @Test fun nonzeroNativeConntrackRestoreCannotReportSuccess() = runBlocking {
        store.putRuntime("ct_max", "100000")
        shell.writeResult = ShellResult(1, "")
        kernel.setConntrack(false)
        assertTrue(log.exportText().contains("restores failed | FAILED"))
    }

    @Test fun dataSaverRejectsUntrustedIngressBeforeRestore() = runBlocking {
        for (original in listOf("1';reboot;#", "-1", "１２", "9999999999999999999999")) {
            store.putRuntime("saver_original_ingress", original)
            kernel.setDataSaver(false)
            val script = shell.commands.last()
            assertFalse(script.contains(original))
            assertEquals("settings delete ingress_rate_limit_bytes_per_second", script)
        }
        store.putRuntime("saver_original_ingress", "1234")
        kernel.setDataSaver(false)
        assertTrue(shell.commands.last().endsWith("ingress_rate_limit_bytes_per_second 1234"))
    }

    @Test fun ipv6BackupFailureIsVisibleInsteadOfSuccess() = runBlocking {
        shell.commandResults["ipv6"] = ShellResult(1, "BACKUP_FAILED")
        kernel.setIpv6Disabled(true, false)
        assertTrue(log.exportText().contains("| FAILED"))
        assertFalse(log.exportText().contains("IPv6 disabled"))
    }

    @Test fun ipv6PartialWriteFailureIsVisibleInsteadOfSuccess() = runBlocking {
        shell.commandResults["ipv6"] = ShellResult(1, "MISS /proc/sys/net/ipv6/conf/all/disable_ipv6\nRESULT 1 3")
        kernel.setIpv6Disabled(true, true)
        assertTrue(log.exportText().contains("| FAILED"))
    }

    @Test fun ipv6OptimizeCannotDiscardNonzeroExitOrBackupFailure() = runBlocking {
        shell.commandResults["ipv6opt"] = ShellResult(1, "RESULT 0 7")
        kernel.setIpv6Optimize(true)
        assertTrue(log.exportText().contains("| FAILED"))
    }

    @Test fun presetDoesNotChangeKernelWithoutAPersistedOriginal() = runBlocking {
        val key = "/proc/sys/net/core/netdev_max_backlog"
        shell.sysctls[key] = "123"
        File(context.filesDir, "system_backup").writeText("blocks backup directory creation")
        assertFalse(kernel.applyPreset(Preset.GAME))
        assertEquals("123", shell.sysctls[key])
    }

    @Test fun tcpDoesNotChangeKernelWithoutAPersistedOriginal() = runBlocking {
        val key = "/proc/sys/net/ipv4/tcp_congestion_control"
        shell.sysctls[key] = "cubic"
        shell.sysctls["/proc/sys/net/ipv4/tcp_available_congestion_control"] = "cubic bbr"
        File(context.filesDir, "system_backup").writeText("blocks backup directory creation")
        assertNull(kernel.setTcp("bbr"))
        assertEquals("cubic", shell.sysctls[key])
    }

    @Test fun signedVendorValueSurvivesPresetAndProcessRestart() = runBlocking {
        val key = "/proc/sys/net/ipv4/tcp_adv_win_scale"
        shell.sysctls[key] = "-31"
        kernel.applyPreset(Preset.GAME)
        assertEquals("1", shell.sysctls[key])
        val restarted = KernelTuner(Scripts(native), store, log, native)
        restarted.applyPreset(Preset.DEFAULT)
        assertEquals("-31", shell.sysctls[key])
    }

    @Test fun privateDnsRestoresAbsentSettings() = runBlocking {
        val dns = DnsController(Scripts(native), NetworkProbe(Scripts(native), store, native), log, store)
        dns.apply("dns.google")
        assertEquals("hostname", shell.settings["private_dns_mode"])
        assertTrue(dns.restoreOriginal())
        assertNull(shell.settings["private_dns_mode"])
        assertNull(shell.settings["private_dns_specifier"])
    }

    @Test fun privateDnsPreservesSpecifierEvenWhenModeIsOff() = runBlocking {
        shell.settings["private_dns_mode"] = "off"
        shell.settings["private_dns_specifier"] = "old.example"
        val dns = DnsController(Scripts(native), NetworkProbe(Scripts(native), store, native), log, store)
        dns.apply("dns.google")
        assertTrue(dns.restoreOriginal())
        assertEquals("off", shell.settings["private_dns_mode"])
        assertEquals("old.example", shell.settings["private_dns_specifier"])
    }

    @Test fun numericAddressIsRejectedAsPrivateDnsHostname() {
        assertFalse(DnsProviders.isValidHost("1.1.1.1"))
        assertTrue(DnsProviders.isValidHost("dns.google"))
    }

    @Test fun defaultDnsSelectionRestoresOriginalProvider() = runBlocking {
        shell.settings["private_dns_mode"] = "hostname"
        shell.settings["private_dns_specifier"] = "old.example"
        val dns = DnsController(Scripts(native), NetworkProbe(Scripts(native), store, native), log, store)
        dns.apply("dns.google")
        dns.apply(TweakConfig.DNS_DEFAULT)
        assertEquals("hostname", shell.settings["private_dns_mode"])
        assertEquals("old.example", shell.settings["private_dns_specifier"])
    }

    @Test fun defaultDnsWithoutBackupLeavesSystemSettingsUntouched() = runBlocking {
        shell.settings["private_dns_mode"] = "off"
        val dns = DnsController(Scripts(native), NetworkProbe(Scripts(native), store, native), log, store)
        dns.apply(TweakConfig.DNS_DEFAULT)
        assertEquals("off", shell.settings["private_dns_mode"])
    }

    @Test fun uninstallRestoresCapturedPrivateDns() = runBlocking {
        store.putRuntime("dns_original_saved", "1")
        store.putRuntime("dns_original_mode", "hostname")
        store.putRuntime("dns_original_specifier", "old.example")
        shell.settings["private_dns_mode"] = "hostname"
        shell.settings["private_dns_specifier"] = "dns.google"
        val engine = TweakEngine(context, native, Scripts(native), store, log)
        assertTrue(engine.restoreForUninstall())
        assertTrue("restore" in shell.commands)
        assertFalse(shell.commands.any { it.startsWith("settings put") || it.startsWith("settings delete") })
        assertTrue("restore-dns put private_dns_specifier old.example" in shell.commands)
        assertEquals("hostname", shell.settings["private_dns_mode"])
        assertEquals("old.example", shell.settings["private_dns_specifier"])
    }

    @Test fun failedDnsReadCannotOverwriteOriginalSettings() = runBlocking {
        shell.settings["private_dns_mode"] = "off"
        shell.failSettingsReads = true
        val dns = DnsController(Scripts(native), NetworkProbe(Scripts(native), store, native), log, store)
        dns.apply("dns.google")
        assertEquals("off", shell.settings["private_dns_mode"])
        assertNull(store.runtime("dns_original_saved"))
    }

    @Test fun failedDnsVerificationCannotReportRestoreSuccess() = runBlocking {
        val dns = DnsController(Scripts(native), NetworkProbe(Scripts(native), store, native), log, store)
        dns.apply("dns.google")
        shell.failSettingsReads = true
        assertFalse(dns.restoreOriginal())
    }

    @Test fun hotspotRelaxationCapturesDnsBeforeChangingIt() = runBlocking {
        shell.settings["private_dns_mode"] = "hostname"
        shell.settings["private_dns_specifier"] = "old.example"
        shell.softAp = true
        val dns = DnsController(Scripts(native), NetworkProbe(Scripts(native), store, native), log, store)
        dns.sync(TweakConfig(dnsManual = "dns.google"))
        assertEquals("opportunistic", shell.settings["private_dns_mode"])
        assertEquals("hostname", store.runtime("dns_original_mode"))
        assertEquals("old.example", store.runtime("dns_original_specifier"))
    }

    @Test fun driverMultiqueueRootIsReportedAsASkipNotAFailure() = runBlocking {
        // On Android the default interface usually carries the driver's mq
        // root. The native side writes nothing to it and prints MQROOT; that
        // must read as an intentional skip, never as "Traffic control failed".
        shell.commandResults["tc"] = ShellResult(0, "MQROOT ccmni0")
        kernel.initTrafficControl("default")
        val text = log.exportText()
        assertTrue(text.contains("ccmni0 keeps the driver's multiqueue qdisc"))
        assertTrue(text.contains("| INFO"))
        assertFalse(text.contains("Traffic control failed"))
    }

    private class DeviceTransport : DaemonTransport {
        val commands = mutableListOf<String>()
        val commandResults = mutableMapOf<String, ShellResult>()
        var writeResult: ShellResult? = null
        val sysctls = linkedMapOf<String, String>()
        val settings = linkedMapOf<String, String>()
        var failSettingsReads = false
        var softAp = false
        override suspend fun execute(cmd: String, args: List<String>, timeoutMs: Long): ShellResult {
            commands += (listOf(cmd) + args).joinToString(" ")
            commandResults[cmd]?.let { return it }
            if (cmd == "selftest") return ShellResult(0, "OK 1")
            if (cmd == "sysctl-read") {
                return ShellResult(0, sysctls.filterKeys { it in args }
                    .entries.joinToString("\n") { "V ${it.key} ${it.value}" })
            }
            if (cmd == "sysctl-write") {
                writeResult?.let { return it }
                args.forEach { sysctls[it.substringBefore('=')] = it.substringAfter('=') }
                return ShellResult(0, "")
            }
            if (cmd == "qdisc") return ShellResult(0, "QDISC none")
            if (cmd == "softap") return ShellResult(0, if (softAp) "AP ap0" else "AP")
            if (cmd == "settings" || cmd == "restore-dns") {
                if (args[0] == "get") {
                    if (failSettingsReads) return ShellResult(127, "")
                    return ShellResult(0, settings[args[1]] ?: "null")
                }
                if (args[0] == "delete") settings.remove(args[1])
                if (args[0] == "put") settings[args[1]] = args[2]
            }
            return ShellResult(0, "")
        }
    }
}
