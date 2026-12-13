package org.pingpimp.tweaks

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.pingpimp.root.Shell
import org.pingpimp.root.ShellResult
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppFirewallTest {
    @Test fun boostIsIncompleteWhenIpv6RuleIsMissing() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val shell = object : Shell {
            override suspend fun isRoot() = true
            override suspend fun run(script: String, timeoutMs: Long): ShellResult = when {
                script.startsWith("pm list users") -> ShellResult(0, "UserInfo{0:Owner:13}")
                script.startsWith("ip6tables") && " -C OUTPUT " in script -> ShellResult(1, "")
                else -> ShellResult(0, "")
            }
        }
        val firewall = AppFirewall(context, shell, TweakLog(File(context.cacheDir, "firewall-test.log")))
        assertEquals(0, firewall.applyBoost(setOf(context.packageName)))
    }
}
