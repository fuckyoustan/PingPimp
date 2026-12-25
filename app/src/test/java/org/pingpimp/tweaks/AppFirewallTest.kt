package org.pingpimp.tweaks

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.pingpimp.ipc.DaemonTransport
import org.pingpimp.root.NativeTweak
import org.pingpimp.root.Scripts
import org.pingpimp.root.ShellResult
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppFirewallTest {
    @Test fun boostIsIncompleteWhenIpv6RuleIsMissing() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val device = DaemonTransport { cmd, _, _ ->
            when (cmd) {
                "selftest" -> ShellResult(0, "OK 1")
                "users" -> ShellResult(0, "UserInfo{0:Owner:13}")
                "firewall" -> ShellResult(1, "ip6tables")
                else -> ShellResult(0, "")
            }
        }
        val firewall = AppFirewall(context, Scripts(NativeTweak(device)), TweakLog(File(context.cacheDir, "firewall-test.log")))
        assertEquals(0, firewall.applyBoost(setOf(context.packageName)))
    }
}
