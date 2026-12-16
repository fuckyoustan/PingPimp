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
import org.pingpimp.root.Shell
import org.pingpimp.root.ShellResult
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RootTweakRegressionTest {
    private lateinit var context: Application
    private lateinit var store: SettingsStore
    private lateinit var shell: DeviceShell
    private lateinit var native: NativeTweak
    private lateinit var log: TweakLog
    private lateinit var kernel: KernelTuner

    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("pingpimp", 0).edit().clear().commit()
        File(context.filesDir, "system_backup").deleteRecursively()
        val libDir = File(context.cacheDir, "native").apply { mkdirs() }
        File(libDir, "libpingtweak.so").writeText("fixture; never executed")
        context.applicationInfo.nativeLibraryDir = libDir.path
        store = SettingsStore(context)
        shell = DeviceShell()
        native = NativeTweak(context, shell)
        log = TweakLog(File(context.cacheDir, "root-tweak-test.log").apply { delete() })
        kernel = KernelTuner(shell, Scripts(native), store, log, native)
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

    @Test fun dataSaverRejectsUntrustedIngressBeforeRootShellReplay() = runBlocking {
        for (original in listOf("1';reboot;#", "-1", "１２", "9999999999999999999999")) {
            store.putRuntime("saver_original_ingress", original)
            kernel.setDataSaver(false)
            val script = shell.commands.last()
            assertFalse(script.contains(original))
            assertTrue(script.contains("cmd settings delete global ingress_rate_limit_bytes_per_second"))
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
        val restarted = KernelTuner(shell, Scripts(native), store, log, native)
        restarted.applyPreset(Preset.DEFAULT)
        assertEquals("-31", shell.sysctls[key])
    }

    @Test fun privateDnsRestoresAbsentSettings() = runBlocking {
        val dns = DnsController(shell, NetworkProbe(Scripts(native), store, native), log, store)
        dns.apply("dns.google")
        assertEquals("hostname", shell.settings["private_dns_mode"])
        assertTrue(dns.restoreOriginal())
        assertNull(shell.settings["private_dns_mode"])
        assertNull(shell.settings["private_dns_specifier"])
    }

    @Test fun privateDnsPreservesSpecifierEvenWhenModeIsOff() = runBlocking {
        shell.settings["private_dns_mode"] = "off"
        shell.settings["private_dns_specifier"] = "old.example"
        val dns = DnsController(shell, NetworkProbe(Scripts(native), store, native), log, store)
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
        val dns = DnsController(shell, NetworkProbe(Scripts(native), store, native), log, store)
        dns.apply("dns.google")
        dns.apply(TweakConfig.DNS_DEFAULT)
        assertEquals("hostname", shell.settings["private_dns_mode"])
        assertEquals("old.example", shell.settings["private_dns_specifier"])
    }

    @Test fun defaultDnsWithoutBackupLeavesSystemSettingsUntouched() = runBlocking {
        shell.settings["private_dns_mode"] = "off"
        val dns = DnsController(shell, NetworkProbe(Scripts(native), store, native), log, store)
        dns.apply(TweakConfig.DNS_DEFAULT)
        assertEquals("off", shell.settings["private_dns_mode"])
    }

    @Test fun uninstallRestoresCapturedPrivateDns() = runBlocking {
        store.putRuntime("dns_original_saved", "1")
        store.putRuntime("dns_original_mode", "hostname")
        store.putRuntime("dns_original_specifier", "old.example")
        shell.settings["private_dns_mode"] = "hostname"
        shell.settings["private_dns_specifier"] = "dns.google"
        val engine = TweakEngine(context, shell, native, Scripts(native), store, log)
        assertTrue(engine.restoreForUninstall())
        assertEquals("hostname", shell.settings["private_dns_mode"])
        assertEquals("old.example", shell.settings["private_dns_specifier"])
    }

    @Test fun failedDnsReadCannotOverwriteOriginalSettings() = runBlocking {
        shell.settings["private_dns_mode"] = "off"
        shell.failSettingsReads = true
        val dns = DnsController(shell, NetworkProbe(Scripts(native), store, native), log, store)
        dns.apply("dns.google")
        assertEquals("off", shell.settings["private_dns_mode"])
        assertNull(store.runtime("dns_original_saved"))
    }

    @Test fun failedDnsVerificationCannotReportRestoreSuccess() = runBlocking {
        val dns = DnsController(shell, NetworkProbe(Scripts(native), store, native), log, store)
        dns.apply("dns.google")
        shell.failSettingsReads = true
        assertFalse(dns.restoreOriginal())
    }

    @Test fun hotspotRelaxationCapturesDnsBeforeChangingIt() = runBlocking {
        shell.settings["private_dns_mode"] = "hostname"
        shell.settings["private_dns_specifier"] = "old.example"
        shell.softAp = true
        val dns = DnsController(shell, NetworkProbe(Scripts(native), store, native), log, store)
        dns.sync(TweakConfig(dnsManual = "dns.google"))
        assertEquals("opportunistic", shell.settings["private_dns_mode"])
        assertEquals("hostname", store.runtime("dns_original_mode"))
        assertEquals("old.example", store.runtime("dns_original_specifier"))
    }

    @Test fun driverMultiqueueRootIsReportedAsASkipNotAFailure() = runBlocking {
        // On Android the default interface usually carries the driver's mq
        // root. The native side now refuses to replace it and prints MQROOT;
        // that must read as an intentional skip, never as "Traffic control
        // failed" (the CI #138 outage report started exactly here).
        shell.commandResults["tc"] = ShellResult(0, "MQROOT ccmni0")
        kernel.initTrafficControl("default")
        val text = log.exportText()
        assertTrue(text.contains("ccmni0 keeps the driver's multiqueue qdisc"))
        assertTrue(text.contains("| INFO"))
        assertFalse(text.contains("Traffic control failed"))
    }

    @Test fun autoSelectedShaperIsReportedByName() = runBlocking {
        // The native side probes which qdiscs the device accepts and prints
        // "SHAPER <iface> <kind>" only when at least two were accepted, so the
        // log names what was actually installed instead of a hardcoded shaper.
        shell.commandResults["tc"] = ShellResult(0, "SHAPER wlan0 fq_codel")
        kernel.initTrafficControl("default")
        val text = log.exportText()
        assertTrue(text.contains("Applied fq_codel on wlan0"))
        assertTrue(text.contains("| SUCCESS"))
        assertFalse(text.contains("Traffic control failed"))
    }

    /** In-memory Android command boundary: no su, sysctl, or firewall is executed. */
    private class DeviceShell : Shell {
        val commands = mutableListOf<String>()
        val commandResults = mutableMapOf<String, ShellResult>()
        var writeResult: ShellResult? = null
        val sysctls = linkedMapOf<String, String>()
        val settings = linkedMapOf<String, String>()
        var failSettingsReads = false
        var softAp = false
        override suspend fun isRoot() = true
        override suspend fun run(script: String, timeoutMs: Long): ShellResult {
            commands += script
            if (script.endsWith(" selftest")) return ShellResult(0, "OK 1")
            commandResults.entries.firstOrNull { "'${it.key}'" in script }?.let { return it.value }
            if ("'sysctl-read'" in script) {
                return ShellResult(0, sysctls.filterKeys { "'$it'" in script }
                    .entries.joinToString("\n") { "V ${it.key} ${it.value}" })
            }
            if ("'sysctl-write'" in script) {
                writeResult?.let { return it }
                Regex("'(/proc/sys/net/[^'=]+)=([^']*)'").findAll(script).forEach {
                    sysctls[it.groupValues[1]] = it.groupValues[2]
                }
                return ShellResult(0, "")
            }
            if ("'qdisc'" in script) return ShellResult(0, "QDISC none")
            if ("'softap'" in script) return ShellResult(0, if (softAp) "AP ap0" else "AP")
            for (line in script.lines()) {
                val fields = line.split(' ')
                if (fields.take(3) == listOf("settings", "get", "global")) {
                    if (failSettingsReads) return ShellResult(127, "")
                    return ShellResult(0, settings[fields[3]] ?: "null")
                }
                if (fields.take(3) == listOf("settings", "delete", "global")) settings.remove(fields[3])
                if (fields.take(3) == listOf("settings", "put", "global")) settings[fields[3]] = fields[4].trim('\'')
            }
            return ShellResult(0, "")
        }
    }
}
