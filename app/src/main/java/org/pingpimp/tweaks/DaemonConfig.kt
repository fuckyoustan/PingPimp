package org.pingpimp.tweaks

import org.json.JSONArray
import org.json.JSONObject

internal fun TweakConfig.daemonConfig(apps: Map<String, Preset>): JSONObject {
    val tweaks = JSONObject()
        .put("preset", preset.id)
        .put("tcpAlgo", tcpAlgo)
        .put("ipv6Mode", ipv6Mode.id)
        .put("dnsManual", dnsManual)
        .put("dnsWifi", dnsWifi)
        .put("dnsMobile", dnsMobile)
        .put("boosted", JSONArray(boosted))
        .put("apps", JSONObject(apps.mapValues { it.value.id }))
    toggles.forEach { (toggle, on) -> tweaks.put(toggle.key, on) }
    for (p in Preset.entries) {
        val row = PresetTable.values.getValue(p.tableKey)
        tweaks.put(p.id, JSONArray(PresetTable.keys.zip(row) { key, value -> "$key=$value" }))
        tweaks.put("low_${p.id}", PresetTable.wifiLowLatency.getValue(p.tableKey))
    }
    val set = JSONObject()
        .put("res", runInBackground)
        .put("smartauto", autoMode)
        .put("tcp", tcpAlgo.isNotBlank())
        .put("ipv6", ipv6Mode != Ipv6Mode.SYSTEM)
        .put("dns", listOf(dnsManual, dnsWifi, dnsMobile).any { it != TweakConfig.DNS_DEFAULT })
        .put("appfirewall", JSONArray(isolated))
        .put("tweaks", tweaks)
    return JSONObject().put("set", set)
}

internal fun daemonPreset(state: JSONObject): Preset? {
    val auto = state.optJSONObject("smartauto") ?: return null
    if (!auto.optBoolean("saved")) return null
    val active = auto.optJSONObject("tweaks")?.optString("active")
    return Preset.entries.firstOrNull { it.id == active }
}
