package org.pingpimp.tweaks

import android.content.Context
import androidx.core.content.edit
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** User configuration plus a small key/value area for backups and caches that outlive the process. */
class SettingsStore(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("pingpimp", Context.MODE_PRIVATE)

    private val _config = MutableStateFlow(read())
    val config: StateFlow<TweakConfig> = _config.asStateFlow()

    fun update(transform: (TweakConfig) -> TweakConfig) {
        val next = transform(_config.value)
        _config.value = next
        write(next)
    }

    fun runtime(key: String): String? = sp.getString("rt_$key", null)

    fun putRuntime(key: String, value: String?) {
        sp.edit { if (value == null) remove("rt_$key") else putString("rt_$key", value) }
    }

    /** Drops every runtime key that starts with [prefix]. */
    fun clearRuntime(prefix: String) {
        sp.edit {
            sp.all.keys.filter { it.startsWith("rt_$prefix") }.forEach { remove(it) }
        }
    }

    // --- original-value backups on disk -------------------------------------
    // Preset and TCP backups are files, not prefs: the Default preset and the
    // Kernel default TCP option read these exact values back.

    private val backupDir = File(context.applicationContext.filesDir, "system_backup")

    /** Reads one `key=value` backup file; a missing file reads as empty. */
    fun readBackup(name: String): Map<String, String> {
        val file = File(backupDir, name)
        if (!file.isFile) return emptyMap()
        return runCatching {
            file.readLines().mapNotNull { line ->
                val at = line.indexOf('=')
                if (at <= 0) null else line.substring(0, at) to line.substring(at + 1)
            }.toMap()
        }.getOrDefault(emptyMap())
    }

    fun hasBackup(name: String): Boolean = File(backupDir, name).isFile

    /** A failed save leaves the previous backup intact; callers must not tweak without one. */
    fun writeBackup(name: String, values: Map<String, String>): Boolean {
        var temporary: File? = null
        return runCatching {
            backupDir.mkdirs()
            val pending = File.createTempFile("backup-", ".tmp", backupDir)
            temporary = pending
            FileOutputStream(pending).use { out ->
                out.write(values.entries.joinToString("\n") { "${it.key}=${it.value}" }.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            Files.move(pending.toPath(), File(backupDir, name).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            true
        }.getOrDefault(false).also { temporary?.delete() }
    }

    /** True until the first boot-apply finished; the first boot waits longer for Wi-Fi and RIL. */
    var firstRun: Boolean
        get() = !sp.getBoolean("configured", false)
        set(value) = sp.edit { putBoolean("configured", !value) }

    private fun read(): TweakConfig {
        val toggles = Toggle.entries.mapNotNull { t ->
            if (sp.contains("t_${t.key}")) t to sp.getBoolean("t_${t.key}", false) else null
        }.toMap()
        val ipv6Mode = if (sp.contains("ipv6_mode")) {
            Ipv6Mode.fromId(sp.getString("ipv6_mode", null))
        } else {
            // One-time migration from the pre-12.14 toggle pair: whichever
            // half was on becomes the new mode. write() then persists
            // ipv6_mode and drops the old keys, so the pair never returns.
            when {
                sp.getBoolean("t_ipv6_state", false) -> Ipv6Mode.DISABLE
                sp.getBoolean("t_ipv6_opt", false) -> Ipv6Mode.OPTIMIZE
                else -> Ipv6Mode.SYSTEM
            }
        }
        return TweakConfig(
            preset = Preset.fromId(sp.getString("preset", null)),
            autoMode = sp.getBoolean("auto_mode", false),
            ipv6Mode = ipv6Mode,
            tcpAlgo = sp.getString("tcp_algo", "").orEmpty(),
            dnsManual = sp.getString("dns_manual", TweakConfig.DNS_DEFAULT).orEmpty(),
            dnsWifi = sp.getString("dns_wifi", TweakConfig.DNS_DEFAULT).orEmpty(),
            dnsMobile = sp.getString("dns_mobile", TweakConfig.DNS_DEFAULT).orEmpty(),
            toggles = toggles,
            isolated = sp.getStringSet("isolated", emptySet()).orEmpty().toSet(),
            boosted = sp.getStringSet("boosted", emptySet()).orEmpty().toSet(),
            runInBackground = sp.getBoolean("run_in_background", true),
            hideNotification = sp.getBoolean("hide_notification", false),
            theme = runCatching { ThemeMode.valueOf(sp.getString("theme", "SYSTEM").orEmpty()) }
                .getOrDefault(ThemeMode.SYSTEM),
            dynamicColor = sp.getBoolean("dynamic_color", true),
            language = sp.getString("language", "system").orEmpty().ifBlank { "system" },
            floatingNav = sp.getBoolean("floating_nav", false),
            customBanner = sp.getString("custom_banner", "").orEmpty(),
        )
    }

    private fun write(c: TweakConfig) {
        sp.edit {
            putString("preset", c.preset.id)
            putBoolean("auto_mode", c.autoMode)
            putString("ipv6_mode", c.ipv6Mode.id)
            // The toggle pair became the ipv6_mode picker; drop the stale keys
            // so a downgrade->upgrade cycle cannot resurrect half-applied state.
            remove("t_ipv6_state")
            remove("t_ipv6_opt")
            putString("tcp_algo", c.tcpAlgo)
            putString("dns_manual", c.dnsManual)
            putString("dns_wifi", c.dnsWifi)
            putString("dns_mobile", c.dnsMobile)
            Toggle.entries.forEach { t ->
                val v = c.toggles[t]
                if (v == null) remove("t_${t.key}") else putBoolean("t_${t.key}", v)
            }
            putStringSet("isolated", c.isolated)
            putStringSet("boosted", c.boosted)
            putBoolean("run_in_background", c.runInBackground)
            putBoolean("hide_notification", c.hideNotification)
            putString("theme", c.theme.name)
            putBoolean("dynamic_color", c.dynamicColor)
            putString("language", c.language)
            putBoolean("floating_nav", c.floatingNav)
            putString("custom_banner", c.customBanner)
        }
    }
}
