package org.pingpimp.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ListItem
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyListScope
import org.pingpimp.MainViewModel
import org.pingpimp.R
import org.pingpimp.tweaks.DnsProviders
import org.pingpimp.tweaks.Preset
import org.pingpimp.tweaks.Toggle
import org.pingpimp.tweaks.TweakConfig

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun TweaksScreen(vm: MainViewModel, pad: PaddingValues) {
    val config by vm.config.collectAsState()
    val tcp by vm.availableTcp.collectAsState()
    var dnsTarget by remember { mutableStateOf<DnsTarget?>(null) }

    LazyColumn(contentPadding = contentPadding(pad)) {
        item { SectionHeader(R.string.tweaks_preset) }
        item {
            FlowRow(
                modifier = Modifier.padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Preset.entries.forEach { p ->
                    ToggleButton(
                        checked = config.preset == p,
                        onCheckedChange = { if (it) vm.setPreset(p) },
                        enabled = !config.autoMode,
                    ) { Text(stringResource(p.label())) }
                }
            }
        }
        item { SwitchRow(R.string.tweaks_auto, R.string.tweaks_auto_desc, config.autoMode) { vm.setAutoMode(it) } }

        item { SectionHeader(R.string.tweaks_toggles) }
        items(Toggle.entries, key = { it.key }) { t ->
            SwitchRow(t.title(), t.description(), config.isOn(t)) { vm.setToggle(t, it) }
        }

        item { SectionHeader(R.string.tweaks_tcp) }
        item {
            FlowRow(
                modifier = Modifier.padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = config.tcpAlgo.isEmpty(),
                    onClick = { vm.setTcp("") },
                    label = { Text(stringResource(R.string.tcp_kernel_default)) },
                )
                tcp.forEach { algo ->
                    FilterChip(
                        selected = config.tcpAlgo == algo,
                        onClick = { vm.setTcp(algo) },
                        label = { Text(algo) },
                    )
                }
            }
        }

        item { SectionHeader(R.string.tweaks_dns) }
        if (config.autoMode) {
            dnsRow(R.string.dns_wifi, config.dnsWifi) { dnsTarget = DnsTarget.WIFI }
            dnsRow(R.string.dns_mobile, config.dnsMobile) { dnsTarget = DnsTarget.MOBILE }
        } else {
            dnsRow(R.string.dns_manual, config.dnsManual) { dnsTarget = DnsTarget.MANUAL }
        }
    }

    dnsTarget?.let { target ->
        DnsSheet(
            onDismiss = { dnsTarget = null },
            onPick = { host ->
                when (target) {
                    DnsTarget.MANUAL -> vm.setDns(manual = host)
                    DnsTarget.WIFI -> vm.setDns(wifi = host)
                    DnsTarget.MOBILE -> vm.setDns(mobile = host)
                }
                dnsTarget = null
            },
        )
    }
}

private enum class DnsTarget { MANUAL, WIFI, MOBILE }

private fun LazyListScope.dnsRow(label: Int, host: String, onClick: () -> Unit) {
    item {
        ListItem(
            overlineContent = { Text(stringResource(label)) },
            headlineContent = {
                Text(if (host == TweakConfig.DNS_DEFAULT) stringResource(R.string.dns_default) else host)
            },
            modifier = Modifier.clickable(onClick = onClick),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DnsSheet(onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    var custom by remember { mutableStateOf("") }
    val providers = remember(query) {
        DnsProviders.all.filter { (id, host) ->
            host.isNotEmpty() && (query.isBlank() || id.contains(query, true) || host.contains(query, true))
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = custom,
                        onValueChange = { custom = it.trim() },
                        label = { Text(stringResource(R.string.dns_custom)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Button(onClick = { onPick(custom) }, enabled = custom.contains('.')) {
                        Text(stringResource(R.string.ok))
                    }
                }
            }
            item {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.dns_default)) },
                    modifier = Modifier.clickable { onPick(TweakConfig.DNS_DEFAULT) },
                )
            }
            item {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text(stringResource(R.string.dns_search)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                )
            }
            items(providers, key = { it.second }) { (id, host) ->
                ListItem(
                    headlineContent = { Text(id) },
                    supportingContent = { Text(host) },
                    modifier = Modifier.clickable { onPick(host) },
                )
            }
        }
    }
}
