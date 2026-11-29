package org.pingpimp.tweaks

import android.content.Context
import org.pingpimp.root.Shell

/** Per-app network rules: isolate (reject all traffic) and boost (DSCP 46 or fwmark for the CAKE/prio queue). */
class AppFirewall(
    private val context: Context,
    private val shell: Shell,
    private val log: TweakLog,
) {
    private val boostMark = "0x40000000/0x40000000"

    fun uidOf(packageName: String): Int? =
        runCatching { context.packageManager.getApplicationInfo(packageName, 0).uid }.getOrNull()

    suspend fun isolate(packageName: String): Boolean {
        val uid = uidOf(packageName) ?: return false
        shell.run(
            "iptables -C OUTPUT -m owner --uid-owner $uid -j REJECT 2>/dev/null || " +
                "iptables -I OUTPUT -m owner --uid-owner $uid -j REJECT\n" +
                "ip6tables -C OUTPUT -m owner --uid-owner $uid -j REJECT 2>/dev/null || " +
                "ip6tables -I OUTPUT -m owner --uid-owner $uid -j REJECT",
        )
        log.add("Isolated app UID: $uid ($packageName)")
        return true
    }

    suspend fun restore(packageName: String) {
        val uid = uidOf(packageName) ?: return
        shell.run(
            "while iptables -D OUTPUT -m owner --uid-owner $uid -j REJECT 2>/dev/null; do :; done\n" +
                "while ip6tables -D OUTPUT -m owner --uid-owner $uid -j REJECT 2>/dev/null; do :; done",
        )
        log.add("Restored app UID: $uid ($packageName)")
    }

    suspend fun isolateAll(packages: Set<String>) {
        packages.forEach { isolate(it) }
    }

    private suspend fun dscpSupported(): Boolean {
        val rule = "OUTPUT -m owner --uid-owner 99999 -j DSCP --set-dscp 46"
        val added = shell.run("iptables -t mangle -A $rule 2>/dev/null").ok
        if (added) shell.run("iptables -t mangle -D $rule 2>/dev/null")
        return added
    }

    /** Returns how many of [packages] got a rule. */
    suspend fun applyBoost(packages: Set<String>): Int {
        val dscp = dscpSupported()
        var count = 0
        for (pkg in packages) {
            val uid = uidOf(pkg) ?: continue
            val action = if (dscp) "-j DSCP --set-dscp 46" else "-j MARK --set-mark $boostMark"
            shell.run(
                "iptables -t mangle -C OUTPUT -m owner --uid-owner $uid $action 2>/dev/null || " +
                    "iptables -t mangle -I OUTPUT -m owner --uid-owner $uid $action\n" +
                    "ip6tables -t mangle -C OUTPUT -m owner --uid-owner $uid $action 2>/dev/null || " +
                    "ip6tables -t mangle -I OUTPUT -m owner --uid-owner $uid $action",
            )
            count++
        }
        return count
    }

    suspend fun removeBoost(packageName: String) {
        val uid = uidOf(packageName) ?: return
        val rules = listOf("-j DSCP --set-dscp 46", "-j MARK --set-mark $boostMark")
        val script = rules.joinToString("\n") { action ->
            "while iptables -t mangle -D OUTPUT -m owner --uid-owner $uid $action 2>/dev/null; do :; done\n" +
                "while ip6tables -t mangle -D OUTPUT -m owner --uid-owner $uid $action 2>/dev/null; do :; done"
        }
        shell.run(script)
    }
}
