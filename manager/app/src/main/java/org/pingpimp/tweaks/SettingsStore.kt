package org.pingpimp.tweaks

import android.content.Context
import androidx.core.content.edit
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

class SettingsStore(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("pingpimp", Context.MODE_PRIVATE)
    private val dir = File(context.applicationContext.filesDir, "system_backup")
    val log = TweakLog(File(context.applicationContext.filesDir, "pingpimp.log"))
    private val current = MutableStateFlow(TweakConfig(
        theme = runCatching { ThemeMode.valueOf(sp.getString("theme", "SYSTEM").orEmpty()) }.getOrDefault(ThemeMode.SYSTEM),
        dynamicColor = sp.getBoolean("dynamic_color", true),
        language = sp.getString("language", "system").orEmpty(),
        floatingNav = sp.getBoolean("floating_nav", false),
        customBanner = sp.getString("custom_banner", "").orEmpty(),
    ))
    val config = current.asStateFlow()

    fun update(transform: (TweakConfig) -> TweakConfig) {
        current.update(transform)
        val c = current.value
        sp.edit {
            putString("theme", c.theme.name)
            putBoolean("dynamic_color", c.dynamicColor)
            putString("language", c.language)
            putBoolean("floating_nav", c.floatingNav)
            putString("custom_banner", c.customBanner)
        }
    }

    fun accept(s: JSONObject) {
        fun packages(key: String): Set<String> {
            val a = s.optJSONArray(key) ?: return emptySet()
            return (0 until a.length()).map { a.getString(it) }.toSet()
        }
        current.update { it.copy(
            preset = Preset.fromId(s.optString("preset")), autoMode = s.optBoolean("auto"),
            ipv6Mode = Ipv6Mode.fromId(s.optString("ipv6Mode")), tcpAlgo = s.optString("tcpAlgo"),
            dnsManual = s.optString("dnsManual", "default"), dnsWifi = s.optString("dnsWifi", "default"),
            dnsMobile = s.optString("dnsMobile", "default"), runInBackground = s.optBoolean("res"),
            toggles = Toggle.entries.filter { t -> s.has(t.key) }.associateWith { t -> s.getBoolean(t.key) },
            isolated = packages("isolated"), boosted = packages("boosted"),
        ) }
    }

    fun preferences(): JSONObject = JSONObject().apply {
        if (sp.contains("preset")) put("preset", Preset.fromId(sp.getString("preset", null)).id)
        if (sp.contains("auto_mode")) put("auto", sp.getBoolean("auto_mode", false))
        if (sp.contains("run_in_background")) put("res", sp.getBoolean("run_in_background", false))
        when {
            sp.contains("ipv6_mode") -> put("ipv6Mode", Ipv6Mode.fromId(sp.getString("ipv6_mode", null)).id)
            sp.getBoolean("t_ipv6_state", false) -> put("ipv6Mode", "disable")
            sp.getBoolean("t_ipv6_opt", false) -> put("ipv6Mode", "optimize")
        }
        for ((key, field) in mapOf("tcp_algo" to "tcpAlgo", "dns_manual" to "dnsManual", "dns_wifi" to "dnsWifi", "dns_mobile" to "dnsMobile")) {
            sp.getString(key, null)?.let { put(field, it) }
        }
        for (t in Toggle.entries) if (sp.contains("t_${t.key}")) put(t.key, sp.getBoolean("t_${t.key}", false))
        for (key in listOf("isolated", "boosted")) sp.getStringSet(key, null)?.let { put(key, JSONArray(it)) }
    }

    private fun backup(name: String): Map<String, String> {
        val file = File(dir, name)
        if (!file.exists()) return emptyMap()
        return file.readLines().filter { it.isNotBlank() }.associate { line ->
            if (line.indexOf('=') <= 0) throw IOException("Invalid $name")
            line.substringBefore('=') to line.substringAfter('=')
        }
    }

    fun originals(): JSONObject = JSONObject().apply {
        fun old(key: String) = sp.getString("rt_$key", null)
        if (old("sc_done") == "1") {
            for ((key, value) in sp.all) if (key.startsWith("rt_sc_") && key != "rt_sc_done") {
                val name = key.removePrefix("rt_sc_").replaceFirst('_', '/')
                put("/proc/sys/net/$name", value)
            }
        }
        backup("sysctl_backup.txt").forEach { (k,v) -> put(k,v) }
        val tcp = backup("tcp_backup.txt")["tcp_congestion_control"] ?: old("tcp_original")
        if (!tcp.isNullOrBlank()) put("/proc/sys/net/ipv4/tcp_congestion_control", tcp)
        if (old("dns_original_saved") == "1") {
            put("private_dns_mode", old("dns_original_mode") ?: "null")
            put("private_dns_specifier", old("dns_original_specifier") ?: "null")
        }
        if (old("saver_original_saved") == "1") {
            put("policy", old("saver_original_policy"))
            put("ingress_rate_limit_bytes_per_second", old("saver_original_ingress"))
        }
        for ((key, field) in mapOf("scan_always" to "set-scan-always-available", "wifi_verbose" to "set-verbose-logging", "netstats_enabled" to "netstats_enabled")) {
            old(key)?.takeIf { it == "0" || it == "1" }?.let { put(field, it) }
        }
        for ((key, field) in mapOf("max" to "max", "tcp_est" to "tcp_timeout_established", "tcp_tw" to "tcp_timeout_time_wait", "udp" to "udp_timeout", "udp_stream" to "udp_timeout_stream")) {
            old("ct_$key")?.let { put("/proc/sys/net/netfilter/nf_conntrack_$field", it) }
        }
    }

    var acknowledged: Boolean
        get() = sp.getBoolean("v3_backup_ack", false)
        set(value) { sp.edit { putBoolean("v3_backup_ack", value) } }
}
