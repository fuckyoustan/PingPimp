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

    /** iptables waits for the netd lock instead of failing when netd is mid-rule. */
    private val w = "-w"

    private var usersCache: List<Int>? = null

    /** DSCP capability of this kernel/ROM, probed once (the probe adds/removes a rule). */
    private var dscpCache: Boolean? = null

    fun uidOf(packageName: String): Int? =
        runCatching { context.packageManager.getApplicationInfo(packageName, 0).uid }.getOrNull()

    private suspend fun users(): List<Int> {
        usersCache?.let { return it }
        val out = shell.run("pm list users 2>/dev/null").output
        val ids = Regex("UserInfo\\{(\\d+):").findAll(out).mapNotNull { it.groupValues[1].toIntOrNull() }.toList()
        usersCache = ids.ifEmpty { listOf(0) }
        return usersCache!!
    }

    /**
     * Every UID the package runs under: user 0 plus clone and work profiles
     * (uid = userId * 100000 + appId). A plain user-0 uid only blocked the main
     * profile, so the same app kept its network inside a cloned profile.
     * Rules for profiles where the app is not installed simply never match.
     */
    suspend fun uidsOf(packageName: String): List<Int> {
        val base = uidOf(packageName) ?: return emptyList()
        if (base >= 100000) return listOf(base) // shared/system uid: no per-user clones
        return users().map { it * 100000 + base }.distinct()
    }

    private fun rejectRule(uid: Int): String =
        "-m owner --uid-owner $uid -j REJECT"

    private fun boostRule(uid: Int, action: String): String =
        "-m owner --uid-owner $uid $action"

    suspend fun isolate(packageName: String): Boolean {
        val uids = uidsOf(packageName)
        if (uids.isEmpty()) return false
        val insert = uids.joinToString("\n") { uid ->
            "iptables $w -C OUTPUT ${rejectRule(uid)} 2>/dev/null || iptables $w -I OUTPUT ${rejectRule(uid)}\n" +
                "ip6tables $w -C OUTPUT ${rejectRule(uid)} 2>/dev/null || ip6tables $w -I OUTPUT ${rejectRule(uid)}"
        }
        shell.run(insert)
        // Honest logging: the rule is only reported as installed once it
        // verifies in both tables - a rejected insert used to log success.
        val missing = uids.count { uid ->
            !shell.run("iptables $w -C OUTPUT ${rejectRule(uid)} 2>/dev/null").ok ||
                !shell.run("ip6tables $w -C OUTPUT ${rejectRule(uid)} 2>/dev/null").ok
        }
        return if (missing == 0) {
            log.add("Isolated app $packageName (uid ${uids.joinToString()})")
            true
        } else {
            log.add("Isolation incomplete for $packageName ($missing/${uids.size} uids without a rule)", LogStatus.FAILED)
            false
        }
    }

    suspend fun restore(packageName: String) {
        val uids = uidsOf(packageName)
        if (uids.isEmpty()) return
        val script = uids.joinToString("\n") { uid ->
            "while iptables $w -D OUTPUT ${rejectRule(uid)} 2>/dev/null; do :; done\n" +
                "while ip6tables $w -D OUTPUT ${rejectRule(uid)} 2>/dev/null; do :; done"
        }
        shell.run(script)
        log.add("Restored app $packageName (uid ${uids.joinToString()})")
    }

    suspend fun isolateAll(packages: Set<String>) {
        packages.forEach { isolate(it) }
    }

    /**
     * Cheap periodic check for the daemon: one combined script verifies every
     * isolated uid's rule, missing ones are re-installed. Nothing is logged when
     * everything is still in place.
     */
    suspend fun verifyIsolation(packages: Set<String>) {
        if (packages.isEmpty()) return
        val uids = packages.flatMap { uidsOf(it) }.distinct()
        if (uids.isEmpty()) return
        val check = uids.joinToString("\n") { uid ->
            "iptables $w -C OUTPUT ${rejectRule(uid)} 2>/dev/null || echo \"MISS $uid\"\n" +
                "ip6tables $w -C OUTPUT ${rejectRule(uid)} 2>/dev/null || echo \"MISS $uid\""
        }
        val missing = shell.run(check).output.lineSequence()
            .filter { it.startsWith("MISS ") }
            .mapNotNull { it.removePrefix("MISS ").trim().toIntOrNull() }
            .distinct()
            .toSet()
        if (missing.isEmpty()) return
        log.add("Isolation rules had vanished (netd restart?); re-installing ${missing.size} rule(s)", LogStatus.INFO)
        val fix = missing.joinToString("\n") { uid ->
            "iptables $w -C OUTPUT ${rejectRule(uid)} 2>/dev/null || iptables $w -I OUTPUT ${rejectRule(uid)}\n" +
                "ip6tables $w -C OUTPUT ${rejectRule(uid)} 2>/dev/null || ip6tables $w -I OUTPUT ${rejectRule(uid)}"
        }
        shell.run(fix)
    }

    private suspend fun dscpSupported(): Boolean {
        dscpCache?.let { return it }
        val rule = "OUTPUT -m owner --uid-owner 99999 -j DSCP --set-dscp 46"
        val added = shell.run("iptables $w -t mangle -A $rule 2>/dev/null").ok
        if (added) shell.run("iptables $w -t mangle -D $rule 2>/dev/null")
        dscpCache = added
        return added
    }

    /** Returns how many of [packages] got a *verified* rule. */
    suspend fun applyBoost(packages: Set<String>): Int {
        val dscp = dscpSupported()
        val action = if (dscp) "-j DSCP --set-dscp 46" else "-j MARK --set-mark $boostMark"
        var count = 0
        for (pkg in packages) {
            val uids = uidsOf(pkg)
            if (uids.isEmpty()) continue
            val script = uids.joinToString("\n") { uid ->
                "iptables $w -t mangle -C OUTPUT ${boostRule(uid, action)} 2>/dev/null || iptables $w -t mangle -I OUTPUT ${boostRule(uid, action)}\n" +
                    "ip6tables $w -t mangle -C OUTPUT ${boostRule(uid, action)} 2>/dev/null || ip6tables $w -t mangle -I OUTPUT ${boostRule(uid, action)}"
            }
            shell.run(script)
            val verified = uids.count { uid ->
                shell.run("iptables $w -t mangle -C OUTPUT ${boostRule(uid, action)} 2>/dev/null").ok &&
                    shell.run("ip6tables $w -t mangle -C OUTPUT ${boostRule(uid, action)} 2>/dev/null").ok
            }
            if (verified == uids.size) count++
        }
        return count
    }

    suspend fun removeBoost(packageName: String) {
        val uids = uidsOf(packageName)
        if (uids.isEmpty()) return
        val actions = listOf("-j DSCP --set-dscp 46", "-j MARK --set-mark $boostMark")
        val script = buildString {
            actions.forEach { action ->
                uids.forEach { uid ->
                    append("while iptables $w -t mangle -D OUTPUT ${boostRule(uid, action)} 2>/dev/null; do :; done\n")
                    append("while ip6tables $w -t mangle -D OUTPUT ${boostRule(uid, action)} 2>/dev/null; do :; done\n")
                }
            }
        }
        shell.run(script)
    }
}
