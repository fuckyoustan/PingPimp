package org.pingpimp.tweaks

import android.content.Context
import org.pingpimp.root.Scripts

class AppFirewall(
    private val context: Context,
    private val scripts: Scripts,
    private val log: TweakLog,
) {
    private var usersCache: List<Int>? = null
    private var dscpCache: Boolean? = null

    fun uidOf(packageName: String): Int? =
        runCatching { context.packageManager.getApplicationInfo(packageName, 0).uid }.getOrNull()

    private suspend fun users(): List<Int> {
        usersCache?.let { return it }
        val out = scripts.run("users").output
        val ids = Regex("UserInfo\\{(\\d+):").findAll(out).mapNotNull { it.groupValues[1].toIntOrNull() }.toList()
        if (ids.isNotEmpty()) usersCache = ids
        return ids.ifEmpty { listOf(0) }
    }

    suspend fun uidsOf(packageName: String): List<Int> {
        val base = uidOf(packageName) ?: return emptyList()
        if (base >= 100000) return listOf(base)
        return users().map { it * 100000 + base }.distinct()
    }

    private suspend fun rule(action: String, kind: String, uid: Int) =
        scripts.run("firewall", action, kind, uid.toString()).ok

    suspend fun isolate(packageName: String): Boolean {
        val uids = uidsOf(packageName)
        if (uids.isEmpty()) return false
        val missing = uids.count { !rule("ensure", "isolate", it) }
        if (missing == 0) log.add("Isolated app $packageName (uid ${uids.joinToString()})")
        else log.add("Isolation incomplete for $packageName ($missing/${uids.size} uids without a rule)", LogStatus.FAILED)
        return missing == 0
    }

    suspend fun restore(packageName: String) {
        val uids = uidsOf(packageName)
        if (uids.isEmpty()) return
        if (uids.count { rule("remove", "isolate", it) } == uids.size) {
            log.add("Restored app $packageName (uid ${uids.joinToString()})")
        } else log.add("Restore failed for $packageName", LogStatus.FAILED)
    }

    suspend fun isolateAll(packages: Set<String>) = packages.forEach { isolate(it) }

    suspend fun verifyIsolation(packages: Set<String>) {
        packages.flatMap { uidsOf(it) }.distinct().forEach { uid ->
            if (!rule("check", "isolate", uid) && !rule("ensure", "isolate", uid)) {
                log.add("Could not restore isolation for uid $uid", LogStatus.FAILED)
            }
        }
    }

    suspend fun applyBoost(packages: Set<String>): Int {
        if (packages.isEmpty()) return 0
        val dscp = dscpCache ?: scripts.run("dscp").ok.also { dscpCache = it }
        val kind = if (dscp) "dscp" else "mark"
        return packages.count { pkg ->
            val uids = uidsOf(pkg)
            uids.isNotEmpty() && uids.count { rule("ensure", kind, it) } == uids.size
        }
    }

    suspend fun removeBoost(packageName: String) {
        for (uid in uidsOf(packageName)) {
            rule("remove", "dscp", uid)
            rule("remove", "mark", uid)
        }
    }
}
